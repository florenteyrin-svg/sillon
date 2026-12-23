package app.sillon.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ---- Library (Subsonic API of the Sillon server) ----

@Serializable
data class Song(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumId: String = "",
    val artistId: String = "",
    val coverArt: String = "",
    val duration: Int = 0,
    val track: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val suffix: String = "",
    val bitRate: Int = 0,
    val bitDepth: Int = 0,
    val samplingRate: Int = 0,
    val quality: String = "",
    val animatedCover: Boolean = false,
    val starred: String? = null,
    val size: Long = 0, // bytes of the file on the server
)

@Serializable
data class Album(
    val id: String,
    val kind: String = "", // album | single | compilation: the folder it was sorted into
    val name: String = "",
    val artist: String = "",
    val artistId: String = "",
    val coverArt: String = "",
    val songCount: Int = 0,
    val duration: Int = 0,
    val year: Int = 0,
    val quality: String = "",
    val animatedCover: Boolean = false,
    val song: List<Song> = emptyList(),
)

/** The albums by kind, in the order shown; the kinds with nothing are left out. */
fun List<Album>.byKind(): List<Pair<String, List<Album>>> = listOf(
    "Albums" to filter { it.kind != "single" && it.kind != "compilation" },
    "Singles et EP" to filter { it.kind == "single" },
    "Compilations" to filter { it.kind == "compilation" },
).filter { it.second.isNotEmpty() }

@Serializable
data class Artist(
    val id: String,
    val name: String = "",
    val albumCount: Int = 0,
    val album: List<Album> = emptyList(),
)

@Serializable
data class Playlist(
    val id: String,
    val name: String = "",
    val songCount: Int = 0,
    val duration: Int = 0,
    val smart: Boolean = false,
    val coverArt: String = "",
    val entry: List<Song> = emptyList(),
)

@Serializable
data class PlayQueue(
    val current: String = "",
    val position: Long = 0,
    val entry: List<Song> = emptyList(),
    val changed: String = "",
    val changedBy: String = "",
)

/** The name each app gives itself when it saves where it is ("c"), and how it reads to the person. */
const val QUEUE_BY_PHONE = "Sillon Android"
fun queueDeviceLabel(by: String) = when {
    by.contains("Android") -> "le téléphone"
    by.contains("Windows") -> "le PC"
    by.isBlank() -> "un autre appareil"
    else -> by
}

// ---- Apple Music catalog, through à la carte ----

@Serializable
data class CatalogSong(
    val id: String,
    val name: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val albumId: String? = null,
    val durationMs: Long? = null,
    val trackNumber: Int? = null,
    val artworkTemplate: String? = null,
    val inLibrary: Boolean = false,
    val libraryId: String? = null,
    val artistId: String? = null,
)

@Serializable
data class CatalogAlbum(
    val id: String,
    val name: String = "",
    val artistName: String = "",
    val year: String? = null,
    val trackCount: Int? = null,
    val artworkTemplate: String? = null,
    val inLibrary: Boolean = false,
    val libraryId: String? = null,
    val tracks: List<CatalogSong> = emptyList(),
    val animatedVideo: String? = null, // Apple's animated cover (HLS), when the album has one
    val artistId: String? = null,
    val isSingle: Boolean = false,
    val hasAtmos: Boolean = false, // Apple has it in Dolby Atmos (a heart also downloads that version)
) {
    /** Its songs, each with what only the album says. */
    val songs: List<CatalogSong> get() = tracks.map {
        it.copy(albumId = it.albumId ?: id, albumName = it.albumName.ifEmpty { name }, artworkTemplate = it.artworkTemplate ?: artworkTemplate)
    }
    val artistLine: String get() = if (hasAtmos) "$artistName · Dolby Atmos" else artistName
}

@Serializable
data class CatalogArtist(val id: String, val name: String = "", val artworkTemplate: String? = null)

@Serializable
data class CatalogPlaylist(
    val id: String,
    val name: String = "",
    val curatorName: String = "",
    val description: String = "",
    val trackCount: Int? = null,
    val artworkTemplate: String? = null,
    val tracks: List<CatalogSong> = emptyList(),
)

