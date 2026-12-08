// Sillon — audio CD burning. GNU General Public License version 2 (LICENSE-GPL-2.0.txt).

using System.IO;
using System.Net.Http;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

namespace Sillon.NetMd;

/// <summary>
/// Audio CD burning with Windows' own burning service (IMAPI2, nothing to install): track at once, a
/// 2-second gap between songs, disc closed at the end so every CD player reads it. The songs come from the
/// server already as CD audio (16 bits, 44.1 kHz, stereo).
/// </summary>
public static class CdBurner
{
    public class Info
    {
        public string Drive = "";
        public bool MediaPresent;
        public bool Blank;
        public bool Supported;
        public int FreeSectors, TotalSectors;
        public string Media = "";
    }

    public static Info? Current { get; private set; }
    public static string Status { get; private set; } = "Pas encore cherché.";
    public static bool Busy { get; private set; }
    public static string Progress { get; private set; } = "";
    public static double Fraction { get; private set; }

    const int SectorBytes = 2352;          // one CD audio sector: 588 stereo 16-bit samples
    const int SectorsPerSecond = 75;
    const int GapSectors = 150;            // the 2-second pause between tracks
    const int MinTrackSectors = 4 * SectorsPerSecond; // a CD track lasts at least 4 seconds

    static CancellationTokenSource? cancel;
    static readonly HttpClient http = new() { Timeout = TimeSpan.FromMinutes(20) };

    static void Log(string s) => MiniDisc.Write("CD : " + s);
    static void Set(string? status = null, string? progress = null)
    {
        if (status != null) Status = status;
        if (progress != null) Progress = progress;
        MiniDisc.NotifyChanged();
    }

    /// <summary>Free time on the CD in seconds (null before a blank CD was found).</summary>
    public static int? FreeSeconds => Current is { MediaPresent: true, Blank: true, Supported: true } c ? c.FreeSectors / SectorsPerSecond : null;

    public static int NeededSeconds(IEnumerable<Track> tracks) =>
        tracks.Sum(t => Math.Max(t.Duration, 4) + GapSectors / SectorsPerSecond);

    // ---- IMAPI2 runs on its own single-threaded apartment ----

    static Task<T> Sta<T>(Func<T> f)
    {
        var tcs = new TaskCompletionSource<T>();
        var th = new Thread(() =>
        {
            try { tcs.SetResult(f()); }
            catch (Exception e) { tcs.SetException(e); }
        }) { IsBackground = true, Name = "Sillon CD" };
        th.SetApartmentState(ApartmentState.STA);
        th.Start();
        return tcs.Task;
    }

    static dynamic Create(string progId)
    {
        var t = Type.GetTypeFromProgID(progId) ?? throw new Exception("le service de gravure de Windows (IMAPI2) est absent");
        return Activator.CreateInstance(t)!;
    }

    /// <summary>The first CD/DVD writer, ready to use.</summary>
    static dynamic? FirstRecorder(out string name)
    {
        name = "";
        dynamic master = Create("IMAPI2.MsftDiscMaster2");
        if (!(bool)master.IsSupportedEnvironment || (int)master.Count == 0) return null;
        string id = master[0];
        dynamic rec = Create("IMAPI2.MsftDiscRecorder2");
        rec.InitializeDiscRecorder(id);
        string vendor = ((string)rec.VendorId).Trim(), product = ((string)rec.ProductId).Trim();
        var letter = "";
        try { if (rec.VolumePathNames is object[] paths && paths.Length > 0) letter = $" ({paths[0]?.ToString()?.TrimEnd('\\')})"; } catch { }
        name = $"{vendor} {product}{letter}".Trim();
        return rec;
    }

    static string MediaName(int type) => type switch
    {
        1 => "CD-ROM", 2 => "CD-R", 3 => "CD-RW", 0 => "inconnu",
        _ => type is >= 4 and <= 20 ? "DVD / Blu-ray (pas pour un CD audio)" : "autre",
    };

