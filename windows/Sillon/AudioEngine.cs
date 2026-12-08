using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace Sillon;

/// <summary>
/// Plays one song at a time. Bit-perfect when possible: the file is decoded by Windows (Media Foundation:
/// FLAC, ALAC, MP3, AAC, WAV...) to plain PCM at its own sample rate and bit depth, and sent to the sound card
/// in WASAPI exclusive mode, so nothing in Windows mixes or resamples it. If the card refuses that format,
/// NAudio converts to the closest one it accepts, and the player says so ("Converti").
/// </summary>
public sealed class AudioEngine : IDisposable
{
    MediaFoundationReader? reader;
    WasapiOut? output;
    int openGen;
    bool stopping;

    public event Action? Ended;
    public event Action<string>? Failed;

    public bool Exclusive { get; set; } = true;
    public string? DeviceId { get; set; }

    /// <summary>What reaches the sound card, e.g. "Bit-perfect · 24 bits / 96 kHz".</summary>
    public string OutputInfo { get; private set; } = "";

    /// <summary>Why bit-perfect was refused, when it was.</summary>
    public string OutputDetail { get; private set; } = "";

    public bool IsPlaying => output?.PlaybackState == PlaybackState.Playing;
    /// <summary>A song converted by the server from a moment: where its stream starts in the song.</summary>
    public TimeSpan Offset { get; set; }
    /// <summary>The song's length when the stream does not know it (converted on the fly).</summary>
    public TimeSpan? DurationHint { get; set; }

    public TimeSpan Position
    {
        get { try { return (reader?.CurrentTime ?? TimeSpan.Zero) + Offset; } catch { return Offset; } }
        set { try { if (reader != null) { var t = value - Offset; reader.CurrentTime = t < TimeSpan.Zero ? TimeSpan.Zero : t; } } catch { } }
    }
    public TimeSpan Duration
    {
        get
        {
            if (DurationHint is TimeSpan d) return d;
            try { return reader?.TotalTime ?? TimeSpan.Zero; } catch { return TimeSpan.Zero; }
        }
    }

    public static List<(string id, string name)> Devices()
    {
        using var en = new MMDeviceEnumerator();
        return en.EnumerateAudioEndPoints(DataFlow.Render, NAudio.CoreAudioApi.DeviceState.Active).Select(d => (d.ID, d.FriendlyName)).ToList();
    }

    MMDevice Device()
    {
        var en = new MMDeviceEnumerator();
        if (DeviceId != null)
            try { return en.GetDevice(DeviceId); } catch { }
        return en.GetDefaultAudioEndpoint(DataFlow.Render, Role.Multimedia);
    }

    IWaveProvider? source;      // what is sent to the card (the decoder, or the decoder padded to the card's format)
    bool sentExclusive;         // the card is held alone (bit-perfect)
    bool released;              // paused in exclusive mode: the card is given back to Windows (games, videos...)
    bool heldAlone;             // the card was taken from the other apps (they are woken up when it is given back)

    /// <summary>Gives the card back to the other apps, if Sillon held it alone.</summary>
    void GiveBack()
    {
        RestoreWindowsVolume();
        if (!heldAlone) return;
        heldAlone = false;
        WindowsAudio.WakeOtherApps();
    }

    static MediaFoundationReader OpenReader(string url) => new(url, new MediaFoundationReader.MediaFoundationReaderSettings
    {
        RequestFloatOutput = false, // integer PCM, as in the file
        RepositionInRead = true,
    });

    // ---- gapless: the next song is opened in advance and joined to the current one inside the same output ----

    ChainProvider? chain;
    WaveFormat? srcFormat;   // decoded format of the song playing
    WaveFormat? padFormat;   // the card's format when held alone (samples padded to it), else null

    /// <summary>Raised (on the audio thread) when playback has moved on to the prepared song, with no gap.</summary>
    public event Action? Advanced;

    public bool HasPrepared => chain?.HasNext == true;

    /// <summary>
    /// Opens the next song now (network included), so it can follow the current one without a gap. Only when it
    /// has the same sample rate, channels and bits (the output cannot change format without being reopened).
    /// <paramref name="wanted"/> says whether it is still the song to play next once it is open.
    /// </summary>
    public async Task<bool> Prepare(string url, Func<bool> wanted)
    {
        var c = chain; var sf = srcFormat;
        if (c == null || sf == null || stopping) return false;
        if (c.HasNext) return true;
        MediaFoundationReader r;
        try { r = await Task.Run(() => OpenReader(url)); }
        catch { return false; }
        var wf = r.WaveFormat;
        var same = wf.SampleRate == sf.SampleRate && wf.Channels == sf.Channels && wf.BitsPerSample == sf.BitsPerSample;
        if (!same || chain != c || stopping || !wanted()) { r.Dispose(); return false; }
        IWaveProvider p = padFormat != null ? new PadProvider(r, wf.BitsPerSample, padFormat) : r;
        c.SetNext(new Prepared(r, p));
        return true;
    }

