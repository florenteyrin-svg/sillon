using System.Collections.Concurrent;
using System.IO;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Windows.Media.Imaging;

namespace Sillon;

/// <summary>What the PC keeps from the server between launches: the library lists (shown at once, then refreshed)
/// and the covers (downloaded once, then read from the disk).</summary>
public static class LocalCache
{
    static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Sillon", "cache");
    static readonly string CoverDir = Path.Combine(Dir, "covers");
    static readonly ConcurrentDictionary<string, object> memory = new();
    static readonly JsonSerializerOptions json = new() { PropertyNameCaseInsensitive = true };

    // ---- lists (albums, artists...) ----

    static string ListFile(string key) => Path.Combine(Dir, Hash(App.Settings.ServerUrl + "|" + App.Settings.UserName + "|" + key) + ".json");

    /// <summary>The last copy of a list, from memory or the disk; null the first time.</summary>
    public static T? Get<T>(string key) where T : class
    {
        if (memory.TryGetValue(key, out var v)) return v as T;
        try
        {
            var f = ListFile(key);
            if (!File.Exists(f)) return null;
            var t = JsonSerializer.Deserialize<T>(File.ReadAllText(f), json);
            if (t != null) memory[key] = t;
            return t;
        }
        catch { return null; }
    }

    /// <summary>Keeps a list; true when it differs from the copy kept before.</summary>
    public static bool Put<T>(string key, T value) where T : class
    {
        var text = JsonSerializer.Serialize(value);
        memory[key] = value;
        try
        {
            Directory.CreateDirectory(Dir);
            var f = ListFile(key);
            if (File.Exists(f) && File.ReadAllText(f) == text) return false;
            File.WriteAllText(f + ".tmp", text);
            File.Move(f + ".tmp", f, true);
        }
        catch { }
        return true;
    }

    /// <summary>Shows the kept copy at once (if any) and fetches the fresh one; <paramref name="changed"/> gets it when it differs.
    /// Without a kept copy, waits for the server.</summary>
    public static async Task<T> Load<T>(string key, Func<Task<T>> fetch, Action<T> changed) where T : class
    {
        var kept = Get<T>(key);
        if (kept == null)
        {
            var fresh = await fetch();
            Put(key, fresh);
            return fresh;
        }
        _ = Task.Run(async () =>
        {
            try
            {
                var fresh = await fetch();
                if (Put(key, fresh)) System.Windows.Application.Current.Dispatcher.Invoke(() => changed(fresh));
            }
            catch { }
        });
        return kept;
    }

    // ---- covers ----

    static readonly HttpClient http = new() { Timeout = TimeSpan.FromSeconds(30) };
    static readonly SemaphoreSlim downloads = new(6);
    static readonly ConcurrentDictionary<string, Task<byte[]?>> pending = new();

    /// <summary>The cover file for an address, without the account key (so it survives a new sign-in).</summary>
    static string CoverFile(string url)
    {
        var u = System.Text.RegularExpressions.Regex.Replace(url, @"([?&])apiKey=[^&]*&?", "$1");
        return Path.Combine(CoverDir, Hash(u) + ".jpg");
    }

    public static bool IsWeb(string url) => url.StartsWith("http://") || url.StartsWith("https://");

    /// <summary>The cover decoded at <paramref name="decode"/> pixels, read from the disk or downloaded once; null if none.</summary>
    public static async Task<BitmapImage?> Cover(string url, int decode)
    {
        var file = CoverFile(url);
        byte[]? bytes = null;
        if (File.Exists(file))
        {
            try { bytes = await File.ReadAllBytesAsync(file); File.SetLastAccessTimeUtc(file, DateTime.UtcNow); } catch { }
        }
        bytes ??= await pending.GetOrAdd(file, _ => Download(url, file));
        if (bytes == null || bytes.Length == 0) return null;
        return await Task.Run(() =>
        {
            try
            {
                var bi = new BitmapImage();
                bi.BeginInit();
                bi.StreamSource = new MemoryStream(bytes);
                bi.DecodePixelWidth = decode;
                bi.CacheOption = BitmapCacheOption.OnLoad;
                bi.EndInit();
                bi.Freeze();
                return bi;
            }
            catch { return null; }
        });
    }

    static async Task<byte[]?> Download(string url, string file)
    {
        await downloads.WaitAsync();
        try
        {
            using var res = await http.GetAsync(url);
            if (!res.IsSuccessStatusCode) return null;
            var bytes = await res.Content.ReadAsByteArrayAsync();
            try
            {
                Directory.CreateDirectory(CoverDir);
                await File.WriteAllBytesAsync(file + ".tmp", bytes);
                File.Move(file + ".tmp", file, true);
            }
            catch { }
            return bytes;
        }
        catch { return null; }
        finally { downloads.Release(); pending.TryRemove(file, out _); }
    }

    /// <summary>Keeps the covers under 600 MB, dropping the ones not seen for the longest time.</summary>
    public static void Trim()
    {
        _ = Task.Run(() =>
        {
            try
            {
                if (!Directory.Exists(CoverDir)) return;
                var files = new DirectoryInfo(CoverDir).GetFiles("*.jpg").OrderByDescending(f => f.LastAccessTimeUtc).ToList();
                long total = 0;
                foreach (var f in files)
                {
                    total += f.Length;
                    if (total > 600L * 1024 * 1024) f.Delete();
                }
            }
            catch { }
        });
    }

    static string Hash(string s) => Convert.ToHexString(SHA1.HashData(Encoding.UTF8.GetBytes(s)))[..20].ToLowerInvariant();
}
