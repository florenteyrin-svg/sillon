using System.Text.Json;
using System.Text.Json.Serialization;

namespace Sillon;

public static class Json
{
    public static readonly JsonSerializerOptions Options = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
        NumberHandling = JsonNumberHandling.AllowReadingFromString,
    };
}

/// <summary>A song in the queue: a library song, or "apple:&lt;id&gt;" for an Apple Music one. Same fields as the Android app (shared through "Appareils").</summary>
public class Track
{
    public string Id { get; set; } = "";
    public string Title { get; set; } = "";
    public string Artist { get; set; } = "";
    public string Album { get; set; } = "";
    public string AlbumId { get; set; } = "";
    public string? Artwork { get; set; }
    public int Duration { get; set; }
    public string Quality { get; set; } = "";
    public bool AnimatedCover { get; set; }
    public bool Mixable { get; set; }
    public string ArtistId { get; set; } = "";

    [JsonIgnore] public bool IsCatalog => Id.StartsWith("apple:");
    [JsonIgnore] public string AppleId => Id.StartsWith("apple:") ? Id[6..] : Id;
}

/// <summary>Where the music stopped, kept by the server for every device (Subsonic play queue).</summary>
public class ResumePoint
{
    public string Current { get; set; } = "";
    public long Position { get; set; }
    public string Changed { get; set; } = "";
    public string ChangedBy { get; set; } = "";
    public List<Song> Entry { get; set; } = new();

    public const string ByPc = "Sillon Windows";
    public static string Label(string by) =>
        by.Contains("Android") ? "le téléphone" : by.Contains("Windows") ? "le PC" : by.Length == 0 ? "un autre appareil" : by;
}

public class Song
{
    public string Id { get; set; } = "";
    public string Title { get; set; } = "";
    public string Artist { get; set; } = "";
    public string Album { get; set; } = "";
    public string AlbumId { get; set; } = "";
    public string ArtistId { get; set; } = "";
    public int Duration { get; set; }
    public int Track { get; set; }
    public int DiscNumber { get; set; }
    public string Quality { get; set; } = "";
    public bool AnimatedCover { get; set; }
    public string? Starred { get; set; }
    public int BitDepth { get; set; }
    public int SamplingRate { get; set; }
    public int BitRate { get; set; }
    public string Suffix { get; set; } = "";

    public Track ToTrack() => new()
    {
        Id = Id, Title = Title, Artist = Artist, Album = Album, AlbumId = AlbumId, Duration = Duration,
        Quality = Quality, AnimatedCover = AnimatedCover, ArtistId = ArtistId,
    };
}

public class Album
{
    /// <summary>album | single | compilation: the folder it was sorted into.</summary>
    public string Kind { get; set; } = "";
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Artist { get; set; } = "";
    public string ArtistId { get; set; } = "";
    public int SongCount { get; set; }
    public int Duration { get; set; }
    public int Year { get; set; }
    public string Quality { get; set; } = "";
    public bool AnimatedCover { get; set; }
    public List<Song> Song { get; set; } = new();
}

public class Artist
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public int AlbumCount { get; set; }
    public List<Album> Album { get; set; } = new();
}

public class Playlist
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public int SongCount { get; set; }
    public int Duration { get; set; }
    public bool Smart { get; set; }
    public List<Song> Entry { get; set; } = new();
}

public class RecentItem
{
    public string Kind { get; set; } = "";
    public string Id { get; set; } = "";
    public string Title { get; set; } = "";
    public string Artist { get; set; } = "";
    public string Album { get; set; } = "";
    public string? AlbumId { get; set; }
    public string? Artwork { get; set; }
    public double Duration { get; set; }
    public string? Quality { get; set; }
}

public class CatalogSong
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string ArtistName { get; set; } = "";
    public string AlbumName { get; set; } = "";
    public string? AlbumId { get; set; }
    public long? DurationMs { get; set; }
    public string? ArtworkTemplate { get; set; }
    public bool InLibrary { get; set; }
    public string? LibraryId { get; set; }
    public string? ArtistId { get; set; }

    public Track ToTrack() => InLibrary && LibraryId != null
        ? new Track { Id = LibraryId, Title = Name, Artist = ArtistName, Album = AlbumName, AlbumId = "", Duration = (int)((DurationMs ?? 0) / 1000) }
        : new Track
        {
            Id = "apple:" + Id, Title = Name, Artist = ArtistName, Album = AlbumName, AlbumId = AlbumId ?? "", ArtistId = ArtistId ?? "",
            Artwork = Api.AppleArtwork(ArtworkTemplate, 600), Duration = (int)((DurationMs ?? 0) / 1000),
        };
}