    public void CancelPrepared() => chain?.SetNext(null);

    void OnChainSwitch(Prepared next)
    {
        var old = reader;
        reader = next.Reader;
        Offset = TimeSpan.Zero;
        DurationHint = null;
        if (old != null) Task.Run(() => { try { old.Dispose(); } catch { } });
        Advanced?.Invoke();
    }

    /// <summary>Opens a song (the network part runs in the background) and starts it at <paramref name="start"/>.</summary>
    public async Task<bool> Open(string url, TimeSpan start, bool play, bool quiet = false)
    {
        // Skipping fast starts several opens at once: only the newest may take the output. An older one that
        // finishes later must not create a second output (it would keep playing, out of reach).
        var gen = ++openGen;
        Close();
        MediaFoundationReader r;
        try
        {
            r = await Task.Run(() =>
            {
                var x = OpenReader(url);
                // Windows' reader ignores a place asked before it has read anything (the sound started from 0
                // while the cursor showed 2:11): a little is read first, then the place is taken
                if (start > TimeSpan.Zero) WarmUp(x);
                return x;
            });
        }
        catch (Exception e) { if (!quiet && gen == openGen) Failed?.Invoke("Lecture impossible : " + e.Message); return false; }
        if (gen != openGen) { try { r.Dispose(); } catch { } return false; }

        Close(); // nothing may stay open from before
        reader = r;
        startAt = null;
        userMoved = false;
        if (start > TimeSpan.Zero) { Position = start; startAt = start; }
        if (!OpenOutput()) return false;
        if (play) StartOutput();
        return true;
    }

    static void WarmUp(MediaFoundationReader r)
    {
        try
        {
            var f = r.WaveFormat;
            var n = Math.Max(f.BlockAlign, f.AverageBytesPerSecond / 20 / f.BlockAlign * f.BlockAlign); // ~50 ms
            r.Read(new byte[n], 0, n);
        }
        catch { }
    }

    /// <summary>The user chose another moment: the start place is no longer checked.</summary>
    public void ForgetStart() { startAt = null; userMoved = true; }
    bool userMoved;

    TimeSpan? startAt; // where the song must start (resumed at a moment), checked once it really plays

    /// <summary>
    /// Starts the sound. A song opened at a moment (resumed from the phone or after a restart) is checked once
    /// it plays: some streams ignore the place asked before their first sound and start from the beginning.
    /// </summary>
    void StartOutput()
    {
        output?.Play();
        if (startAt is not TimeSpan s) return;
        startAt = null;
        var r = reader;
        var clock = System.Diagnostics.Stopwatch.StartNew();
        Task.Run(async () =>
        {
            await Task.Delay(300);
            // The cursor may show the right place while the sound started from 0: the place is taken again
            // (already right: a jump of a few milliseconds, not heard)
            try { if (reader == r && r != null && startAt == null && !userMoved) Position = s + clock.Elapsed; } catch { }
        });
    }

    /// <summary>
    /// Bit-perfect: the card is asked, format by format, what it accepts at the file's own sample rate (in the
    /// "extensible" description sound cards need above 16 bits: 24 bits packed, or 24 bits in 32 as on most
    /// cards). The samples are only padded with zeros to fit, never changed. A card that accepts none of them,
    /// or is held by another app, gets Windows' shared mode.
    /// </summary>
    bool OpenOutput()
    {
        var src = reader!.WaveFormat;
        sentExclusive = false;
        string? why = null;
        if (Exclusive && src.Encoding is WaveFormatEncoding.Pcm or WaveFormatEncoding.Extensible && src.BitsPerSample is 16 or 24 or 32)
        {
            // Each format the card may take, actually tried (the card's answer is the only one that counts)
            foreach (var (fmt, c, v) in ExclusiveFormats(src))
            {
                try
                {
                    var pad = new PadProvider(reader, src.BitsPerSample, fmt);
                    chain = new ChainProvider(pad, OnChainSwitch);
                    output = Create(AudioClientShareMode.Exclusive, chain);
                    source = pad;
                    padFormat = fmt;
                    sentExclusive = true;
                    break;
                }
                catch (Exception e)
                {
                    output = null;
                    chain = null;
                    var reason = Reason(e);
                    // Another app holds the card: no other format would change that
                    if (reason.busy) { why = reason.text; break; }
                    why ??= reason.text;
                }
            }
        }
        if (!sentExclusive)
        {
            try
            {
                chain = new ChainProvider(reader!, OnChainSwitch);
                source = reader;
                padFormat = null;
                output = Create(AudioClientShareMode.Shared, chain);
            }
            catch (Exception e) { chain = null; Failed?.Invoke("Sortie audio : " + e.Message); return false; }
        }
        srcFormat = src;
        OutputDetail = why ?? "";
        if (sentExclusive) heldAlone = true; else GiveBack();
        ApplyVolume();
        OutputInfo = (sentExclusive ? "Bit-perfect" : Exclusive ? $"Partagé ({why ?? "format refusé"})" : "Partagé") +
            $" · {src.BitsPerSample} bits / {src.SampleRate / 1000.0:0.#} kHz";
        return true;
    }