    static Info Read()
    {
        var rec = FirstRecorder(out var name) ?? throw new Exception("Aucun graveur de CD trouvé sur ce PC.");
        var info = new Info { Drive = name };
        dynamic tao = Create("IMAPI2.MsftDiscFormat2TrackAtOnce");
        try
        {
            info.Supported = (bool)tao.IsCurrentMediaSupported(rec);
            info.MediaPresent = true;
        }
        catch { info.MediaPresent = false; }
        if (!info.MediaPresent || !info.Supported)
        {
            // No disc, or a disc this mode cannot write (DVD, pressed CD)
            try
            {
                dynamic data = Create("IMAPI2.MsftDiscFormat2Data");
                data.Recorder = rec;
                var type = (int)data.CurrentPhysicalMediaType;
                info.MediaPresent = type != 0;
                info.Media = MediaName(type);
            }
            catch { info.MediaPresent = false; }
            info.Supported = false;
            return info;
        }
        try { info.Blank = (bool)tao.MediaHeuristicallyBlank; } catch { }
        tao.Recorder = rec;
        tao.ClientName = "Sillon";
        try { info.Media = MediaName((int)tao.CurrentPhysicalMediaType); } catch { }
        if (info.Blank)
        {
            try
            {
                tao.PrepareMedia();
                info.TotalSectors = (int)tao.TotalSectorsOnMedia;
                info.FreeSectors = (int)tao.FreeSectorsOnMedia;
            }
            finally { try { tao.ReleaseMedia(); } catch { } }
        }
        return info;
    }

    public static Task Refresh() => Task.Run(async () =>
    {
        if (Busy) return;
        try
        {
            Set("Recherche du graveur…");
            Current = await Sta(Read);
            var c = Current;
            Set(!c.MediaPresent ? "Aucun disque dans le graveur." :
                !c.Supported ? $"Ce disque ({c.Media}) ne peut pas recevoir un CD audio : mets un CD-R vierge." :
                !c.Blank ? $"Le disque ({c.Media}) n'est pas vierge : mets un CD-R vierge." : "Prêt.");
            Log($"{c.Drive} · {Status}{(c.Blank ? $" · {c.FreeSectors / SectorsPerSecond / 60} min libres" : "")}");
        }
        catch (Exception e)
        {
            Current = null;
            Set(e.Message);
            Log(e.Message);
        }
    });

    public static void CancelPreparation() { cancel?.Cancel(); Log("arrêt demandé"); }

