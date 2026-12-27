package app.sillon.player

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.sillon.data.CatalogSong
import app.sillon.data.SillonApi
import app.sillon.data.Song
import app.sillon.data.appleArtwork
import kotlinx.serialization.Serializable

const val CATALOG_PREFIX = "apple:"

/** What the player needs to know about a track, also what is saved to restore the queue instantly. */
@Serializable
data class QueueTrack(
    val id: String, // Sillon track id, or "apple:<id>" for a catalog song
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String = "", // Sillon album id, or Apple album id for a catalog song
    val artwork: String? = null, // catalog songs: Apple artwork URL
    val duration: Int = 0,
    val quality: String = "",
    val animatedCover: Boolean = false,
    val mixable: Boolean = false, // played from a playlist: the DJ mix may join it to the next
    val artistId: String = "",
    val spec: String = "", // "FLAC · 24 BIT · 96 KHZ": shown by the retro players
    val size: Long = 0, // bytes of the file on the server
) {
    val isCatalog: Boolean get() = id.startsWith(CATALOG_PREFIX)
    val appleId: String get() = id.removePrefix(CATALOG_PREFIX)
}

fun Song.toQueueTrack(mixable: Boolean = false): QueueTrack {
    val spec = techSpec(quality, suffix, bitDepth, samplingRate, bitRate)
    return QueueTrack(id, title, artist, album, albumId, null, duration, qualityOf(quality, spec), animatedCover, mixable, artistId, spec, size)
}

/**
 * The quality ("hires", "cd", "lossy", "atmos"), or, when it got lost on the way (a list that does not carry it,
 * an old saved queue), worked out from the technical line: more than 16 bit or 48 kHz is Hi-Res.
 */
fun qualityOf(quality: String, spec: String): String {
    if (quality.isNotEmpty()) return quality
    val s = spec.uppercase()
    val bits = Regex("(\\d+) BIT").find(s)?.groupValues?.get(1)?.toIntOrNull()
    val khz = Regex("([\\d.]+) KHZ").find(s)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
    return when {
        s.contains("ATMOS") -> "atmos"
        bits != null && (bits > 16 || khz > 48.0) -> "hires"
        bits != null -> "cd"
        s.contains("KBPS") -> "lossy"
        else -> ""
    }
}

/** The technical line of a song: format, bits and kHz (lossless) or kbps (lossy); only what is known. */
fun techSpec(quality: String, suffix: String, bitDepth: Int, samplingRate: Int, bitRate: Int): String {
    val fmt = when {
        quality == "atmos" -> "DOLBY ATMOS"
        suffix.equals("m4a", true) || suffix.equals("alac", true) -> if (bitDepth > 0) "ALAC" else "AAC"
        else -> suffix.uppercase()
    }
    val khz = if (samplingRate > 0) (samplingRate / 1000.0).let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.1f".format(java.util.Locale.US, it) } + " KHZ" else null
    val parts = if (bitDepth > 0) listOf(fmt, "$bitDepth BIT", khz) else listOf(fmt, bitRate.takeIf { it > 0 }?.let { "$it KBPS" }, khz)
    return parts.filterNotNull().filter { it.isNotEmpty() }.joinToString(" · ")
}

fun CatalogSong.toQueueTrack() = QueueTrack(
    CATALOG_PREFIX + id, name, artistName, albumName, albumId ?: "", appleArtwork(artworkTemplate),
    ((durationMs ?: 0) / 1000).toInt(), "", artistId = artistId.orEmpty(),
)

object Extras {
    const val QUALITY = "sillon.quality"
    const val ANIMATED = "sillon.animated"
    const val ALBUM_ID = "sillon.albumId"
    const val CATALOG = "sillon.catalog"
    const val MIXABLE = "sillon.mixable"
    const val TRANSITION = "sillon.transition"
    const val ARTIST_ID = "sillon.artistId"
    const val SPEC = "sillon.spec"
    const val SIZE = "sillon.size"
    const val DJ_PREV = "sillon.djPrev" // DJ mix: the song whose transition opens this file
    const val DJ_NEXT = "sillon.djNext" // DJ mix: the song this file ends into
    const val DJ_CUT = "sillon.djCut" // DJ mix: where the song is left (µs in the file)
    const val DJ_RATE = "sillon.djRate" // DJ mix: samples per second of this file
    const val DJ_LEAD = "sillon.djLead"
    const val DJ_SHIFT = "sillon.djShift"
}

fun QueueTrack.toMediaItem(api: SillonApi): MediaItem {
    val extras = Bundle().apply {
        putString(Extras.QUALITY, quality)
        putBoolean(Extras.ANIMATED, animatedCover)
        putString(Extras.ALBUM_ID, albumId)
        putBoolean(Extras.CATALOG, isCatalog)
        putBoolean(Extras.MIXABLE, mixable)
        putLong(Extras.SIZE, size)
        putString(Extras.ARTIST_ID, artistId)
        putString(Extras.SPEC, spec)
    }
    // A library song's cover by its album, or by itself when the album id is not the server's (e.g. Apple's)
    val art = artwork ?: api.coverUrl(if (isCatalog || albumId.startsWith("al-")) albumId.ifEmpty { id } else id, 600)
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setArtworkUri(art?.let { Uri.parse(it) })
        .setDurationMs(if (duration > 0) duration * 1000L else null)
        // Android Auto shows the subtitle: "Artist · Hi-Res"
        .setSubtitle(listOfNotNull(artist, qualityLabel(quality)).joinToString(" · "))
        .setIsPlayable(true)
        .setIsBrowsable(false)
        .setExtras(extras)
        .build()
    // A song kept on the phone plays from the phone, with or without network
    val uri = if (isCatalog) api.catalogStreamUrl(appleId, albumId) else app.sillon.data.Offline.uri(id) ?: api.streamUrl(id, size)
    return MediaItem.Builder().setMediaId(id).setUri(uri).setMediaMetadata(meta).build()
}

fun MediaItem.toQueueTrack(): QueueTrack {
    val m = mediaMetadata
    val e = m.extras
    return QueueTrack(
        id = mediaId,
        title = m.title?.toString() ?: "",
        artist = m.artist?.toString() ?: "",
        album = m.albumTitle?.toString() ?: "",
        albumId = e?.getString(Extras.ALBUM_ID) ?: "",
        artwork = if (mediaId.startsWith(CATALOG_PREFIX)) m.artworkUri?.toString() else null,
        duration = ((m.durationMs ?: 0L) / 1000).toInt(),
        quality = qualityOf(e?.getString(Extras.QUALITY).orEmpty(), e?.getString(Extras.SPEC).orEmpty()),
        animatedCover = e?.getBoolean(Extras.ANIMATED) ?: false,
        mixable = e?.getBoolean(Extras.MIXABLE) ?: false,
        artistId = e?.getString(Extras.ARTIST_ID) ?: "",
        spec = e?.getString(Extras.SPEC) ?: "",
        size = e?.getLong(Extras.SIZE) ?: 0L,
    )
}

const val MIX_PREFIX = "mix:"

val MediaItem.isTransition: Boolean get() = mediaId.startsWith(MIX_PREFIX)

fun qualityLabel(q: String?): String? = when (q) {
    "hires" -> "Hi-Res"
    "cd" -> "CD"
    "atmos" -> "Dolby Atmos"
    "lossy" -> "MP3"
    else -> null
}
