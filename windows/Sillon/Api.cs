using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Sillon;

public class ApiException(string message) : Exception(message);

/// <summary>The Sillon server: its Subsonic API (library) and its own API (Apple Music, devices, à la carte...).</summary>
public class Api(Settings settings)
{
    public readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(40) };
    /// <summary>For the few answers that take longer (each call has its own limit).</summary>
    readonly HttpClient patient = new() { Timeout = System.Threading.Timeout.InfiniteTimeSpan };
    string Base => settings.ServerUrl.TrimEnd('/');

    // ---- sign-in ----

    public async Task SignIn(string server, string user, string password)
    {
        var url = server.Trim().TrimEnd('/');
        if (!url.StartsWith("http")) url = "https://" + url;
        var req = new HttpRequestMessage(HttpMethod.Get, url + "/api/me");
        req.Headers.Authorization = new AuthenticationHeaderValue("Basic", Convert.ToBase64String(Encoding.UTF8.GetBytes($"{user}:{password}")));
        using var res = await Http.SendAsync(req);
        if ((int)res.StatusCode == 401) throw new ApiException("Utilisateur ou mot de passe incorrect");
        if (!res.IsSuccessStatusCode) throw new ApiException($"Le serveur répond {(int)res.StatusCode}");
        var me = JsonNode.Parse(await res.Content.ReadAsStringAsync())!;
        settings.ServerUrl = url;
        settings.UserName = me["name"]?.GetValue<string>() ?? user;
        settings.ApiKey = me["apiKey"]?.GetValue<string>() ?? throw new ApiException("Réponse du serveur incomplète");
        settings.Save();
    }

    // ---- addresses loaded directly (player, images) ----

    string WithKey(string path, params (string k, string? v)[] q)
    {
        var sb = new StringBuilder(Base).Append(path).Append(path.Contains('?') ? '&' : '?');
        sb.Append("apiKey=").Append(Uri.EscapeDataString(settings.ApiKey)).Append("&c=sillon-windows&v=1.16.1");
        foreach (var (k, v) in q) if (v != null) sb.Append('&').Append(k).Append('=').Append(Uri.EscapeDataString(v));
        return sb.ToString();
    }

    public string StreamUrl(string id) => WithKey("/rest/stream", ("id", id));
    /// <summary>The song converted by the server to FLAC (lossless) from a moment: for formats Windows cannot read.</summary>
    /// <summary>The song as WAV (uncompressed, same bits): what Windows' player always reads.</summary>
    public string WavStreamUrl(string id) => WithKey("/rest/stream", ("id", id), ("format", "wav"));
    public string FlacStreamUrl(string id, int fromSec) =>
        WithKey("/rest/stream", ("id", id), ("format", "flac"), ("timeOffset", fromSec > 0 ? fromSec.ToString() : null));
    public string CatalogStreamUrl(string appleId, string? albumId) => WithKey("/api/catalog/stream/" + appleId, ("albumId", string.IsNullOrEmpty(albumId) ? null : albumId));
    public string? CoverUrl(string id, int size = 600) => string.IsNullOrEmpty(id) ? null : WithKey("/rest/getCoverArt", ("id", id), ("size", size.ToString()));
    public string ArtistImageUrl(string id) => WithKey("/api/artist-image/" + id);
    public string ServerUrl(string path) => WithKey(path);
    public string ClipThumbUrl(string id) => WithKey("/api/clips/thumb", ("id", id));
    public string ClipVideoUrl(string id) => WithKey("/api/clips/video", ("id", id));

    public static string? AppleArtwork(string? template, int size = 600) =>
        template?.Replace("{w}", size.ToString()).Replace("{h}", size.ToString()).Replace("{f}", "jpg");

    public string? ArtFor(Track t, int size = 600) => t.Artwork ?? CoverUrl(string.IsNullOrEmpty(t.AlbumId) ? t.Id : t.AlbumId, size);

    // ---- Subsonic ----

    async Task<JsonNode?> Subsonic(string method, params (string k, object? v)[] q)
    {
        var url = WithKey("/rest/" + method + "?f=json", q.Where(p => p.v != null).Select(p => (p.k, (string?)Convert.ToString(p.v, System.Globalization.CultureInfo.InvariantCulture))).ToArray());
        var text = await Http.GetStringAsync(url);
        var root = JsonNode.Parse(text)?["subsonic-response"];
        if (root?["status"]?.GetValue<string>() == "failed")
            throw new ApiException(root["error"]?["message"]?.GetValue<string>() ?? "Erreur du serveur");
        return root;
    }

    static T Get<T>(JsonNode? n, params string[] path) where T : new()
    {
        foreach (var p in path) n = n?[p];
        return n == null ? new T() : n.Deserialize<T>(Json.Options) ?? new T();
    }

    public async Task<List<Album>> AlbumList(string type, int size = 60, int offset = 0) =>
        Get<List<Album>>(await Subsonic("getAlbumList2", ("type", type), ("size", size), ("offset", offset)), "albumList2", "album");
    public async Task<Album> Album(string id) => Get<Album>(await Subsonic("getAlbum", ("id", id)), "album");
    public async Task<Song> Song(string id) => Get<Song>(await Subsonic("getSong", ("id", id)), "song");
    public async Task<Artist> Artist(string id) => Get<Artist>(await Subsonic("getArtist", ("id", id)), "artist");
    public async Task<List<Playlist>> Playlists() => Get<List<Playlist>>(await Subsonic("getPlaylists"), "playlists", "playlist");
    public async Task<Playlist> Playlist(string id) => Get<Playlist>(await Subsonic("getPlaylist", ("id", id)), "playlist");
    public async Task<List<Album>> StarredAlbums() => Get<List<Album>>(await Subsonic("getStarred2"), "starred2", "album");
    public async Task<List<Song>> StarredSongs() => Get<List<Song>>(await Subsonic("getStarred2"), "starred2", "song");
    public Task Star(string id, bool on) => Subsonic(on ? "star" : "unstar", ("id", id));
    public Task Scrobble(string id) => Subsonic("scrobble", ("id", id), ("submission", "true"));

    public async Task<List<Artist>> Artists()
    {
        var idx = Get<List<JsonNode>>(await Subsonic("getArtists"), "artists", "index");
        return idx.SelectMany(i => i["artist"]?.Deserialize<List<Artist>>(Json.Options) ?? new()).ToList();
    }

    public async Task<(List<Artist> artists, List<Album> albums, List<Song> songs)> Search(string q)
    {
        var r = await Subsonic("search3", ("query", q), ("songCount", 30), ("albumCount", 12), ("artistCount", 8));
        return (Get<List<Artist>>(r, "searchResult3", "artist"), Get<List<Album>>(r, "searchResult3", "album"), Get<List<Song>>(r, "searchResult3", "song"));
    }

    public async Task<List<Song>> RandomSongs(int size) => Get<List<Song>>(await Subsonic("getRandomSongs", ("size", size)), "randomSongs", "song");

    public async Task<List<Song>> AllSongs(int count, int offset) =>
        Get<List<Song>>(await Subsonic("search3", ("query", ""), ("songCount", count), ("songOffset", offset), ("albumCount", 0), ("artistCount", 0)), "searchResult3", "song");

    public async Task<ResumePoint?> PlayQueue()
    {
        var q = (await Subsonic("getPlayQueue"))?["playQueue"];
        return q?.Deserialize<ResumePoint>(Json.Options);
    }

    /// <summary>Sent in the body: a long queue in the address is refused by the proxies in front of the server.
    /// At most 500 songs, taken around the one playing (so it is always in what is kept).</summary>
    public async Task SavePlayQueue(IList<string> ids, string current, long positionMs)
    {
        var at = Math.Max(0, ids.IndexOf(current));
        var from = Math.Max(0, Math.Min(at - 100, ids.Count - 500));
        var form = ids.Skip(from).Take(500).Select(i => new KeyValuePair<string, string>("id", i))
            .Append(new("current", current)).Append(new("position", positionMs.ToString())).Append(new("c", ResumePoint.ByPc));
        using var res = await Http.PostAsync(WithKey("/rest/savePlayQueue?f=json"), new FormUrlEncodedContent(form));
        res.EnsureSuccessStatusCode();
        var root = JsonNode.Parse(await res.Content.ReadAsStringAsync())?["subsonic-response"];
        if (root?["status"]?.GetValue<string>() == "failed")
            throw new ApiException(root["error"]?["message"]?.GetValue<string>() ?? "Erreur du serveur");
    }

    public async Task<Lyrics> Lyrics(string id)
    {
        var list = Get<List<Lyrics>>(await Subsonic("getLyricsBySongId", ("id", id)), "lyricsList", "structuredLyrics");
        return list.FirstOrDefault() ?? new Lyrics();
    }

    // ---- Sillon's own API ----

    public async Task<string> Call(HttpMethod method, string path, object? body = null, TimeSpan? timeout = null)
    {
        var req = new HttpRequestMessage(method, Base + path);
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", settings.ApiKey);
        if (body != null || method == HttpMethod.Post || method == HttpMethod.Put)
            req.Content = new StringContent(body == null ? "{}" : body as string ?? JsonSerializer.Serialize(body, Json.Options), Encoding.UTF8, "application/json");
        using var cts = new CancellationTokenSource(timeout ?? TimeSpan.FromSeconds(30));
        using var res = await (timeout > Http.Timeout ? patient : Http).SendAsync(req, cts.Token);
        var text = await res.Content.ReadAsStringAsync();
        if (!res.IsSuccessStatusCode)
        {
            string? msg = null;
            try { msg = JsonNode.Parse(text)?["error"]?.GetValue<string>(); } catch { }
            throw new ApiException(msg ?? $"Le serveur répond {(int)res.StatusCode}");
        }
        return text;
    }

    public async Task<T> Call<T>(HttpMethod method, string path, object? body = null, TimeSpan? timeout = null) where T : new() =>
        JsonSerializer.Deserialize<T>(await Call(method, path, body, timeout), Json.Options) ?? new T();

    /// <summary>The first time, the server decodes the whole song: a few seconds, more on a small machine.</summary>
    public Task<SpectrumInfo> Spectrum(string id) => Call<SpectrumInfo>(HttpMethod.Get, "/api/spectrum/" + Uri.EscapeDataString(id), timeout: TimeSpan.FromMinutes(3));
    public Task<byte[]> SpectrumImage(string id, string version) => Http.GetByteArrayAsync(WithKey($"/api/spectrum/{Uri.EscapeDataString(id)}/image", ("v", version)));

    public Task<ClipList> Clips() => Call<ClipList>(HttpMethod.Get, "/api/clips");
    public Task<List<RecentItem>> Recent(int limit = 30) => Call<List<RecentItem>>(HttpMethod.Get, $"/api/recent?limit={limit}");
    public Task<CatalogSearch> CatalogSearch(string q) => Call<CatalogSearch>(HttpMethod.Get, "/api/catalog/search?limit=20&q=" + Uri.EscapeDataString(q));

    /// <summary>An Apple Music page was opened: the server starts fetching its first songs (play is then nearly instant).</summary>
    public Task CatalogPrepare(IEnumerable<CatalogSong> songs)
    {
        var list = songs.Where(x => !x.InLibrary).Take(2).Select(x => new { id = x.Id, albumId = x.AlbumId }).ToList();
        return list.Count == 0 ? Task.CompletedTask : Call(HttpMethod.Post, "/api/catalog/prepare", new { songs = list });
    }

    public Task<PendingFavorite> CatalogFavorite(Track t) => Call<PendingFavorite>(HttpMethod.Post, "/api/catalog/favorite",
        new { songId = t.AppleId, albumId = t.AlbumId, title = t.Title, artist = t.Artist });
    public async Task<List<PendingFavorite>> CatalogFavorites() =>
        JsonNode.Parse(await Call(HttpMethod.Get, "/api/catalog/favorites"))?["favorites"]?.Deserialize<List<PendingFavorite>>(Json.Options) ?? new();

    public Task<Discover> Discover() => Call<Discover>(HttpMethod.Get, "/api/catalog/discover", timeout: TimeSpan.FromMinutes(2));
    public async Task<CatalogPlaylist?> CatalogPlaylist(string id) =>
        JsonNode.Parse(await Call(HttpMethod.Get, "/api/catalog/playlist/" + Uri.EscapeDataString(id)))?["playlist"]?.Deserialize<CatalogPlaylist>(Json.Options);
    public Task<CatalogArtistPage> CatalogArtist(string id) => Call<CatalogArtistPage>(HttpMethod.Get, "/api/catalog/artist/" + id);
    public async Task<List<CatalogSong>> CatalogArtistTop(string id) =>
        JsonNode.Parse(await Call(HttpMethod.Get, $"/api/catalog/artist/{id}/top"))?["songs"]?.Deserialize<List<CatalogSong>>(Json.Options) ?? new();

    public async Task<CatalogAlbum?> CatalogAlbum(string id) =>
        JsonNode.Parse(await Call(HttpMethod.Get, "/api/catalog/album/" + id))?["album"]?.Deserialize<CatalogAlbum>(Json.Options);

    /// <summary>Tells the server an Apple Music song is about to play: it starts fetching it at once.</summary>
    public Task CatalogPlay(Track t) => Call(HttpMethod.Post, "/api/catalog/play", new
    {
        id = t.AppleId, albumId = t.AlbumId, title = t.Title, artist = t.Artist, album = t.Album, artwork = t.Artwork ?? "", duration = t.Duration,
    });

    /// <summary>Apple Music → the music library on the server (à la carte).</summary>
    public Task Download(string type, string id, string? albumId = null) =>
        Call(HttpMethod.Post, "/api/catalog/download", albumId == null ? new { type, id } : new { type, id, albumId });

    public Task<string> Alacarte(HttpMethod method, string path, object? body = null) => Call(method, "/api/alacarte/" + path, body);

    // ---- "Appareils" ----

    public async Task<List<DeviceInfo>> Devices() =>
        JsonNode.Parse(await Call(HttpMethod.Get, "/api/devices"))?["devices"]?.Deserialize<List<DeviceInfo>>(Json.Options) ?? new();

    public Task SendCommand(string deviceId, DeviceCommand cmd) => Call(HttpMethod.Post, $"/api/devices/{deviceId}/command", cmd);

    public Task ReportState(string deviceId, string name, DeviceState state) =>
        Call(HttpMethod.Post, $"/api/devices/{deviceId}/state", new { name, kind = "windows", state });

    public async Task<List<DeviceCommand>> PollCommands(string deviceId, string name) =>
        JsonNode.Parse(await Call(HttpMethod.Get, $"/api/devices/{deviceId}/commands?kind=windows&name={Uri.EscapeDataString(name)}", null, TimeSpan.FromSeconds(40)))
            ?["commands"]?.Deserialize<List<DeviceCommand>>(Json.Options) ?? new();
}
