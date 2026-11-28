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
    bool stopping;

    public event Action? Ended;
    public event Action<string>? Failed;

    public bool Exclusive { get; set; } = true;
    public string? DeviceId { get; set; }

    /// <summary>What reaches the sound card, e.g. "Bit-perfect · 24 bits / 96 kHz".</summary>
    public string OutputInfo { get; private set; } = "";

    public bool IsPlaying => output?.PlaybackState == PlaybackState.Playing;
    public TimeSpan Position
    {
        get { try { return reader?.CurrentTime ?? TimeSpan.Zero; } catch { return TimeSpan.Zero; } }
        set { try { if (reader != null) reader.CurrentTime = value < TimeSpan.Zero ? TimeSpan.Zero : value; } catch { } }
    }
    public TimeSpan Duration { get { try { return reader?.TotalTime ?? TimeSpan.Zero; } catch { return TimeSpan.Zero; } } }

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

    /// <summary>Opens a song (the network part runs in the background) and starts it at <paramref name="start"/>.</summary>
    public async Task<bool> Open(string url, TimeSpan start, bool play, bool quiet = false)
    {
        Close();
        MediaFoundationReader r;
        try
        {
            r = await Task.Run(() => new MediaFoundationReader(url, new MediaFoundationReader.MediaFoundationReaderSettings
            {
                RequestFloatOutput = false, // integer PCM, as in the file
                RepositionInRead = true,
            }));
        }
        catch (Exception e) { if (!quiet) Failed?.Invoke("Lecture impossible : " + e.Message); return false; }

        reader = r;
        if (start > TimeSpan.Zero) Position = start;
        var src = r.WaveFormat;
        var exclusive = Exclusive;
        try
        {
            output = Create(exclusive ? AudioClientShareMode.Exclusive : AudioClientShareMode.Shared);
        }
        catch when (exclusive)
        {
            // The card is busy (another app uses it alone) or refuses: Windows' shared mode instead
            exclusive = false;
            try { output = Create(AudioClientShareMode.Shared); }
            catch (Exception e) { Failed?.Invoke("Sortie audio : " + e.Message); return false; }
        }
        catch (Exception e) { Failed?.Invoke("Sortie audio : " + e.Message); return false; }

        var outFmt = output.OutputWaveFormat;
        var exact = exclusive && outFmt != null && outFmt.SampleRate == src.SampleRate && outFmt.BitsPerSample >= src.BitsPerSample;
        OutputInfo = (exact ? "Bit-perfect" : exclusive ? "Converti" : Exclusive ? "Mode partagé (carte occupée)" : "Mode partagé") +
            $" · {src.BitsPerSample} bits / {src.SampleRate / 1000.0:0.#} kHz";
        if (play) output.Play();
        return true;
    }

    WasapiOut Create(AudioClientShareMode mode)
    {
        var o = new WasapiOut(Device(), mode, true, 200);
        o.PlaybackStopped += OnStopped;
        o.Init(reader!);
        return o;
    }

    void OnStopped(object? sender, StoppedEventArgs e)
    {
        if (stopping || sender != output) return;
        if (e.Exception != null) { Failed?.Invoke(e.Exception.Message); return; }
        Ended?.Invoke();
    }

    public void Play() => output?.Play();
    public void Pause() => output?.Pause();

    public void Close()
    {
        stopping = true;
        try { output?.Stop(); } catch { }
        try { output?.Dispose(); } catch { }
        try { reader?.Dispose(); } catch { }
        output = null;
        reader = null;
        stopping = false;
        OutputInfo = "";
    }

    /// <summary>Volume of the sound card itself (in exclusive mode there is no software volume, which would change the bits).</summary>
    public float Volume
    {
        get { try { return Device().AudioEndpointVolume.MasterVolumeLevelScalar; } catch { return 1; } }
        set { try { Device().AudioEndpointVolume.MasterVolumeLevelScalar = Math.Clamp(value, 0, 1); } catch { } }
    }

    public void Dispose() => Close();
}