    public static Task Burn(List<Track> tracks) => Task.Run(async () =>
    {
        if (Busy || tracks.Count == 0) return;
        Busy = true;
        Fraction = 0;
        cancel = new CancellationTokenSource();
        var ct = cancel.Token;
        var dir = Path.Combine(Path.GetTempPath(), "Sillon-CD-" + Guid.NewGuid().ToString("N")[..8]);
        Directory.CreateDirectory(dir);
        try
        {
            if (tracks.Count > 99) throw new Exception("Un CD audio contient au plus 99 titres.");
            Set(progress: "Vérification du disque…");
            var info = await Sta(Read);
            Current = info;
            if (!info.MediaPresent) throw new Exception("Aucun disque dans le graveur.");
            if (!info.Supported || !info.Blank) throw new Exception("Mets un CD-R vierge dans le graveur.");

            // 1. The songs as CD audio, all ready before burning starts (no gap in the data while the laser writes)
            var files = new List<string>();
            long sectors = 0;
            for (var i = 0; i < tracks.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                var t = tracks[i];
                Set(progress: $"Préparation {i + 1}/{tracks.Count} · {t.Title}");
                Fraction = 0.3 * i / tracks.Count;
                var path = Path.Combine(dir, $"{i + 1:00}.pcm");
                await Download(t, path, ct);
                var len = new FileInfo(path).Length;
                var trackSectors = Math.Max(MinTrackSectors, (len + SectorBytes - 1) / SectorBytes);
                // Whole sectors (and at least 4 seconds): the end is padded with silence
                using (var f = new FileStream(path, FileMode.Open, FileAccess.Write)) f.SetLength(trackSectors * SectorBytes);
                sectors += trackSectors + GapSectors;
                files.Add(path);
                if (sectors > info.FreeSectors)
                    throw new Exception($"Trop long pour ce CD : il faut {sectors / SectorsPerSecond / 60} min, le disque en a {info.FreeSectors / SectorsPerSecond / 60}.");
            }
            ct.ThrowIfCancellationRequested();

            // 2. Burning
            Log($"gravure de {files.Count} titres ({sectors / SectorsPerSecond / 60} min)");
            await Sta(() =>
            {
                var rec = FirstRecorder(out _) ?? throw new Exception("Le graveur a disparu.");
                dynamic tao = Create("IMAPI2.MsftDiscFormat2TrackAtOnce");
                tao.Recorder = rec;
                tao.ClientName = "Sillon";
                tao.DoNotFinalizeMedia = false; // closed disc: readable everywhere
                tao.PrepareMedia();
                try
                {
                    for (var i = 0; i < files.Count; i++)
                    {
                        Set(progress: $"Gravure {i + 1}/{files.Count} · {tracks[i].Title}");
                        Fraction = 0.3 + 0.65 * i / files.Count;
                        var stream = OpenStream(files[i]);
                        try { tao.AddAudioTrack(stream); }
                        finally { Marshal.ReleaseComObject(stream); }
                        Log($"titre {i + 1} gravé");
                    }
                    Set(progress: "Fermeture du disque (ça peut prendre une ou deux minutes)…");
                    Fraction = 0.97;
                }
                finally { tao.ReleaseMedia(); }
                try { rec.EjectMedia(); } catch { }
                return 0;
            });
            Fraction = 1;
            Set(progress: $"CD gravé : {files.Count} titres.");
            Log(Progress);
            Current = null;
            Status = "CD éjecté. Remets un CD-R vierge pour en graver un autre.";
        }
        catch (OperationCanceledException)
        {
            Set(progress: "Arrêté avant la gravure : le disque n'a pas été touché.");
            Log(Progress);
        }
        catch (Exception e)
        {
            var msg = e.InnerException?.Message ?? e.Message;
            Set(progress: "Erreur : " + msg);
            Log(Progress + (e is COMException c ? $" [0x{c.HResult:x8}]" : ""));
        }
        finally
        {
            Busy = false;
            try { Directory.Delete(dir, true); } catch { }
            MiniDisc.NotifyChanged();
        }
    });

    static async Task Download(Track t, string path, CancellationToken ct)
    {
        var url = App.Api.ServerUrl($"/api/minidisc/encode?id={Uri.EscapeDataString(t.Id)}&mode=cd");
        using var res = await http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, ct);
        if (!res.IsSuccessStatusCode)
            throw new Exception($"conversion de « {t.Title} » impossible : {(int)res.StatusCode} {await res.Content.ReadAsStringAsync(ct)}".Trim());
        await using var f = File.Create(path);
        await res.Content.CopyToAsync(f, ct);
        if (f.Length == 0) throw new Exception($"conversion de « {t.Title} » vide");
    }

    static IStream OpenStream(string path)
    {
        var hr = SHCreateStreamOnFileEx(path, 0x00000000 | 0x00000020 /* STGM_READ | STGM_SHARE_DENY_WRITE */, 0, false, null, out var s);
        if (hr != 0) Marshal.ThrowExceptionForHR(hr);
        return s;
    }

    [DllImport("shlwapi.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    static extern int SHCreateStreamOnFileEx(string file, uint mode, uint attributes, bool create, IStream? template, out IStream stream);
}