@Serializable
data class CatalogPlaylistResponse(val playlist: CatalogPlaylist? = null)

@Serializable
data class DiscoverMood(val title: String = "", val playlists: List<CatalogPlaylist> = emptyList())

/** The Apple Music tab's home: the charts of the moment and playlists by mood. */
@Serializable
data class Discover(
    val topSongs: List<CatalogSong> = emptyList(),
    val topAlbums: List<CatalogAlbum> = emptyList(),
    val topPlaylists: List<CatalogPlaylist> = emptyList(),
    val moods: List<DiscoverMood> = emptyList(),
)

/** A heart put on an Apple Music song: its album downloading to the server, then the song in Favoris. */
@Serializable
data class PendingFavorite(
    val id: String = "",
    val songId: String = "",
    val albumId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val total: Int = 0,
    val released: Int = 0,
    val state: String = "",
    val imported: Int = 0,
    val favorited: Boolean = false,
    val complete: Boolean = false,
    val message: String? = null,
    val missingAtStart: List<String> = emptyList(), // track numbers not out (or not listed) when the heart was put
    val missing: List<String> = emptyList(),        // track numbers not in the library at the end
)

/** "3, 4" or "CD 2 : 4" for track numbers like "3" or "2-4". */
fun trackList(numbers: List<String>): String = numbers.joinToString(", ") { n ->
    if ('-' in n) "CD ${n.substringBefore('-')} n°${n.substringAfter('-')}" else n
}

@Serializable
data class PendingFavorites(val favorites: List<PendingFavorite> = emptyList())

/** An Apple Music artist page: the artist and their albums. */
@Serializable
data class CatalogArtistPage(val artist: CatalogArtist? = null, val albums: List<CatalogAlbum> = emptyList())

@Serializable
data class CatalogSearch(
    val songs: List<CatalogSong> = emptyList(),
    val albums: List<CatalogAlbum> = emptyList(),
    val artists: List<CatalogArtist> = emptyList(),
)

@Serializable
data class CatalogAlbumResponse(val album: CatalogAlbum? = null)

@Serializable
data class DownloadJob(
    val id: String = "",
    val status: String = "",
    val albumTitle: String? = null,
    val albumId: String? = null,
    val songId: String? = null,
    val progress: Double? = null,
    val percent: Double? = null,
)

@Serializable
data class RecentItem(
    val kind: String, // library | catalog
    val id: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumId: String? = null,
    val artwork: String? = null,
    val quality: String? = null,
    val duration: Double = 0.0,
    val playedAt: Long = 0,
    val cached: Boolean = false,
)

@Serializable
data class Me(val name: String, val admin: Boolean = false, val apiKey: String)

@Serializable
data class LibraryStatus(
    val tracks: Int = 0,
    val albums: Int = 0,
    val artists: Int = 0,
    val hires: Int = 0,
    val cd: Int = 0,
    val lossy: Int = 0,
    val scanning: Boolean = false,
)

/** Apple artwork templates look like ".../{w}x{h}bb.jpg". */
fun appleArtwork(template: String?, size: Int = 600): String? =
    template?.replace("{w}", size.toString())?.replace("{h}", size.toString())?.replace("{f}", "jpg")

/** "Mes Playlists" etc.: smaller helpers used across screens. */
fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%d:%02d".format(m, s)
}

@Serializable
internal data class SubsonicError(val code: Int = 0, val message: String = "")

@Serializable
internal data class SubsonicEnvelope(@SerialName("subsonic-response") val response: kotlinx.serialization.json.JsonObject)

/** A download in à la carte's queue (album, song or playlist). */
@Serializable
data class AlacarteJob(
    val id: String = "",
    val kind: String = "",
    val status: String = "",        // queued, running, done, failed
    val progress: Double = 0.0,     // percent
    val albumTitle: String = "",
    val artist: String = "",
    val artworkUrl: String? = null,
    val message: String? = null,
    val error: String? = null,
    val currentTrack: String? = null,
    val albumId: String? = null,
    val playlistId: String? = null,
)

@Serializable
data class AlacarteQueue(val jobs: List<AlacarteJob> = emptyList(), val paused: Boolean = false)

