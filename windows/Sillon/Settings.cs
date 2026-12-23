using System.IO;
using System.Text.Json;

namespace Sillon;

/// <summary>Settings kept in %APPDATA%\Sillon\settings.json (the password is never stored, only the account's key).</summary>
public class Settings
{
    public string ServerUrl { get; set; } = "";
    public string UserName { get; set; } = "";
    public string ApiKey { get; set; } = "";
    public string DeviceId { get; set; } = Guid.NewGuid().ToString();
    public string MaUrl { get; set; } = "http://10.0.0.2:8095";
    public string MaToken { get; set; } = "";
    /// <summary>Bit-perfect: the sound card is used alone (WASAPI exclusive), the file's format sent as is.</summary>
    public bool Exclusive { get; set; } = true;
    public string? OutputDeviceId { get; set; }
    /// <summary>The theme (Look.cs), the same on every device; ThemeToSend: picked here, the server does not know yet.</summary>
    public string Theme { get; set; } = "classic";
    public bool ThemeToSend { get; set; }
    /// <summary>The big player: "objet" (record, CD, cassette...) or "original" (the cover), like on the phone.</summary>
    public string PlayerSkin { get; set; } = "objet";
    public double WindowWidth { get; set; } = 1280;
    public double WindowHeight { get; set; } = 800;
    public List<Track> Queue { get; set; } = new();
    public int QueueIndex { get; set; }
    public long PositionMs { get; set; }
    /// <summary>Sillon's own volume (0..1).</summary>
    public float Volume { get; set; } = 1f;
    /// <summary>When this PC last saved where it is to the server (ms): a newer save from another device is taken over.</summary>
    public long QueueSavedAt { get; set; }

    /// <summary>MiniDisc: the « À graver » list, the disc name and the mode (sp, lp2, lp4).</summary>
    public List<Track> MdBasket { get; set; } = new();
    public string MdTitle { get; set; } = "";
    public string MdMode { get; set; } = "lp2";
    /// <summary>Where « À graver » goes: "md" (MiniDisc) or "cd" (audio CD).</summary>
    public string MdTarget { get; set; } = "md";

    public bool IsSignedIn => ServerUrl.Length > 0 && ApiKey.Length > 0;

    static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Sillon");
    static readonly string FilePath = Path.Combine(Dir, "settings.json");

    public static Settings Load()
    {
        try { return JsonSerializer.Deserialize<Settings>(File.ReadAllText(FilePath), Json.Options) ?? new(); }
        catch { return new(); }
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(Dir);
            var tmp = FilePath + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(this, Json.Options));
            File.Move(tmp, FilePath, true);
        }
        catch { }
    }
}
