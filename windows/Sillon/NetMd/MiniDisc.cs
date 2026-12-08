// Sillon — MiniDisc (NetMD) support. GNU General Public License version 2 (LICENSE-GPL-2.0.txt).

using System.IO;
using System.Net.Http;
using System.Windows;

namespace Sillon.NetMd;

/// <summary>
/// The MiniDisc recorder for the whole app: what is plugged in, what the disc holds, and sending a compilation.
/// The work happens on a background thread and keeps going when you leave the MiniDisc page.
/// </summary>
public static class MiniDisc
{
    public record DiscTrack(int Number, string Title, int Seconds);

    public class Info
    {
        public string Device = "";
        public bool DiscPresent;
        public bool WriteProtected;
        public string Title = "";
        public List<DiscTrack> Tracks = new();
        public int UsedSp, TotalSp, LeftSp;
    }

    public static Info? Current { get; private set; }
    public static string Status { get; private set; } = "Pas encore cherché.";
    public static bool NeedsDriver { get; private set; }
    public static bool Busy { get; private set; }
    public static string Progress { get; private set; } = "";
    public static double Fraction { get; private set; }
    public static readonly List<string> Log = new();

    /// <summary>Raised on the UI thread when anything above changes.</summary>
    public static event Action? Changed;

    static CancellationTokenSource? cancel;
    static readonly SemaphoreSlim usbLock = new(1, 1);
    static readonly HttpClient http = new() { Timeout = TimeSpan.FromMinutes(20) };
    static readonly string LogPath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Sillon", "minidisc.log");
    public static string LogFile => LogPath;

    static MiniDisc()
    {
        try { System.Text.Encoding.RegisterProvider(System.Text.CodePagesEncodingProvider.Instance); } catch { }
    }

    public static void NotifyChanged() => Notify();
    static void Notify() => Application.Current?.Dispatcher.BeginInvoke(() => Changed?.Invoke());