@Serializable
data class AlacarteSettings(
    val quality: String? = null,
    val downloadLyrics: Boolean = false,
    val explicitFilter: String = "explicit",
    val autoDownloadsEnabled: Boolean = false,
    val appleEmailMasked: String? = null,
    val hasAppleCreds: Boolean = false,
    val hasMediaUserToken: Boolean = false,
    val storefront: String? = null,
    val hardBlockReason: String? = null,
)

@Serializable
data class AppleLoginPhase(val phase: String? = null, val hint: String? = null, val error: String? = null)

@Serializable
data class AppleLogin(val inProgress: Boolean = false, val status: AppleLoginPhase? = null)

/** A maintenance job of à la carte (lyrics, animated covers, tags, artists). */
@Serializable
data class Backfill(
    val running: Boolean = false,
    val scanned: Int? = null,
    val total: Int? = null,
    val added: Int? = null,
    val updated: Int? = null,
    val failed: Int? = null,
    val current: kotlinx.serialization.json.JsonElement? = null,
    val finishedAt: Long? = null,
    val error: String? = null,
)

@Serializable
data class LyricLine(val start: Long? = null, val value: String = "")

@Serializable
data class Lyrics(val synced: Boolean = false, val line: List<LyricLine> = emptyList())

@Serializable
data class JellyfinImport(val total: Int = 0, val imported: Int = 0, val missing: List<String>? = null,
                          val played: Int = 0, val playsImported: Int = 0)

/** The "Favoris" playlist the server lists with the others: the songs marked with the heart. */
const val FAVORITES_ID = "pl-favoris"

/** "Les plus écoutés": the 100 songs played most (Sillon and Jellyfin's history). */
const val MOST_PLAYED_ID = "pl-plus-ecoutes"

/** A music video in Mes Clips (id = "Artiste/Titre.mp4"). */
@Serializable
data class LocalClip(val id: String, val artist: String = "", val title: String = "", val size: Long = 0, val added: Long = 0, val hasThumb: Boolean = false,
    val album: String? = null, val track: Int = 0)

/** A music video of the Apple Music catalog (à la carte's clips search). */
@Serializable
data class AppleClip(
    val id: String,
    val name: String = "",
    val artistName: String = "",
    val artistId: String? = null,
    val year: String? = null,
    val durationMs: Long? = null,
    val has4K: Boolean = false,
    val artwork: String? = null,
    val inLibrary: Boolean = false,
    val job: ClipJob? = null,
    val album: ClipAlbum? = null,
)

/** The album a clip goes with: its folder in Mes Clips ("Artiste - Album", the song's number). */
@Serializable
data class ClipAlbum(val id: String = "", val name: String = "", val artistName: String? = null, val trackNumber: Int? = null)

@Serializable
data class ClipJob(
    val id: String = "",
    val clipId: String = "",
    val name: String = "",
    val artistName: String = "",
    val status: String = "",
    val progress: Double = 0.0,
    val message: String? = null,
    val error: String? = null,
)

@Serializable
data class AppleClipArtist(val id: String, val name: String = "", val artwork: String? = null)

/** What the server measured in a song's file (see its spectrum.go). [level]: good, doubt, bad, info. */
@Serializable
data class SpectrumInfo(
    val codec: String = "", val lossless: Boolean = false, val sampleRate: Int = 0, val bitDepth: Int = 0, val bitrate: Int = 0,
    val duration: Double = 0.0, val maxHz: Int = 0, val cutoffHz: Int = 0,
    val level: String = "info", val verdict: String = "", val detail: String = "", val version: String = "",
)

/** Mes Clips: the files and their total size. */
@Serializable
data class ClipsInfo(val clips: List<LocalClip> = emptyList(), val totalSize: Long = 0)


/** "12,4 Go" */
fun formatBytes(b: Double): String = when {
    b >= 1e12 -> String.format(java.util.Locale.FRENCH, "%.1f To", b / 1e12)
    b >= 1e9 -> String.format(java.util.Locale.FRENCH, "%.1f Go", b / 1e9)
    b >= 1e6 -> String.format(java.util.Locale.FRENCH, "%.0f Mo", b / 1e6)
    else -> String.format(java.util.Locale.FRENCH, "%.0f ko", b / 1e3)
}