    static IEnumerable<(WaveFormat format, int container, int valid)> ExclusiveFormats(WaveFormat src)
    {
        var bits = src.BitsPerSample;
        // (container, valid bits): exact first, then the same bits in a bigger container (24 in 32 on most cards)
        var tries = new List<(int c, int v)> { (bits, bits) };
        if (bits <= 24) tries.Add((32, bits));
        if (bits == 16) tries.Add((24, 16));
        tries.Add((32, 32));
        foreach (var (c, v) in tries.Distinct()) yield return (Extensible(src.SampleRate, c, v, src.Channels), c, v);
    }

    /// <summary>Why Windows refused the card alone, in words.</summary>
    static (string text, bool busy) Reason(Exception e)
    {
        var code = (uint)e.HResult;
        return code switch
        {
            0x8889000A => ("carte utilisée par une autre appli : navigateur, jeu, Discord…", true), // AUDCLNT_E_DEVICE_IN_USE
            0x8889000E => ("mode exclusif interdit dans les réglages de Windows", true),           // AUDCLNT_E_EXCLUSIVE_MODE_NOT_ALLOWED
            0x88890004 => ("carte son débranchée ou changée", true),                               // AUDCLNT_E_DEVICE_INVALIDATED
            0x88890008 => ("format refusé par la carte", false),                                    // AUDCLNT_E_UNSUPPORTED_FORMAT
            _ => ($"refus de la carte : {e.Message}", false),
        };
    }

    static WaveFormat Extensible(int rate, int container, int valid, int channels)
    {
        var f = new WaveFormatExtensible(rate, container, channels);
        // NAudio fills "valid bits" with the container size: set the real ones (24 bits in a 32-bit container)
        typeof(WaveFormatExtensible).GetField("wValidBitsPerSample", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance)
            ?.SetValue(f, (short)valid);
        return f;
    }

    WasapiOut Create(AudioClientShareMode mode, IWaveProvider from)
    {
        var o = new WasapiOut(Device(), mode, true, 200);
        o.PlaybackStopped += OnStopped;
        o.Init(from);
        return o;
    }

    void OnStopped(object? sender, StoppedEventArgs e)
    {
        if (stopping || sender != output) return;
        if (e.Exception != null) { Failed?.Invoke(e.Exception.Message); return; }
        Ended?.Invoke();
    }

    public void Play()
    {
        if (released && reader != null)
        {
            // Back from pause: the card is taken again (bit-perfect) where the song stopped
            released = false;
            if (!OpenOutput()) return;
        }
        StartOutput();
    }

    public void Pause()
    {
        output?.Pause();
        // In bit-perfect the card belongs to Sillon alone: at pause it is given back to Windows, so a game or a
        // video can be heard. The song stays where it is.
        if (sentExclusive && output != null)
        {
            stopping = true;
            try { output.Stop(); } catch { }
            try { output.Dispose(); } catch { }
            stopping = false;
            output = null;
            chain?.SetNext(null);
            chain = null;
            released = true;
            GiveBack();
        }
    }

    /// <summary>Sillon closes: the card, Windows' volume and the other apps' sound are given back.</summary>
    public void ReleaseForExit()
    {
        var wake = heldAlone;
        heldAlone = false;
        Close();
        if (wake) { Thread.Sleep(300); WindowsAudio.WakeNow(); }
    }

    public void Close()
    {
        stopping = true;
        try { output?.Stop(); } catch { }
        try { output?.Dispose(); } catch { }
        try { reader?.Dispose(); } catch { }
        chain?.SetNext(null);
        chain = null;
        srcFormat = null;
        padFormat = null;
        output = null;
        reader = null;
        source = null;
        released = false;
        startAt = null;
        Offset = TimeSpan.Zero;
        DurationHint = null;
        RestoreWindowsVolume();
        stopping = false;
        OutputInfo = "";
    }