public class CatalogAlbum
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string ArtistName { get; set; } = "";
    public string? Year { get; set; }
    public string? ArtworkTemplate { get; set; }
    public bool InLibrary { get; set; }
    public string? LibraryId { get; set; }
    public List<CatalogSong> Tracks { get; set; } = new();
    public string? ArtistId { get; set; }
    public bool IsSingle { get; set; }
    /// <summary>Apple has this album in Dolby Atmos (a heart also downloads that version, to « Mes Dolby Atmos »).</summary>
    public bool HasAtmos { get; set; }
    [System.Text.Json.Serialization.JsonIgnore] public string ArtistLine => HasAtmos ? ArtistName + " · Dolby Atmos" : ArtistName;
}

public class CatalogArtist
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string? ArtworkTemplate { get; set; }
}

public class CatalogArtistPage
{
    public CatalogArtist? Artist { get; set; }
    public List<CatalogAlbum> Albums { get; set; } = new();
}

public class CatalogPlaylist
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string CuratorName { get; set; } = "";
    public string Description { get; set; } = "";
    public string? ArtworkTemplate { get; set; }
    public List<CatalogSong> Tracks { get; set; } = new();
}

public class DiscoverMood
{
    public string Title { get; set; } = "";
    public List<CatalogPlaylist> Playlists { get; set; } = new();
}

/// <summary>Apple Music's home: the charts of the moment and playlists by mood.</summary>
public class Discover
{
    public List<CatalogSong> TopSongs { get; set; } = new();
    public List<CatalogAlbum> TopAlbums { get; set; } = new();
    public List<CatalogPlaylist> TopPlaylists { get; set; } = new();
    public List<DiscoverMood> Moods { get; set; } = new();
}

/// <summary>A heart put on an Apple Music song: its album downloading to the server, then the song in Favoris.</summary>
public class PendingFavorite
{
    public string Id { get; set; } = "";
    public string Title { get; set; } = "";
    public string Album { get; set; } = "";
    public int Total { get; set; }
    public int Released { get; set; }
    public string State { get; set; } = "";
    public int Imported { get; set; }
    public bool Favorited { get; set; }
    public bool Complete { get; set; }
    public string? Message { get; set; }
    public List<string> MissingAtStart { get; set; } = new();
    public List<string> Missing { get; set; } = new();

    /// <summary>"3, 4" or "CD 2 n°4" for track numbers like "3" or "2-4".</summary>
    public static string Numbers(List<string> n) =>
        string.Join(", ", n.Select(x => x.Contains('-') ? $"CD {x.Split('-')[0]} n°{x.Split('-')[1]}" : x));
}

public class CatalogSearch
{
    public List<CatalogSong> Songs { get; set; } = new();
    public List<CatalogAlbum> Albums { get; set; } = new();
    public List<CatalogArtist> Artists { get; set; } = new();
}

public class LyricLine { public long? Start { get; set; } public string Value { get; set; } = ""; }
public class Lyrics { public bool Synced { get; set; } public List<LyricLine> Line { get; set; } = new(); }

public class DeviceState
{
    public Track? Track { get; set; }
    public bool IsPlaying { get; set; }
    public long PositionMs { get; set; }
    public long DurationMs { get; set; }
    public List<Track> Queue { get; set; } = new();
    public int Index { get; set; }
    public long At { get; set; }
}

public class DeviceInfo
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "";
    public DeviceState? State { get; set; }
}

public class DeviceCommand
{
    public string Action { get; set; } = "";
    public long PositionMs { get; set; }
    public List<Track> Queue { get; set; } = new();
    public int Index { get; set; }
}

public class AlacarteJob
{
    public string Id { get; set; } = "";
    public string Kind { get; set; } = "";
    public string Status { get; set; } = "";
    public double Progress { get; set; }
    public string AlbumTitle { get; set; } = "";
    public string Artist { get; set; } = "";
    public string? ArtworkUrl { get; set; }
    public string? Message { get; set; }
    public string? Error { get; set; }
    public string? CurrentTrack { get; set; }
    public string? AlbumId { get; set; }
    public string? PlaylistId { get; set; }
    /// <summary>The quality asked (atmos for a Dolby Atmos copy): a retry asks the same.</summary>
    public string? Quality { get; set; }
}

public class AlacarteQueue { public List<AlacarteJob> Jobs { get; set; } = new(); public bool Paused { get; set; } public AlacarteDaily? Daily { get; set; } public AlacarteBlockPause? BlockPause { get; set; } }

/// <summary>The queue paused itself: albums failed entirely in a row (Apple blocking). Resumes by itself at Until.</summary>
public class AlacarteBlockPause { public long At { get; set; } public long Until { get; set; } public int Failed { get; set; } }

/// <summary>Songs downloaded over the last 24 hours, against the daily limit (Apple blocks beyond ~1500).</summary>
public class AlacarteDaily { public int Used { get; set; } public int Limit { get; set; } public long? NextFreeAt { get; set; } }
