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
 * transition that brings it in, then the song up to where the next transition starts. The player only goes from
 * one file to the next, so there is nothing to cut or to hurry when the music changes.
 *
 * A song of the queue is replaced by such a file only once the server has it ready, and never while it plays,
 * except at a moment when the sound is interrupted anyway (paused, or moved by the person).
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

    /** The songs of an album played in its order are never mixed: it is made to be heard as it is. */
    private fun canMix(a: MediaItem, b: MediaItem): Boolean {
        if (a.mediaId == b.mediaId || listOf(a, b).any { it.mediaId.startsWith(CATALOG_PREFIX) || it.isTransition }) return false
        val sameAlbum = album(a).isNotEmpty() && album(a) == album(b)
        return !sameAlbum || player.shuffleModeEnabled || (mixable(a) && mixable(b))
    }

    private fun album(i: MediaItem) = i.mediaMetadata.extras?.getString(Extras.ALBUM_ID).orEmpty()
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
            !canMix(a, b) -> say("Pas de mix : album dans l'ordre")
            failed(k) || failed("${a.djPrev}/${a.mediaId}/${b.mediaId}") || failed("${a.mediaId}/${b.mediaId}/") -> say("Pas de mix pour ces deux titres")
            // The song playing keeps its file until the sound stops for an instant
            k in ways && first && !beforeEnd(a, b.mediaId, player.currentPosition) -> say("Trop tard pour ce titre, il finira normalement")
            k in ways && first && "${a.djPrev}/${a.mediaId}/${b.mediaId}" in ready && "${a.mediaId}/${b.mediaId}/" in ready ->
                say("Prêt : mets pause puis lecture pour l'avoir sur ce titre", 100)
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

        // The song playing: it may end into a song that is no longer the next one (queue changed, mix turned off)
        val playing = player.getMediaItemAt(cur)
        val n = after(cur)
        val nextId = if (n == C.INDEX_UNSET) "" else player.getMediaItemAt(n).mediaId
        if (playing.djNext.isNotEmpty() && (playing.djNext != nextId || !on)) {
            val b = if (n == C.INDEX_UNSET) null else player.getMediaItemAt(n)
            val left = player.duration.takeIf { it > 0 }?.minus(player.currentPosition) ?: 0L
            if (on && b != null && canMix(playing, b)) {
                // Changed once only: when the way to the new next song is ready, or at the last moment without it
                askWay(playing.mediaId, b.mediaId)
                if (ends(playing, playing.djPrev, b) && beforeEnd(playing, b.mediaId, player.currentPosition)) {
                    replacePlaying(playing.djPrev, b.mediaId)
                    return
                }
                if (left > 8_000 && !failed(key(playing.mediaId, b.mediaId))) return
            }
            replacePlaying(playing.djPrev, "")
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

        // The song playing, ready to end into the next one, taken in when the sound is stopped or has only just started
        if (n != C.INDEX_UNSET && playing.djNext.isEmpty()) {
            val b = player.getMediaItemAt(n)
            if (canMix(playing, b) && ends(playing, playing.djPrev, b) &&
                (!player.isPlaying || playing.djPrev.isEmpty() && player.currentPosition < 1200) && beforeEnd(playing, b.mediaId, player.currentPosition)) {
                replacePlaying(playing.djPrev, b.mediaId)
                return
            }
        }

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
            if (follow != null && canMix(item, follow) && ways.containsKey(key(item.mediaId, follow.mediaId)) &&
                ends(item, prev, follow)) next = follow.mediaId
            // The song before already ends into this one: it must open with the transition (made at the same time)
            if (prev != item.djPrev || next != item.djNext) {
                if (prev.isNotEmpty() && next.isEmpty() && !prepared(item.mediaId, prev, "") && item.djPrev.isEmpty()) continue
                put(chain[k], build(item, prev, next))
                return // one change at a time: the queue is read again at the next tick
            }
        }
    }

    /** The person moved in the song, or to another one: the sound stops for an instant, the right moment to change its file. */
    fun moved() {
        val item = player.currentMediaItem ?: return
        val pos = player.currentPosition
        // Going to a song, or back to its start: the song itself is wanted, not the transition from the one before
        if (item.djPrev.isNotEmpty() && pos < item.djLead) {
            val next = item.djNext.takeIf { it.isNotEmpty() && prepared(item.mediaId, "", it) }.orEmpty()
            replacePlaying("", next)
            return
        }
        if (!wanted() || item.djNext.isNotEmpty()) return
        val n = after(player.currentMediaItemIndex)
        if (n == C.INDEX_UNSET) return
        val b = player.getMediaItemAt(n)
        if (canMix(item, b) && ends(item, item.djPrev, b) && beforeEnd(item, b.mediaId, pos)) replacePlaying(item.djPrev, b.mediaId)
    }

    /** The file of a mix cannot be played: the plain song at the same moment, at once. True when that was it. */
    fun recover(): Boolean {
        val item = player.currentMediaItem ?: return false
        if (item.djPrev.isEmpty() && item.djNext.isEmpty()) return false
        val now = System.currentTimeMillis()
        if (item.djNext.isNotEmpty()) none[key(item.mediaId, item.djNext)] = now
        ready.clear()
        replacePlaying("", "")
        player.prepare()
        player.play()
        return true
    }

    /** Is the moment [pos] of the file playing still before the point where the song leaves for [next]? */
    private fun beforeEnd(item: MediaItem, next: String, pos: Long): Boolean {
        val way = ways[key(item.mediaId, next)] ?: return false
        return pos + item.djShift < way.aOut * 1000 - 1500
    }

    private fun askWay(a: String, b: String) {
        val k = key(a, b)
        if (k in ways || failed(k)) return
        ask(k) {
            val t = api.mixTransition(a, b)
            withContext(Dispatchers.Main) { making[k] = t; if (t.status == "done") ways[k] = t else if (t.status != "preparing") none[k] = System.currentTimeMillis() }
        }
    }

    /** Is this file ready on the server? Asks for it when it is not. */
    private fun prepared(id: String, prev: String, next: String): Boolean {
        if (prev.isNotEmpty() && key(prev, id) !in ways || next.isNotEmpty() && key(id, next) !in ways) return false
        if (prev.isEmpty() && next.isEmpty()) return true
        val k = "$prev/$id/$next"
        if (k in ready) return true
        if (failed(k)) return false
        ask(k) {
            val s = api.mixPrepare(id, prev, next)
            withContext(Dispatchers.Main) { if (s == "done") ready += k else if (s != "preparing") none[k] = System.currentTimeMillis() }
        }
        return false
    }

    /** Can [a] end into [b]? Its own file and an opening for [b] must both be there: one without the other would be a jump. */
    private fun ends(a: MediaItem, prev: String, b: MediaItem): Boolean {
        val own = prepared(a.mediaId, prev, b.mediaId)
        return prepared(b.mediaId, a.mediaId, "") && own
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

    private fun build(item: MediaItem, prev: String, next: String): MediaItem {
        val plain = item.toQueueTrack().toMediaItem(api)
        if (prev.isEmpty() && next.isEmpty()) return plain
        val lead = ways[key(prev, item.mediaId)]
        val out = ways[key(item.mediaId, next)]
        val extras = Bundle(plain.mediaMetadata.extras ?: Bundle.EMPTY).apply {
            putString(Extras.DJ_PREV, prev)
            putString(Extras.DJ_NEXT, next)
            putLong(Extras.DJ_LEAD, ((lead?.length ?: 0.0) * 1000).toLong())
            putLong(Extras.DJ_SHIFT, lead?.let { ((it.bIn - it.length) * 1000).toLong() } ?: 0L)
        }
        val stamp = listOf(lead?.bIn, lead?.length, out?.aOut).joinToString("_")
        return plain.buildUpon().setUri(api.mixSegmentUrl(item.mediaId, prev, next, stamp))
            .setMediaMetadata(plain.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    /** The song playing, from another file, at the same moment of the song. */
    private fun replacePlaying(prev: String, next: String) {
        val i = player.currentMediaItemIndex
        val item = player.getMediaItemAt(i)
        val fresh = build(item, prev, next)
        val at = when {
            fresh.djPrev == item.djPrev -> player.currentPosition
            else -> (player.currentPosition + item.djShift - fresh.djShift).coerceAtLeast(0)
        }
        if (item.djPrev.isNotEmpty() && prev.isEmpty() && player.currentPosition < item.djLead) put(i, fresh, 0) else put(i, fresh, at)
    }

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
}

val MediaItem.djPrev: String get() = mediaMetadata.extras?.getString(Extras.DJ_PREV).orEmpty()
val MediaItem.djNext: String get() = mediaMetadata.extras?.getString(Extras.DJ_NEXT).orEmpty()

/** How long the transition at the start of the file lasts (ms). */
val MediaItem.djLead: Long get() = mediaMetadata.extras?.getLong(Extras.DJ_LEAD) ?: 0L

/** Added to the player's position, gives the moment of the song itself (ms). */
val MediaItem.djShift: Long get() = mediaMetadata.extras?.getLong(Extras.DJ_SHIFT) ?: 0L