    // ---- volume ----
    // Partagé: Sillon's own volume (like any app in Windows' mixer): Windows' volume is not touched.
    // Bit-perfect: no software volume is possible without changing the bits, so the card's volume is used, but
    // only while Sillon holds the card: Windows' own level is put back as soon as the card is given back.
    float appVolume = 1f;
    float? windowsVolume; // the card's level before Sillon took it alone

    public float Volume
    {
        get => appVolume;
        set
        {
            appVolume = Math.Clamp(value, 0, 1);
            ApplyVolume();
        }
    }

    void ApplyVolume()
    {
        try
        {
            if (sentExclusive && output != null)
            {
                var ep = Device().AudioEndpointVolume;
                windowsVolume ??= ep.MasterVolumeLevelScalar;
                ep.MasterVolumeLevelScalar = appVolume;
            }
            else if (output != null)
            {
                // Sillon's own stream only (WasapiOut.Volume would move the whole card, so Windows' volume)
                var asv = output.AudioStreamVolume;
                var levels = new float[asv.ChannelCount];
                Array.Fill(levels, appVolume);
                asv.SetAllVolumes(levels);
            }
        }
        catch { }
    }

    void RestoreWindowsVolume()
    {
        if (windowsVolume is not float v) return;
        try { Device().AudioEndpointVolume.MasterVolumeLevelScalar = v; } catch { }
        windowsVolume = null;
    }

    public void Dispose() => Close();
}

/// <summary>
/// Puts each sample of the decoded song, unchanged, into the container the sound card wants (e.g. 24 bits
/// inside 32): the extra low bits are zeros, so what the card plays is exactly the file.
/// </summary>
sealed class PadProvider : IWaveProvider
{
    readonly IWaveProvider src;
    readonly int srcBytes, dstBytes;
    byte[] buf = Array.Empty<byte>();

    public PadProvider(IWaveProvider src, int srcBits, WaveFormat target)
    {
        this.src = src;
        srcBytes = srcBits / 8;
        dstBytes = target.BitsPerSample / 8;
        WaveFormat = target;
    }

    public WaveFormat WaveFormat { get; }

    public int Read(byte[] buffer, int offset, int count)
    {
        var samples = count / dstBytes;
        var need = samples * srcBytes;
        if (buf.Length < need) buf = new byte[need];
        var got = 0;
        while (got < need)
        {
            var n = src.Read(buf, got, need - got);
            if (n <= 0) break;
            got += n;
        }
        var count2 = got / srcBytes;
        for (int i = 0; i < count2; i++)
        {
            // The sample, left-aligned in 32 bits
            int si = i * srcBytes;
            uint v = srcBytes switch
            {
                2 => (uint)(buf[si] << 16 | buf[si + 1] << 24),
                3 => (uint)(buf[si] << 8 | buf[si + 1] << 16 | buf[si + 2] << 24),
                _ => (uint)(buf[si] | buf[si + 1] << 8 | buf[si + 2] << 16 | buf[si + 3] << 24),
            };
            // Its top bytes, in the card's container
            int di = offset + i * dstBytes;
            for (int k = 0; k < dstBytes; k++) buffer[di + k] = (byte)(v >> (8 * (4 - dstBytes + k)));
        }
        return count2 * dstBytes;
    }
}

/// <summary>The next song, open and ready to follow.</summary>
sealed class Prepared(MediaFoundationReader reader, IWaveProvider provider) : IDisposable
{
    public MediaFoundationReader Reader { get; } = reader;
    public IWaveProvider Provider { get; } = provider;
    public void Dispose() { try { Reader.Dispose(); } catch { } }
}

/// <summary>
/// What the sound card is fed from: the song playing, then, when its last sample has been read, the prepared
/// next song in the very same buffer. The card never stops in between, so there is no gap between songs.
/// </summary>
sealed class ChainProvider : IWaveProvider
{
    IWaveProvider current;
    Prepared? next;
    readonly Action<Prepared> switched;

    public ChainProvider(IWaveProvider first, Action<Prepared> switched)
    {
        current = first;
        this.switched = switched;
        WaveFormat = first.WaveFormat;
    }

    public WaveFormat WaveFormat { get; }
    public bool HasNext => Volatile.Read(ref next) != null;

    public void SetNext(Prepared? p) => Interlocked.Exchange(ref next, p)?.Dispose();

    public int Read(byte[] buffer, int offset, int count)
    {
        var total = 0;
        while (total < count)
        {
            var n = current.Read(buffer, offset + total, count - total);
            if (n > 0) { total += n; continue; }
            var nx = Interlocked.Exchange(ref next, null);
            if (nx == null) break;
            current = nx.Provider;
            switched(nx);
        }
        return total;
    }
}
