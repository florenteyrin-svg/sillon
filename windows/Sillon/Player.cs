using System.IO;
using System.Net.Http;
using System.Windows.Threading;
using Windows.Media;
using Windows.Storage.Streams;

namespace Sillon;

/// <summary>
/// The queue and what plays: next / previous, shuffle, repeat, plays counted on the server, the queue kept for
/// the next start, and Windows' media controls (keyboard media keys, the volume overlay, the lock screen).
/// </summary>
public sealed class Player
{
    readonly Api api;
    readonly Settings settings;
    public readonly AudioEngine Engine = new();
    readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromMilliseconds(250) };
    SystemMediaTransportControls? smtc;
    string? scrobbled;
    DateTime playingSince;

    public List<Track> Queue { get; private set; } = new();
    public int Index { get; private set; } = -1;
    public bool Shuffle { get; private set; }
    public int Repeat { get; private set; } // 0 off, 1 all, 2 one
    public Track? Current => Index >= 0 && Index < Queue.Count ? Queue[Index] : null;
    public bool IsPlaying => Engine.IsPlaying;
    public bool Loading { get; private set; }

    /// <summary>Anything changed (song, play/pause, queue); Tick: twice a second for the position.</summary>
    public event Action? Changed;
    public event Action? Tick;
    public event Action<string>? Message;

    public Player(Api api, Settings settings)
    {
        this.api = api;
        this.settings = settings;
        Engine.Exclusive = settings.Exclusive;
        Engine.DeviceId = settings.OutputDeviceId;
        Engine.Volume = settings.Volume;
        Engine.Ended += () => { if (Repeat == 2) _ = Load(Index, TimeSpan.Zero, true); else Next(auto: true); };
        Engine.Failed += m => { Message?.Invoke(m); Changed?.Invoke(); };
        Engine.Advanced += () => System.Windows.Application.Current?.Dispatcher.BeginInvoke(OnAdvanced);
        timer.Tick += (_, _) => OnTick();
        timer.Start();
        if (settings.Queue.Count > 0)
        {
            Queue = settings.Queue;
            Index = Math.Clamp(settings.QueueIndex, 0, Queue.Count - 1);
        }
    }

    /// <summary>Windows' media controls for this window (media keys, overlay).</summary>
    public void AttachToWindow(IntPtr hwnd)
    {
        try
        {
            smtc = SystemMediaTransportControlsInterop.GetForWindow(hwnd);
            smtc.IsEnabled = smtc.IsPlayEnabled = smtc.IsPauseEnabled = smtc.IsNextEnabled = smtc.IsPreviousEnabled = true;
            smtc.ButtonPressed += (_, e) => System.Windows.Application.Current.Dispatcher.Invoke(() =>
            {
                switch (e.Button)
                {
                    case SystemMediaTransportControlsButton.Play: Play(); break;
                    case SystemMediaTransportControlsButton.Pause: Pause(); break;
                    case SystemMediaTransportControlsButton.Next: Next(); break;
                    case SystemMediaTransportControlsButton.Previous: Previous(); break;
                }
            });
            UpdateSmtc();
        }
        catch { smtc = null; }
    }

    void UpdateSmtc()
    {
        if (smtc == null) return;
        try
        {
            var t = Current;
            smtc.PlaybackStatus = t == null ? MediaPlaybackStatus.Closed : IsPlaying ? MediaPlaybackStatus.Playing : MediaPlaybackStatus.Paused;
            var u = smtc.DisplayUpdater;
            u.Type = MediaPlaybackType.Music;
            u.MusicProperties.Title = t?.Title ?? "";
            u.MusicProperties.Artist = t?.Artist ?? "";
            u.MusicProperties.AlbumTitle = t?.Album ?? "";
            var art = t == null ? null : api.ArtFor(t, 600);
            u.Thumbnail = art == null ? null : RandomAccessStreamReference.CreateFromUri(new Uri(art));
            u.Update();
        }
        catch { }
    }

    // ---- gapless: the next song is prepared a little before the end of the current one ----

    Track? pendingTrack;
    int pendingIndex = -1;
    int prepareToken;
    bool preparing;
    Track? prepareFailed;

    /// <summary>The queue or what plays changed: the prepared next song is not the right one any more.</summary>
    void InvalidatePrepared()
    {
        prepareToken++;
        pendingTrack = null;
        pendingIndex = -1;
        preparing = false;
        Engine.CancelPrepared();
    }

    void MaybePrepare()
    {
        var t = Current;
        if (t == null || t.IsCatalog || !IsPlaying || Loading || preparing || Engine.HasPrepared) return;
        var d = Engine.Duration;
        if (d <= TimeSpan.Zero || d - Engine.Position > TimeSpan.FromSeconds(25)) return;
        if (Engine.Offset > TimeSpan.Zero) return; // a converted song cannot be chained
        var ni = Repeat == 2 ? Index : Index + 1 < Queue.Count ? Index + 1 : Repeat == 1 ? 0 : -1;
        if (ni < 0) return;
        var nt = Queue[ni];
        if (nt.IsCatalog || ReferenceEquals(prepareFailed, nt)) return;
        var token = prepareToken;
        preparing = true;
        pendingTrack = nt;
        pendingIndex = ni;
        var url = api.StreamUrl(nt.Id);
        _ = Task.Run(async () =>
        {
            var ok = await Engine.Prepare(url, () => token == prepareToken);
            System.Windows.Application.Current?.Dispatcher.BeginInvoke(() =>
            {
                if (token != prepareToken) return;
                preparing = false;
                if (!ok) { prepareFailed = nt; pendingTrack = null; pendingIndex = -1; }
            });
        });
    }

    /// <summary>Playback went on to the prepared song by itself: the queue follows.</summary>
    void OnAdvanced()
    {
        var t = pendingTrack;
        if (t == null) return;
        var i = pendingIndex >= 0 && pendingIndex < Queue.Count && ReferenceEquals(Queue[pendingIndex], t) ? pendingIndex : Queue.IndexOf(t);
        pendingTrack = null;
        pendingIndex = -1;
        preparing = false;
        if (i < 0) return;
        Index = i;
        scrobbled = null;
        playingSince = DateTime.Now;
        Loading = false;
        Save();
        _ = SaveToServer();
        UpdateSmtc();
        Changed?.Invoke();
    }

    void OnTick()
    {
        MaybePrepare();
        var t = Current;
        // Where it is, on the server too every 15 s: the phone picks it up from there, like Netflix
        if (IsPlaying && (DateTime.Now - lastServerSave).TotalSeconds > 15) _ = SaveToServer();
        // A play counts after 30 s, like on the phone
        if (t != null && IsPlaying && !t.IsCatalog && scrobbled != t.Id && (DateTime.Now - playingSince).TotalSeconds > 30)
        {
            scrobbled = t.Id;
            _ = Safe(() => api.Scrobble(t.Id));
        }
        Tick?.Invoke();
    }

    static async Task Safe(Func<Task> f) { try { await f(); } catch { } }

    public void PlayList(IList<Track> tracks, int start = 0, bool shuffle = false)
    {
        if (tracks.Count == 0) return;
        var list = tracks.ToList();
        if (shuffle) { list = list.OrderBy(_ => Random.Shared.Next()).ToList(); start = 0; }
        Queue = list;
        Shuffle = shuffle;
        _ = Load(Math.Clamp(start, 0, list.Count - 1), TimeSpan.Zero, true);
    }

    /// <summary>Takes over a queue at a given moment (from another device).</summary>
    public void PlayAt(IList<Track> tracks, int index, TimeSpan position)
    {
        if (tracks.Count == 0) return;
        Queue = tracks.ToList();
        _ = Load(Math.Clamp(index, 0, Queue.Count - 1), position, true);
    }

    public void PlayNext(Track t) { InvalidatePrepared(); Queue.Insert(Math.Max(Index + 1, 0), t); Save(); Changed?.Invoke(); }
    public void AddToQueue(Track t) { InvalidatePrepared(); Queue.Add(t); Save(); Changed?.Invoke(); }

    int loadGen;

    async Task Load(int index, TimeSpan position, bool play)
    {
        var gen = ++loadGen; // a newer Load (fast skipping) makes this one give up
        InvalidatePrepared();
        prepareFailed = null;
        Index = index;
        var t = Current;
        if (t == null) return;
        Loading = true;
        scrobbled = null;
        playingSince = DateTime.Now;
        Changed?.Invoke();
        string url;
        if (t.IsCatalog)
        {
            // The server starts fetching the Apple Music song; it plays while it downloads
            try { await api.CatalogPlay(t); } catch (Exception e) { Message?.Invoke("Apple Music : " + e.Message); }
            url = api.CatalogStreamUrl(t.AppleId, t.AlbumId);
        }
        else url = api.StreamUrl(t.Id);
        if (gen != loadGen || Current != t) return; // another song was chosen meanwhile
        var ok = await Engine.Open(url, position, play, quiet: true);
        if (gen != loadGen) return;
        // Windows' player refuses some streams (some formats, or read from a web address): the server converts the
        // song to FLAC (lossless), kept in a temporary file, and that file is played
        if (!ok && !t.IsCatalog && gen == loadGen && Current == t)
        {
            var local = await ConvertedFile(t);
            if (gen != loadGen || Current != t) return;
            ok = local != null && await Engine.Open(local, position, play);
            if (gen != loadGen) return;
            if (local == null) Message?.Invoke("Lecture impossible : le serveur n'a pas pu convertir ce titre");
        }
        // An Apple Music song still downloading may not open yet in Windows' player: again until it is complete
        for (var attempt = 0; !ok && t.IsCatalog && attempt < 20 && gen == loadGen && Current == t; attempt++)
        {
            await Task.Delay(3000);
            if (gen != loadGen || Current != t) return;
            ok = await Engine.Open(url, position, play, quiet: attempt < 19);
            if (gen != loadGen) return;
        }
        Loading = false;
        Save();
        if (play) _ = SaveToServer();
        UpdateSmtc();
        Changed?.Invoke();
    }

    public void Toggle() { if (IsPlaying) Pause(); else Play(); }

    public void Play()
    {
        if (Current == null) return;
        if (Engine.Duration == TimeSpan.Zero && !Loading) { _ = Load(Index, TimeSpan.FromMilliseconds(settings.PositionMs), true); return; }
        Engine.Play();
        playingSince = DateTime.Now;
        UpdateSmtc();
        Changed?.Invoke();
    }

    public void Pause()
    {
        Engine.Pause();
        Save();
        _ = SaveToServer();
        UpdateSmtc();
        Changed?.Invoke();
    }

    public void Next(bool auto = false)
    {
        if (Queue.Count == 0) return;
        if (Index + 1 < Queue.Count) _ = Load(Index + 1, TimeSpan.Zero, true);
        else if (Repeat == 1) _ = Load(0, TimeSpan.Zero, true);
        else if (auto) { Engine.Close(); Changed?.Invoke(); }
    }

    public void Previous()
    {
        if (Engine.Position.TotalSeconds > 3 || Index == 0) { Seek(TimeSpan.Zero); return; }
        _ = Load(Index - 1, TimeSpan.Zero, true);
    }

    public void SkipTo(int index) { if (index >= 0 && index < Queue.Count) _ = Load(index, TimeSpan.Zero, true); }

    public void Seek(TimeSpan to) { Engine.ForgetStart(); Engine.Position = to; Tick?.Invoke(); }

    static readonly string ConvertDir = Path.Combine(Path.GetTempPath(), "Sillon");

    /// <summary>The song as FLAC in a temporary file (kept a day, so playing it again is instant).</summary>
    async Task<string?> ConvertedFile(Track t)
    {
        try
        {
            Directory.CreateDirectory(ConvertDir);
            foreach (var old in Directory.GetFiles(ConvertDir))
                if (File.GetLastWriteTime(old) < DateTime.Now.AddDays(-1)) try { File.Delete(old); } catch { }
            var path = Path.Combine(ConvertDir, string.Concat(t.Id.Split(Path.GetInvalidFileNameChars())) + ".wav");
            if (File.Exists(path)) return path;
            using var http = new HttpClient { Timeout = TimeSpan.FromMinutes(5) };
            using var resp = await http.GetAsync(api.WavStreamUrl(t.Id), HttpCompletionOption.ResponseHeadersRead);
            if (!resp.IsSuccessStatusCode) return null;
            var part = path + ".part";
            await using (var f = File.Create(part)) await resp.Content.CopyToAsync(f);
            if (new FileInfo(part).Length < 1024) { File.Delete(part); return null; }
            FixWavSizes(part);
            File.Move(part, path, true);
            return path;
        }
        catch { return null; }
    }

    /// <summary>
    /// A WAV sent while it was being made cannot know its length: its header holds placeholder sizes, which
    /// Windows' player may refuse. They are set to the real ones once the file is complete.
    /// </summary>
    static void FixWavSizes(string path)
    {
        try
        {
            using var f = new FileStream(path, FileMode.Open, FileAccess.ReadWrite);
            var len = f.Length;
            var head = new byte[Math.Min(4096, (int)len)];
            f.Read(head, 0, head.Length);
            if (head.Length < 12 || head[0] != 'R' || head[1] != 'I' || head[2] != 'F' || head[3] != 'F') return;
            f.Seek(4, SeekOrigin.Begin);
            f.Write(BitConverter.GetBytes((uint)Math.Min(len - 8, uint.MaxValue)));
            // The "data" chunk: its size is the rest of the file
            for (int i = 12; i + 8 <= head.Length; )
            {
                var id = System.Text.Encoding.ASCII.GetString(head, i, 4);
                var size = BitConverter.ToUInt32(head, i + 4);
                if (id == "data")
                {
                    f.Seek(i + 4, SeekOrigin.Begin);
                    f.Write(BitConverter.GetBytes((uint)Math.Min(len - (i + 8), uint.MaxValue)));
                    return;
                }
                i += 8 + (int)size + (int)(size & 1);
            }
        }
        catch { }
    }

    /// <summary>
    /// Some FLAC files start with a tag block (ID3) before the real FLAC start ("fLaC"): Windows' player refuses
    /// them. The copy is cut so it starts at "fLaC" (the music and its FLAC tags are untouched).
    /// </summary>
    static void StripToFlac(string path)
    {
        try
        {
            long at;
            using (var f = File.OpenRead(path))
            {
                var head = new byte[Math.Min(8 << 20, (int)Math.Min(f.Length, int.MaxValue))];
                var n = f.Read(head, 0, head.Length);
                if (n >= 4 && head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') return;
                at = -1;
                for (int i = 1; i + 3 < n; i++)
                    if (head[i] == 'f' && head[i + 1] == 'L' && head[i + 2] == 'a' && head[i + 3] == 'C') { at = i; break; }
            }
            if (at <= 0) return;
            var tmp = path + ".cut";
            using (var src = File.OpenRead(path))
            using (var dst = File.Create(tmp))
            {
                src.Seek(at, SeekOrigin.Begin);
                src.CopyTo(dst);
            }
            File.Move(tmp, path, true);
        }
        catch { }
    }


    public void ToggleShuffle()
    {
        InvalidatePrepared();
        var cur = Current;
        Shuffle = !Shuffle;
        if (Shuffle && cur != null)
        {
            var rest = Queue.Where((_, i) => i != Index).OrderBy(_ => Random.Shared.Next()).ToList();
            Queue = new List<Track> { cur }.Concat(rest).ToList();
            Index = 0;
        }
        Save();
        Changed?.Invoke();
    }

    public void CycleRepeat() { InvalidatePrepared(); Repeat = (Repeat + 1) % 3; Changed?.Invoke(); }

    /// <summary>Sound card or mode changed: the song starts again on the new output at the same place.</summary>
    public void ReopenOutput()
    {
        Engine.Exclusive = settings.Exclusive;
        Engine.DeviceId = settings.OutputDeviceId;
        if (Current != null) _ = Load(Index, Engine.Position, IsPlaying);
    }

    DateTime lastServerSave = DateTime.MinValue;

    /// <summary>Tells the server where the music is (library songs only), for the other devices.</summary>
    public async Task SaveToServer()
    {
        var t = Current;
        if (t == null || t.IsCatalog) return;
        lastServerSave = DateTime.Now;
        var ids = Queue.Where(x => !x.IsCatalog).Select(x => x.Id).ToList();
        var at = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        // Counted as saved only once the server has it: a failed save must not hide another device's later music
        try { await api.SavePlayQueue(ids, t.Id, (long)Engine.Position.TotalMilliseconds); settings.QueueSavedAt = at; } catch { }
    }

    /// <summary>False when another device saved its music on the server after this PC last did (this PC must not overwrite it).</summary>
    public async Task<bool> ServerQueueIsOurs()
    {
        try
        {
            var q = await api.PlayQueue();
            if (q == null || q.Entry.Count == 0 || q.ChangedBy == ResumePoint.ByPc) return true;
            if (!DateTimeOffset.TryParse(q.Changed, out var changed)) return true;
            return changed.ToUnixTimeMilliseconds() <= settings.QueueSavedAt;
        }
        catch { return false; }
    }

    /// <summary>Puts a queue in place at a moment, ready to play (taken over from another device).</summary>
    public void Prepare(IList<Track> tracks, int index, TimeSpan position)
    {
        if (tracks.Count == 0) return;
        Queue = tracks.ToList();
        _ = Load(Math.Clamp(index, 0, Queue.Count - 1), position, false);
    }

    public void Save()
    {
        settings.Queue = Queue.Take(1000).ToList();
        settings.QueueIndex = Math.Max(Index, 0);
        settings.PositionMs = (long)Engine.Position.TotalMilliseconds;
        settings.Save();
    }

    public DeviceState State()
    {
        var from = Math.Max(Index - 50, 0);
        return new DeviceState
        {
            Track = Current, IsPlaying = IsPlaying, PositionMs = (long)Engine.Position.TotalMilliseconds,
            DurationMs = (long)Engine.Duration.TotalMilliseconds, Queue = Queue.Skip(from).Take(300).ToList(),
            Index = Math.Max(Index - from, 0), At = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
        };
    }
}