    public static void Write(string line)
    {
        var l = $"{DateTime.Now:HH:mm:ss} {line}";
        lock (Log)
        {
            Log.Add(l);
            if (Log.Count > 300) Log.RemoveRange(0, Log.Count - 300);
        }
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(LogPath)!);
            File.AppendAllText(LogPath, $"{DateTime.Now:yyyy-MM-dd} {l}{Environment.NewLine}");
        }
        catch { }
        Notify();
    }

    static void SetStatus(string s) { Status = s; Notify(); }

    // ---- reading the recorder ----

    public static Task Refresh() => Task.Run(async () =>
    {
        if (!await usbLock.WaitAsync(0)) return;
        try
        {
            SetStatus("Recherche du lecteur…");
            using var md = OpenFirst();
            if (md == null) { Current = null; Notify(); return; }
            Current = Read(md);
            SetStatus(Current.DiscPresent ? "Prêt." : "Aucun disque dans le lecteur.");
        }
        catch (Exception e)
        {
            Write("lecture : " + e.Message);
            SetStatus(e.Message);
        }
        finally { usbLock.Release(); }
    });

    static NetMdInterface? OpenFirst()
    {
        NeedsDriver = false;
        var found = WinUsbDevice.List();
        if (found.Count == 0)
        {
            SetStatus("Aucun lecteur NetMD branché (ou il est éteint). Branche le MZ-N707 en USB, disque inséré.");
            return null;
        }
        var f = found[0];
        Write($"lecteur trouvé : {f.Name} ({f.VendorId:x4}:{f.ProductId:x4}), pilote {f.Service ?? "?"}");
        if (f.Service != null && !f.Service.Equals("WinUSB", StringComparison.OrdinalIgnoreCase))
        {
            NeedsDriver = true;
            SetStatus($"{f.Name} trouvé, mais il utilise le pilote « {f.Service} » : installe WinUSB avec Zadig (voir ci-dessous).");
            return null;
        }
        WinUsbDevice dev;
        try { dev = WinUsbDevice.Open(f); }
        catch (Exception e) { NeedsDriver = e.Message.Contains("WinUSB"); SetStatus(e.Message); Write(e.Message); return null; }
        var md = new NetMdInterface(dev, Write);
        try { md.Init(); }
        catch { md.Dispose(); throw; }
        Status = f.Name;
        return md;
    }

    static Info Read(NetMdInterface md)
    {
        var info = new Info { Device = NetMdIds.Find(md.Device.VendorId, md.Device.ProductId) ?? "Lecteur NetMD" };
        var (present, state) = md.DeviceStatus();
        Write($"état : {state}, disque {(present ? "présent" : "absent")}");
        info.DiscPresent = present;
        if (!present) return info;
        try { info.WriteProtected = (md.DiscFlags() & 0x40) != 0; } catch (Exception e) { Write("flags : " + e.Message); }
        try { info.Title = md.DiscTitle(); } catch (Exception e) { Write("titre du disque : " + e.Message); }
        try { (info.UsedSp, info.TotalSp, info.LeftSp) = md.Capacity(); } catch (Exception e) { Write("capacité : " + e.Message); }
        var count = 0;
        try { count = md.TrackCount(); } catch (Exception e) { Write("nombre de pistes : " + e.Message); }
        for (var i = 0; i < count; i++)
        {
            string title = "";
            int secs = 0;
            try { title = NetMdInterface.Decode(md.RawTrackTitle(i)); } catch { }
            try { secs = md.TrackLengthSeconds(i); } catch { }
            info.Tracks.Add(new DiscTrack(i + 1, title, secs));
        }
        Write($"disque « {info.Title} » : {count} pistes, libre {Ui.Time(info.LeftSp)} en SP");
        return info;
    }

    // ---- sending ----

    public static int Multiplier(Wireformat w) => w switch { Wireformat.Pcm => 1, Wireformat.Lp2 => 2, _ => 4 };
    public static string ModeName(Wireformat w) => w switch { Wireformat.Pcm => "SP", Wireformat.Lp2 => "LP2", _ => "LP4" };
    static string ModeParam(Wireformat w) => w switch { Wireformat.Pcm => "sp", Wireformat.Lp2 => "lp2", _ => "lp4" };

    /// <summary>Free time on the disc in the given mode, in seconds (null before the disc was read).</summary>
    public static int? FreeSeconds(Wireformat w) => Current is { DiscPresent: true } c ? c.LeftSp * Multiplier(w) : null;

    /// <summary>Seconds the tracks need: their length, plus a little per track (each starts on a new disc cluster).</summary>
    public static int NeededSeconds(IEnumerable<Track> tracks, Wireformat w) => tracks.Sum(t => t.Duration + 2);

    /// <summary>Erases tracks (numbers from 1), or the whole disc when <paramref name="tracks"/> is null.</summary>
    public static Task Erase(List<int>? tracks) => Task.Run(async () =>
    {
        if (Busy) return;
        await usbLock.WaitAsync();
        Busy = true;
        Fraction = 0;
        try
        {
            Progress = "Connexion au lecteur…"; Notify();
            using var md = OpenFirst() ?? throw new NetMdException(Status);
            var info = Read(md);
            if (!info.DiscPresent) throw new NetMdException("Aucun disque dans le lecteur.");
            if (info.WriteProtected) throw new NetMdException("Le disque est protégé en écriture (languette ouverte).");
            md.Stop();
            if (tracks == null)
            {
                Progress = "Effacement du disque…"; Notify();
                md.EraseDisc();
                Write("disque entièrement effacé");
                Progress = "Disque effacé.";
            }
            else
            {
                // From the last one: erasing a track moves the next ones up
                var list = tracks.Where(n => n >= 1 && n <= info.Tracks.Count).Distinct().OrderByDescending(n => n).ToList();
                var done = 0;
                foreach (var n in list)
                {
                    Progress = $"Suppression de la piste {n}…"; Notify();
                    md.EraseTrack(n - 1);
                    done++;
                    Fraction = (double)done / list.Count;
                    Write($"piste {n} supprimée");
                    Thread.Sleep(300);
                }
                // Groups name track ranges that are now wrong: only the disc name is kept
                try
                {
                    var raw = System.Text.Encoding.ASCII.GetString(md.RawDiscTitle());
                    if (raw.EndsWith("//") && raw.Split("//").Any(p => p.Length > 0 && !p.StartsWith("0;")))
                        md.SetDiscTitle(md.DiscTitle(), dropGroups: true);
                }
                catch (Exception e) { Write("groupes : " + e.Message); }
                Progress = $"{done} piste{(done > 1 ? "s" : "")} supprimée{(done > 1 ? "s" : "")}.";
            }
            Thread.Sleep(500);
            Current = Read(md);
        }
        catch (Exception e)
        {
            Progress = "Erreur : " + e.Message;
            Write(Progress + (e is NetMdException ? "" : " | " + e));
        }
        finally
        {
            Busy = false;
            usbLock.Release();
            Notify();
        }
    });

    public static void CancelAfterTrack() { cancel?.Cancel(); Write("arrêt demandé : la piste en cours se termine d'abord"); }

    public static Task Send(List<Track> tracks, Wireformat mode, string discTitle) => Task.Run(async () =>
    {
        if (Busy || tracks.Count == 0) return;
        await usbLock.WaitAsync();
        Busy = true;
        Fraction = 0;
        cancel = new CancellationTokenSource();
        var ct = cancel.Token;
        var sameArtist = tracks.Select(t => t.Artist).Distinct().Count() == 1;
        var sent = 0;
        try
        {
            Progress = "Connexion au lecteur…"; Notify();
            using var md = OpenFirst() ?? throw new NetMdException(Status);
            var info = Read(md);
            if (!info.DiscPresent) throw new NetMdException("Aucun disque dans le lecteur.");
            if (info.WriteProtected) throw new NetMdException("Le disque est protégé en écriture (languette ouverte).");
            var need = NeededSeconds(tracks, mode);
            if (need > info.LeftSp * Multiplier(mode))
                throw new NetMdException($"Pas assez de place : la compile fait {Ui.Time(need)}, il reste {Ui.Time(info.LeftSp * Multiplier(mode))} en {ModeName(mode)}.");
            Write($"envoi de {tracks.Count} titres en {ModeName(mode)} vers « {discTitle} »");

            Task<byte[]> Fetch(Track t) => Encoded(t, mode);
            var next = Fetch(tracks[0]);
            for (var i = 0; i < tracks.Count; i++)
            {
                if (ct.IsCancellationRequested) break;
                var t = tracks[i];
                var label = $"{i + 1}/{tracks.Count} · {t.Title}";
                Progress = $"{label} — conversion sur le serveur…"; Notify();
                byte[] data;
                try { data = await next; }
                catch (Exception e) { throw new NetMdException($"Conversion de « {t.Title} » impossible : {e.Message}"); }
                if (i + 1 < tracks.Count) next = Fetch(tracks[i + 1]);
                var title = sameArtist ? t.Title : $"{t.Artist} - {t.Title}";
                var baseFrac = (double)i / tracks.Count;
                var lastNotify = DateTime.MinValue;
                Upload.Track(md, mode, data, title, Write, (done, total) =>
                {
                    Fraction = baseFrac + (double)done / total / tracks.Count;
                    Progress = $"{label} — {done * 100 / Math.Max(1, total)} %";
                    if (DateTime.UtcNow - lastNotify < TimeSpan.FromMilliseconds(300) && done < total) return;
                    lastNotify = DateTime.UtcNow;
                    Notify();
                }, CancellationToken.None);
                sent++;
                Fraction = (double)(i + 1) / tracks.Count; Notify();
            }
            if (!string.IsNullOrWhiteSpace(discTitle) && sent > 0)
            {
                Progress = "Nom du disque…"; Notify();
                try { md.SetDiscTitle(discTitle); } catch (Exception e) { Write("nom du disque : " + e.Message); }
            }
            Current = Read(md);
            Progress = ct.IsCancellationRequested ? $"Arrêté : {sent} titres envoyés." : $"Terminé : {sent} titres envoyés en {ModeName(mode)}.";
            Write(Progress);
        }
        catch (Exception e)
        {
            Progress = (sent > 0 ? $"{sent} titres envoyés, puis erreur : " : "Erreur : ") + e.Message;
            Write(Progress + (e is NetMdException ? "" : " | " + e));
        }
        finally
        {
            Busy = false;
            usbLock.Release();
            Notify();
        }
    });

    /// <summary>The song as the recorder takes it (SP: raw PCM, LP2/LP4: ATRAC3 frames), made by the server.</summary>
    static async Task<byte[]> Encoded(Track t, Wireformat mode)
    {
        var url = App.Api.ServerUrl($"/api/minidisc/encode?id={Uri.EscapeDataString(t.Id)}&mode={ModeParam(mode)}");
        using var res = await http.GetAsync(url);
        if (!res.IsSuccessStatusCode)
        {
            var body = await res.Content.ReadAsStringAsync();
            throw new Exception($"{(int)res.StatusCode} {body}".Trim());
        }
        var data = await res.Content.ReadAsByteArrayAsync();
        if (data.Length == 0) throw new Exception("fichier vide");
        return data;
    }
}
