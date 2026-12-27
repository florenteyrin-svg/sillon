package app.sillon.player

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import app.sillon.data.MixTransition
import app.sillon.data.SillonApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A change of song to come, as shown in the settings. [percent]: null when there is nothing to measure. */
data class MixStep(val from: String, val to: String, val label: String, val percent: Int? = null, val ready: Boolean = false)

/** How far the next mixes are; empty when nothing plays. */
object MixProgress {
    val steps = MutableStateFlow<List<MixStep>>(emptyList())
}

/**
 * The DJ mix on the phone. The server makes each transition, then gives every song of the mix as ONE file: the
 * transition that brings it in, then the song. Where the next transition starts, the song playing is left (see
 * Cut.kt): this can be decided, changed or taken back while it plays, and nothing is heard of it.
 *
 * A song of the queue is replaced by such a file only once the server has it ready, and never while it plays.
 * Only songs played from a playlist are mixed.
 * Whatever goes wrong, the plain song is what plays.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DjMixer(
    private val player: ExoPlayer,
    private val api: SillonApi,
    private val scope: CoroutineScope,
    private val wanted: () -> Boolean,
) {
    private val ways = HashMap<String, MixTransition>() // "a>b": ready
    private val none = HashMap<String, Long>() // "a>b" or segment: could not be made, at
    private val making = HashMap<String, MixTransition>() // "a>b": how far the server is
    private val ready = HashSet<String>() // files ready on the server
    private val asking = HashSet<String>()
    private val asked = HashMap<String, Long>()

    /** A file is being changed by the mix itself: not a move of the person. */
    var changing = false
        private set

    private fun key(a: String, b: String) = "$a>$b"

    /** Only from a playlist: albums, artists, searches and songs added to the queue from elsewhere are heard as they are. */
    private fun canMix(a: MediaItem, b: MediaItem): Boolean =
        a.mediaId != b.mediaId && listOf(a, b).none { it.mediaId.startsWith(CATALOG_PREFIX) || it.isTransition } && mixable(a) && mixable(b)

    private fun mixable(i: MediaItem) = i.mediaMetadata.extras?.getBoolean(Extras.MIXABLE) == true

    private fun after(i: Int): Int = player.currentTimeline.getNextWindowIndex(i, player.repeatMode.takeIf { it != Player.REPEAT_MODE_ONE } ?: Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)

    /** Called twice a second by the playback service. */
    fun tick() {
        try { follow() } finally { MixProgress.steps.value = steps() }
    }

    /** The next three changes of song, and how far their mixes are. */
    private fun steps(): List<MixStep> {
        if (player.mediaItemCount == 0 || player.currentTimeline.isEmpty || !wanted() || player.repeatMode == Player.REPEAT_MODE_ONE) return emptyList()
        val out = ArrayList<MixStep>()
        var i = player.currentMediaItemIndex
        val seen = hashSetOf(i)
        while (out.size < 3) {
            val k = after(i)
            if (k == C.INDEX_UNSET || !seen.add(k)) break
            out += step(player.getMediaItemAt(i), player.getMediaItemAt(k), out.isEmpty())
            i = k
        }
        return out
    }

    private fun step(a: MediaItem, b: MediaItem, first: Boolean): MixStep {
        val k = key(a.mediaId, b.mediaId)
        val at = making[k]
        fun say(label: String, percent: Int? = null, ready: Boolean = false) =
            MixStep(a.mediaMetadata.title?.toString().orEmpty(), b.mediaMetadata.title?.toString().orEmpty(), label, percent, ready)
        return when {
            a.djNext == b.mediaId -> say("Prêt", 100, true)
            listOf(a, b).any { it.mediaId.startsWith(CATALOG_PREFIX) } -> say("Pas de mix : titre pas téléchargé")
            !canMix(a, b) -> say("Pas de mix : pas lancé depuis une playlist")
            failed(k) || failed("${a.mediaId}/${b.mediaId}") -> say("Pas de mix pour ces deux titres")
            k in ways && first && !inTime(a, b.mediaId) -> say("Trop tard pour ce titre, il finira normalement")
            k in ways -> say("Presque prêt", 99)
            at?.stage == "work" -> say("${at.progress} %", at.progress)
            at?.stage == "model" -> say("Le serveur récupère de quoi séparer les voix")
            at?.stage == "queue" -> say("En attente", 0)
            else -> say("En préparation")
        }
    }

    private fun follow() {
        if (player.mediaItemCount == 0 || player.currentTimeline.isEmpty) return
        val cur = player.currentMediaItemIndex
        val on = wanted() && player.repeatMode != Player.REPEAT_MODE_ONE

        // The song playing: it may be left for a song that is no longer the next one (queue changed, mix turned off)
        val playing = player.getMediaItemAt(cur)
        val n = after(cur)
        val b = if (n == C.INDEX_UNSET) null else player.getMediaItemAt(n)
        if (playing.djNext.isNotEmpty() && (playing.djNext != b?.mediaId || !on || !canMix(playing, b))) {
            leave(cur, playing, null)
            return
        }
        if (!on) { undo(cur); return }

        // The next three changes of song
        val chain = ArrayList<Int>().apply { add(cur) }
        while (chain.size < 5) { val k = after(chain.last()); if (k == C.INDEX_UNSET || k in chain) break; chain += k }
        for (k in 0 until minOf(3, chain.size - 1)) {
            val a = player.getMediaItemAt(chain[k])
            val b = player.getMediaItemAt(chain[k + 1])
            if (canMix(a, b)) askWay(a.mediaId, b.mediaId)
        }

        // The song playing: left for the next one as soon as the way there is ready, while it plays
        if (b != null && playing.djNext.isEmpty() && canMix(playing, b) && prepared(b.mediaId, playing) && inTime(playing, b.mediaId))
            leave(cur, playing, b.mediaId)

        // The songs to come
        val left = player.duration.takeIf { it > 0 }?.minus(player.currentPosition) ?: Long.MAX_VALUE
        for (k in 1 until minOf(4, chain.size)) {
            val item = player.getMediaItemAt(chain[k])
            if (item.mediaId.startsWith(CATALOG_PREFIX)) continue
            val before = player.getMediaItemAt(chain[k - 1])
            val prev = if (before.djNext == item.mediaId) before.mediaId else ""
            // In the last seconds the player already has the start of the next song in hand: left as it is when it is the right one
            if (k == 1 && player.isPlaying && left < 5_000 && prev == item.djPrev) continue
            val follow = chain.getOrNull(k + 1)?.let { player.getMediaItemAt(it) }
            var next = ""
            if (follow != null && canMix(item, follow) && prepared(follow.mediaId, item)) next = follow.mediaId
            val other = prev.isNotEmpty() && item.djRate != rateOf(before) && prepared(item.mediaId, before)
            if (prev != item.djPrev || other) put(chain[k], build(item, prev, next, rateOf(before)))
            else if (next != item.djNext) leave(chain[k], item, next.ifEmpty { null })
        }
    }

    /** The person moved in the song, or to another one. */
    fun moved() {
        val item = player.currentMediaItem ?: return
        // Going to a song, or back to its start: the song itself is wanted, not the transition from the one before
        if (item.djPrev.isNotEmpty() && player.currentPosition < item.djLead) {
            val next = item.djNext
            put(player.currentMediaItemIndex, build(item, "", next), 0)
        }
    }

    /** A song is left for [next], or goes on to its own end (null). Playing or not, its sound is not touched. */
    private fun leave(i: Int, item: MediaItem, next: String?) {
        val playing = i == player.currentMediaItemIndex
        val late = playing && item.djCut > 0 && player.currentPosition > item.djCut / 1000 - LATE
        val extras = Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY)
        end(extras, item.mediaId, item.djPrev, next.orEmpty())
        val fresh = item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
        changing = true
        try {
            player.replaceMediaItem(i, fresh)
            // Its last second is already on its way to the loudspeaker: taken again from here
            if (late) player.seekTo(player.currentPosition)
        } finally { changing = false }
    }

    private fun end(extras: Bundle, id: String, prev: String, next: String) {
        extras.putString(Extras.DJ_NEXT, next)
        extras.putLong(Extras.DJ_CUT, if (next.isEmpty()) 0L else cutOf(id, prev, next))
    }

    /** Where the file of a song is left for [next], in µs of this file; 0 when it is not known. */
    private fun cutOf(id: String, prev: String, next: String): Long {
        val out = ways[key(id, next)] ?: return 0L
        return Math.round((out.aOut - (ways[key(prev, id)]?.shift ?: 0.0)) * 1e6)
    }

    /** The file of a mix cannot be played: the plain song at the same moment, at once. True when that was it. */
    fun recover(): Boolean {
        val item = player.currentMediaItem ?: return false
        if (item.djPrev.isEmpty() && item.djNext.isEmpty()) return false
        val now = System.currentTimeMillis()
        if (item.djNext.isNotEmpty()) none[key(item.mediaId, item.djNext)] = now
        ready.clear()
        put(player.currentMediaItemIndex, build(item, "", ""), (player.currentPosition + item.djShift).coerceAtLeast(0))
        player.prepare()
        player.play()
        return true
    }

    /** Can the song playing still be left for [next]? The last seconds before the place are already on their way out. */
    private fun inTime(item: MediaItem, next: String): Boolean {
        val cut = cutOf(item.mediaId, item.djPrev, next)
        return cut > 0 && player.currentPosition < cut / 1000 - LATE
    }

    private fun askWay(a: String, b: String) {
        val k = key(a, b)
        if (k in ways || failed(k)) return
        ask(k) {
            val t = api.mixTransition(a, b)
            withContext(Dispatchers.Main) { making[k] = t; if (t.status == "done") ways[k] = t else if (t.status != "preparing") none[k] = System.currentTimeMillis() }
        }
    }

    /** Is the file of a song that opens with the transition from [before] ready on the server? Asks for it when it is not. */
    private fun prepared(id: String, before: MediaItem): Boolean {
        val prev = before.mediaId
        if (key(prev, id) !in ways) return false
        if (failed("$prev/$id")) return false
        val rate = rateOf(before)
        val k = "$prev/$id/$rate"
        if (k in ready) return true
        ask(k) {
            val s = api.mixPrepare(id, prev, rate)
            withContext(Dispatchers.Main) { if (s == "done") ready += k else if (s != "preparing") none["$prev/$id"] = System.currentTimeMillis() }
        }
        return false
    }

    /** Samples per second of the file of a song: the next one has as many, or the sound would stop for a tenth of a second between them. */
    private fun rateOf(item: MediaItem): Int {
        if (item.djPrev.isNotEmpty()) return item.djRate
        val told = Regex("([\\d.]+) KHZ").find(item.mediaMetadata.extras?.getString(Extras.SPEC).orEmpty())?.groupValues?.get(1)?.toDoubleOrNull()?.let { Math.round(it * 1000).toInt() }
        val heard = if (told == null && item === player.currentMediaItem) player.audioFormat?.sampleRate else null
        return (told ?: heard).takeIf { it in RATES } ?: 44100
    }

    private fun failed(k: String) = System.currentTimeMillis() - (none[k] ?: 0) < 10 * 60_000

    private fun ask(k: String, call: suspend () -> Unit) {
        val now = System.currentTimeMillis()
        if (k in asking || now - (asked[k] ?: 0) < 2000) return
        asking += k
        asked[k] = now
        scope.launch {
            // No answer (network): asked again a little later, nothing is lost
            runCatching { withContext(Dispatchers.IO) { call() } }.onFailure { asked[k] = System.currentTimeMillis() + 8000 }
            asking -= k
        }
    }

    private fun build(item: MediaItem, prev: String, next: String, rate: Int = 44100): MediaItem {
        val plain = item.toQueueTrack().toMediaItem(api)
        if (prev.isEmpty() && next.isEmpty()) return plain
        val lead = ways[key(prev, item.mediaId)]
        val extras = Bundle(plain.mediaMetadata.extras ?: Bundle.EMPTY).apply {
            putString(Extras.DJ_PREV, prev)
            putInt(Extras.DJ_RATE, rate)
            putLong(Extras.DJ_LEAD, ((lead?.length ?: 0.0) * 1000).toLong())
            putLong(Extras.DJ_SHIFT, ((lead?.shift ?: 0.0) * 1000).toLong())
        }
        end(extras, item.mediaId, prev, next)
        val b = plain.buildUpon().setMediaMetadata(plain.mediaMetadata.buildUpon().setExtras(extras).build())
        if (prev.isNotEmpty()) b.setUri(api.mixSegmentUrl(item.mediaId, prev, rate, "${lead?.bIn}_${lead?.length}"))
        return b.build()
    }

    /** Added to a moment of the file that opens with this transition, gives the moment of the song (s). Its length in whole
     *  samples: the server adds a few millionths to tell a mix made again from the one before. */
    private val MixTransition.shift: Double get() = bIn - Math.floor(length * 44100) / 44100

    /** Changes the file of a song, keeping the playing order (the player alone would shuffle it again). */
    private fun put(i: Int, item: MediaItem, position: Long? = null) {
        changing = true
        try {
            val order = order()
            if (position != null) {
                // The new one beside the old one, played from there, then the old one leaves
                player.addMediaItem(i + 1, item)
                player.seekTo(i + 1, position)
                player.removeMediaItem(i)
            } else {
                player.replaceMediaItem(i, item)
            }
            if (player.shuffleModeEnabled && order.size == player.mediaItemCount)
                player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
        } finally {
            changing = false
        }
    }

    private fun order(): IntArray {
        if (!player.shuffleModeEnabled) return IntArray(0)
        val t = player.currentTimeline
        val list = ArrayList<Int>()
        var i = t.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && list.size < t.windowCount) { list += i; i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        return list.toIntArray()
    }

    /** Mix off: the songs to come go back to their own files. */
    private fun undo(cur: Int) {
        for (k in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(k)
            if (k != cur && (item.djPrev.isNotEmpty() || item.djNext.isNotEmpty())) { put(k, item.toQueueTrack().toMediaItem(api)); return }
        }
    }

    private companion object {
        /** What the player has already taken to play (ms), with some room. */
        const val LATE = 3000L
        val RATES = setOf(44100, 48000, 88200, 96000, 176400, 192000)
    }
}

val MediaItem.djPrev: String get() = mediaMetadata.extras?.getString(Extras.DJ_PREV).orEmpty()
val MediaItem.djNext: String get() = mediaMetadata.extras?.getString(Extras.DJ_NEXT).orEmpty()

val MediaItem.djRate: Int get() = mediaMetadata.extras?.getInt(Extras.DJ_RATE) ?: 0

/** Where the song is left for the next one, in µs of the file; 0: at its own end. */
val MediaItem.djCut: Long get() = mediaMetadata.extras?.getLong(Extras.DJ_CUT) ?: 0L

/** How long the transition at the start of the file lasts (ms). */
val MediaItem.djLead: Long get() = mediaMetadata.extras?.getLong(Extras.DJ_LEAD) ?: 0L

/** Added to the player's position, gives the moment of the song itself (ms). */
val MediaItem.djShift: Long get() = mediaMetadata.extras?.getLong(Extras.DJ_SHIFT) ?: 0L
