package app.sillon.ui

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.sillon.data.SillonApi
import app.sillon.player.PlaybackService
import app.sillon.player.QueueTrack
import app.sillon.player.djCut
import app.sillon.player.djLead
import app.sillon.player.djShift
import app.sillon.player.toMediaItem
import app.sillon.player.isTransition
import app.sillon.player.toQueueTrack
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class PlayerState(
    val current: QueueTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val songShiftMs: Long = 0, // DJ mix: the file starts with a transition, the song itself is this far from positionMs
    val mixing: Float? = null, // the DJ mix from the song before is playing: how far it is, 0 to 1
    val queue: List<QueueTrack> = emptyList(),
    val index: Int = 0,
    val order: List<Int> = emptyList(), // the songs of [queue] in the order they play (another one with shuffle)
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val locked: Int = -1, // on a speaker: the songs up to this one can no longer be moved or taken out
    val remote: String? = null, // Music Assistant player the music was sent to
) {
    /** The moment of the song itself (lyrics, going on elsewhere). */
    val songMs: Long get() = (positionMs + songShiftMs).coerceAtLeast(0)
}

/** The app's link to the playback service: commands in, player state out. */
class PlayerConnection(context: Context, private val api: SillonApi, private val ma: app.sillon.data.MusicAssistant? = null) {
    private val prefs = context.getSharedPreferences("sillon", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null
    private var link: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state

    /** The screen is closed for good: the link to the player is given back (the music goes on). */
    fun close() {
        scope.cancel()
        controller = null
        link?.let { MediaController.releaseFuture(it) }
        link = null
    }

    init {
        // Tied to the app, not to the screen: a link left by a closed screen made the app crash when the service stopped
        val whole = context.applicationContext
        val token = SessionToken(whole, ComponentName(whole, PlaybackService::class.java))
        val future = MediaController.Builder(whole, token).buildAsync()
        link = future
        future.addListener({
            controller = runCatching { future.get() }.getOrNull()?.also { c ->
                c.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) = refresh()
                })
            }
            refresh()
        }, MoreExecutors.directExecutor())
        scope.launch {
            while (true) {
                delay(500)
                if (controller?.isPlaying == true) refresh()
            }
        }
        // Remote: while the music plays on Music Assistant, the app shows (and follows) what it plays
        scope.launch {
            while (true) {
                // Every 2 s, or right after a button (so the screen follows the speaker quickly)
                kotlinx.coroutines.withTimeoutOrNull(2000) { poke.receive() }
                val p = MaState.activePlayer ?: run { remoteNow = null; continue }
                val now = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ma?.nowPlaying(p.id) } }.getOrNull() ?: continue
                readRemoteQueue(p.id, now)
                remoteNow = now
                remoteAt = android.os.SystemClock.elapsedRealtime()
                val c = controller
                if (c != null) {
                    val idx = (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId in now.songIds }
                    if (idx != null && idx != c.currentMediaItemIndex) c.seekTo(idx, (now.positionSec * 1000).toLong())
                    if (c.isPlaying) c.pause()
                }
                refresh()
            }
        }
        // The speaker chosen before the app was closed: back on it if it still plays (or is paused), else
        // forgotten. Then every choice is kept, so closing the app never loses it.
        scope.launch {
            val savedId = prefs.getString("maPlayerId", null)
            if (savedId != null && MaState.activePlayer == null && ma != null) {
                val now = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ma.nowPlaying(savedId) } }.getOrNull()
                if (now != null && (now.state == "playing" || now.state == "paused") && now.title.isNotEmpty() && MaState.activePlayer == null) {
                    remoteNow = now
                    remoteAt = android.os.SystemClock.elapsedRealtime()
                    MaState.activePlayer = app.sillon.data.MaPlayer(savedId, prefs.getString("maPlayerName", null) ?: "Music Assistant", true)
                    controller?.let { if (it.isPlaying) it.pause() }
                    refresh()
                }
            }
            androidx.compose.runtime.snapshotFlow { MaState.activePlayer }.collect { p ->
                prefs.edit().apply {
                    if (p == null) { remove("maPlayerId"); remove("maPlayerName") } else { putString("maPlayerId", p.id); putString("maPlayerName", p.name) }
                }.apply()
            }
        }
        // Between two answers the remote time keeps running on screen, every half second
        scope.launch {
            while (true) {
                delay(500)
                if (MaState.activePlayer != null && remoteNow?.playing == true) refresh()
            }
        }
    }

    private var remoteNow: app.sillon.data.MaNowPlaying? = null

    // The speaker's own queue: read again when it has changed (it is long to send), not at every round
    private var remoteItems: List<app.sillon.data.MaQueueItem> = emptyList()
    private var remoteTracks: List<QueueTrack> = emptyList()
    private var remoteOrder: List<Int> = emptyList()
    private var remoteRead: Any? = null

    private suspend fun readRemoteQueue(playerId: String, now: app.sillon.data.MaNowPlaying) {
        val m = ma ?: return
        val mark = listOf(playerId, now.index, now.count, now.shuffle)
        if (mark == remoteRead) return
        val items = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { m.queue(playerId, (now.index - 20).coerceAtLeast(0), 320) } }.getOrNull() ?: return
        remoteRead = mark
        showRemote(items)
    }

    private fun showRemote(items: List<app.sillon.data.MaQueueItem>) {
        // What the phone knows of the songs (cover, quality) completes what the speaker says
        val known = queueTracks.associateBy { it.id }
        remoteItems = items
        remoteTracks = items.map { known[it.songId] ?: QueueTrack(it.songId, it.title, it.artist, it.album, duration = it.durationSec.toInt()) }
        remoteOrder = items.indices.toList()
    }

    /** A change in the speaker's queue: shown at once, asked for, then the queue is read again as it really is. */
    private fun changeRemote(items: List<app.sillon.data.MaQueueItem>, ask: suspend (app.sillon.data.MusicAssistant, String) -> Unit, done: () -> Unit) {
        val p = MaState.activePlayer ?: return
        val m = ma ?: return
        val first = remoteItems.firstOrNull()?.index ?: 0
        showRemote(items.mapIndexed { i, it -> it.copy(index = first + i) })
        refresh()
        scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ask(m, p.id) } }
                .onSuccess { done() }.onFailure { toast?.invoke("Music Assistant : ${it.message}") }
            remoteRead = null
            poke.trySend(Unit)
        }
    }

    /** The phone keeps the same queue, silent, to go on with it when the speaker is left. */
    private fun phoneIndex(song: QueueTrack): Int? {
        val c = controller ?: return null
        val all = (0 until c.mediaItemCount).filter { c.getMediaItemAt(it).mediaId == song.id && it != c.currentMediaItemIndex }
        return all.firstOrNull { it > c.currentMediaItemIndex } ?: all.firstOrNull()
    }
    private var remoteAt = 0L


    private val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun remote(block: suspend (app.sillon.data.MusicAssistant, String) -> Unit): Boolean {
        val p = MaState.activePlayer ?: return false
        val m = ma ?: return false
        scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block(m, p.id) } }
                .onFailure { toast?.invoke("Music Assistant : ${it.message}") }
            delay(300)
            poke.trySend(Unit) // what the speaker does now, without waiting for the next round
        }
        return true
    }

    // The queue as last read: read again only when it has changed, not at every tick of the clock
    private var queueOf: androidx.media3.common.Timeline? = null
    private var queueItems: List<MediaItem> = emptyList()
    private var queueTracks: List<QueueTrack> = emptyList()
    private var queueOrder: List<Int> = emptyList()
    private var orderShuffled = false

    /** The items' places in the order they play. */
    private fun playingOrder(c: Player): List<Int> {
        val n = c.mediaItemCount
        if (!c.shuffleModeEnabled) return (0 until n).toList()
        val t = c.currentTimeline
        val order = ArrayList<Int>(n)
        var i = t.getFirstWindowIndex(true)
        while (i != androidx.media3.common.C.INDEX_UNSET && order.size < n) { order += i; i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        return if (order.size == n) order else (0 until n).toList()
    }

    /** The place in the player of the [index]th song (DJ transitions are not songs). */
    private fun realIndex(c: Player, index: Int): Int? =
        (0 until c.mediaItemCount).filter { !c.getMediaItemAt(it).isTransition }.getOrNull(index)

    /** Moves a song of the queue to the place of another one; both are places in the playing order. */
    fun moveInQueue(from: Int, to: Int) {
        val c = controller ?: return
        if (MaState.activePlayer != null) {
            val item = remoteItems.getOrNull(from) ?: return
            val song = remoteTracks[from]
            changeRemote(remoteItems.toMutableList().apply { add(to, removeAt(from)) }, { m, id -> m.moveItem(id, item.itemId, to - from) }) {
                val a = phoneIndex(song)
                val follows = remoteTracks.getOrNull(to + 1)?.let { phoneIndex(it) }
                if (a != null) c.moveMediaItem(a, when { follows == null -> c.mediaItemCount - 1; follows > a -> follows - 1; else -> follows })
            }
            return
        }
        val order = playingOrder(c).filter { !c.getMediaItemAt(it).isTransition }
        val a = order.getOrNull(from) ?: return
        val b = order.getOrNull(to) ?: return
        if (a == b) return
        if (!c.shuffleModeEnabled) { c.moveMediaItem(a, b); return }
        val all = playingOrder(c).toMutableList()
        val at = all.indexOf(b)
        all.remove(a)
        all.add(at, a)
        c.sendCustomCommand(PlaybackService.CMD_ORDER, android.os.Bundle().apply { putIntArray("order", all.toIntArray()) })
    }

    /** Takes a song out of the queue ([index] in the queue, transitions not counted). */
    fun removeFromQueue(index: Int) {
        val c = controller ?: return
        if (MaState.activePlayer != null) {
            val item = remoteItems.getOrNull(index) ?: return
            val song = remoteTracks[index]
            changeRemote(remoteItems.filterIndexed { i, _ -> i != index }, { m, id -> m.deleteItem(id, item.itemId) }) { phoneIndex(song)?.let { c.removeMediaItem(it) } }
            return
        }
        realIndex(c, index)?.let { c.removeMediaItem(it) }
    }

    private fun refresh() {
        val c = controller ?: return
        val timeline = c.currentTimeline
        if (queueOf !== timeline || orderShuffled != c.shuffleModeEnabled) {
            queueOf = timeline
            orderShuffled = c.shuffleModeEnabled
            // DJ transitions are part of the player's queue but not shown as songs
            queueItems = (0 until c.mediaItemCount).map { c.getMediaItemAt(it) }
            val tracks = queueItems.filter { !it.isTransition }.map { it.toQueueTrack() }
            if (tracks != queueTracks) queueTracks = tracks // the same list stays the same object: nothing is drawn again
            val songs = HashMap<Int, Int>()
            queueItems.forEachIndexed { i, item -> if (!item.isTransition) songs[i] = songs.size }
            val order = playingOrder(c).mapNotNull { songs[it] }
            if (order != queueOrder) queueOrder = order
        }
        val queue = queueTracks
        val index = queueItems.take(c.currentMediaItemIndex.coerceAtLeast(0)).count { !it.isTransition }
        _state.value = PlayerState(
            current = c.currentMediaItem?.toQueueTrack(),
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition.coerceAtLeast(0),
            // Left before its end by the DJ mix: its own length is what is shown, it does not change when the mix gets ready
            durationMs = c.duration.takeIf { it > 0 && (c.currentMediaItem?.djCut ?: 0L) == 0L }
                ?: ((c.currentMediaItem?.mediaMetadata?.durationMs) ?: 0L).minus(c.currentMediaItem?.djShift ?: 0L).coerceAtLeast(0L),
            songShiftMs = c.currentMediaItem?.djShift ?: 0L,
            mixing = c.currentMediaItem?.djLead?.takeIf { it > 0 && c.currentPosition < it }?.let { (c.currentPosition.toFloat() / it).coerceIn(0f, 1f) },
            queue = queue,
            index = index,
            order = queueOrder,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
        ).let { st ->
            val p = MaState.activePlayer
            val now = remoteNow
            val shownQueue = p != null && now != null && remoteItems.isNotEmpty() && (remoteRead as? List<*>)?.firstOrNull().let { it == null || it == p.id }
            if (p == null) st
            else if (now == null) st.copy(remote = p.name, isPlaying = false, isBuffering = false)
            else {
                val elapsed = if (now.playing) android.os.SystemClock.elapsedRealtime() - remoteAt else 0L
                val durMs = (now.durationSec * 1000).toLong()
                val posMs = ((now.positionSec * 1000).toLong() + elapsed).let { if (durMs > 0) it.coerceAtMost(durMs) else it }
                // The song on the speaker, even when it is not in the phone's queue
                val inQueue = st.current?.id?.let { it in now.songIds } == true
                val shown = if (inQueue || now.title.isEmpty()) st.current else app.sillon.player.QueueTrack(
                    now.songId ?: "", now.title, now.artist, now.album, "", null, (durMs / 1000).toInt(),
                    st.queue.firstOrNull { it.id == now.songId }?.quality ?: "")
                (if (!shownQueue) st.copy(locked = Int.MAX_VALUE) else { // its queue is not known yet: nothing to change
                    val first = remoteItems.first().index
                    st.copy(queue = remoteTracks, order = remoteOrder, index = now.index - first, locked = now.locked - first)
                }).copy(remote = p.name, current = shown, isPlaying = now.playing, isBuffering = false, positionMs = posMs, songShiftMs = 0, mixing = null,
                    durationMs = if (durMs > 0) durMs else st.durationMs,
                    // Shuffle and repeat are the speaker's
                    shuffle = now.shuffle,
                    repeatMode = when (now.repeat) { "one" -> Player.REPEAT_MODE_ONE; "all" -> Player.REPEAT_MODE_ALL; else -> Player.REPEAT_MODE_OFF })
            }
        }
    }

    /** Messages for the person (shown by the app). */
    var toast: ((String) -> Unit)? = null

    fun play(tracks: List<QueueTrack>, start: Int = 0, shuffle: Boolean = false) {
        val c = controller ?: return
        // Music Assistant chosen: the songs go to the speaker (the phone keeps the same queue, silent, to follow it)
        val p = MaState.activePlayer
        val m = ma
        if (p != null && m != null) {
            val from = start.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
            val ordered = if (shuffle) tracks.shuffled() else tracks.drop(from)
            val ids = ordered.filter { !it.isCatalog }.map { it.id }
            if (ids.isEmpty()) {
                toast?.invoke("Les titres Apple Music en écoute ne peuvent pas aller sur ${p.name} : télécharge-les d'abord")
                return
            }
            c.shuffleModeEnabled = false
            c.setMediaItems(ordered.map<QueueTrack, MediaItem> { it.toMediaItem(api) }, 0, 0)
            c.prepare()
            remoteNow = null
            scope.launch {
                runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { m.play(p.id, ids, 0) } }
                    .onFailure { toast?.invoke("Music Assistant : ${it.message}") }
            }
            toast?.invoke("Lecture sur ${p.name}")
            refresh()
            return
        }
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(tracks.map<QueueTrack, MediaItem> { it.toMediaItem(api) }, start.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)), 0)
        c.prepare()
        c.play()
    }

    /** Puts a queue in place at a moment without playing it (taken over from another device). False until connected. */
    fun load(tracks: List<QueueTrack>, start: Int, positionMs: Long): Boolean {
        val c = controller ?: return false
        if (tracks.isEmpty()) return true
        val idx = start.coerceIn(0, tracks.size - 1)
        c.setMediaItems(tracks.map<QueueTrack, MediaItem> { it.toMediaItem(api) }, idx, positionMs)
        c.prepare()
        pendingStart = if (positionMs > 0) idx to positionMs else null
        return true
    }

    /** Where a resumed song must start: checked once it plays (a stream may ignore it and start from 0). */
    private var pendingStart: Pair<Int, Long>? = null

    private fun checkStart() {
        val (idx, pos) = pendingStart ?: return
        pendingStart = null
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            val c = controller ?: return@postDelayed
            if (c.currentMediaItemIndex == idx && c.currentPosition < pos - 2000) c.seekTo(idx, pos)
        }, 800)
    }

    /** Puts a song right after the one playing ([next]), or at the end of the queue. */
    fun enqueue(track: QueueTrack, next: Boolean) {
        val c = controller ?: return
        val done = if (next) "« ${track.title} » passera juste après" else "« ${track.title} » ajouté à la fin de la file d'attente"
        val send = {
            val args = android.os.Bundle().apply {
                putString("track", kotlinx.serialization.json.Json.encodeToString(QueueTrack.serializer(), track)); putBoolean("next", next)
            }
            val f = c.sendCustomCommand(PlaybackService.CMD_QUEUE, args)
            f.addListener({
                val ok = runCatching { f.get().resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                toast?.invoke(if (ok) done else "« ${track.title} » n'a pas pu être ajouté")
            }, MoreExecutors.directExecutor())
        }
        val p = MaState.activePlayer
        val m = ma
        if (p == null || m == null) { send(); return }
        // The music is on a speaker: its queue first, the phone's own follows it
        if (track.isCatalog) {
            toast?.invoke("Les titres Apple Music en écoute ne peuvent pas aller sur ${p.name} : télécharge-les d'abord")
            return
        }
        scope.launch {
            // The phone's queue can be empty while the speaker plays (started elsewhere): only the speaker's tells
            val empty = c.mediaItemCount == 0
            if (empty && runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { m.nowPlaying(p.id)?.count } }
                    .getOrElse { toast?.invoke("Music Assistant : ${it.message}"); return@launch } ?: 0 == 0) { play(listOf(track)); return@launch }
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { m.enqueue(p.id, track.id, next) } }
                .onSuccess { if (empty) toast?.invoke(done) else send(); remoteRead = null; poke.trySend(Unit) }.onFailure { toast?.invoke("Music Assistant : ${it.message}") }
        }
    }

    fun toggle() {
        if (remote { m, id -> m.command(id, "play_pause") }) {
            // Shown at once, before Music Assistant's next answer
            remoteNow?.let { n -> remoteNow = n.copy(playing = !n.playing, positionSec = _state.value.positionMs / 1000.0); remoteAt = android.os.SystemClock.elapsedRealtime() }
            refresh()
            return
        }
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
            checkStart()
        }
    }

    /** "album" or "artist": queued right after the playing song (handled by the playback service). */
    fun queueAfter(kind: String, onDone: (Boolean) -> Unit) {
        val c = controller ?: return
        val cmd = if (kind == "album") PlaybackService.CMD_ALBUM else PlaybackService.CMD_ARTIST
        val f = c.sendCustomCommand(cmd, android.os.Bundle.EMPTY)
        f.addListener({ onDone(runCatching { f.get().resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS }.getOrDefault(false)) },
            MoreExecutors.directExecutor())
    }

    fun pause() { controller?.pause() }
    fun play() { controller?.play(); checkStart() }

    /** Jumps to a song of the queue (by id) at a position: used to take the music back from Music Assistant. */
    fun resumeAt(songId: String?, positionMs: Long) {
        val c = controller ?: return
        val idx = (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId == songId }
        if (idx != null) c.seekTo(idx, positionMs) else c.seekTo(positionMs)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun next() { if (!remote { m, id -> m.command(id, "next") }) controller?.seekToNextMediaItem() }
    fun previous() { if (!remote { m, id -> m.command(id, "previous") }) controller?.seekToPrevious() }
    fun seekTo(ms: Long) {
        if (remote { m, id -> m.seek(id, ms / 1000) }) {
            remoteNow?.let { n -> remoteNow = n.copy(positionSec = ms / 1000.0); remoteAt = android.os.SystemClock.elapsedRealtime() }
            refresh()
            return
        }
        pendingStart = null
        controller?.seekTo(ms); refresh()
    }
    /** [index] counts songs only (DJ transitions are skipped). */
    fun skipTo(index: Int) {
        val c = controller ?: return
        if (MaState.activePlayer != null) {
            val item = remoteItems.getOrNull(index) ?: return
            remote { m, id -> m.playItem(id, item.itemId) }
            return
        }
        val real = realIndex(c, index) ?: return
        c.seekTo(real, 0); c.play()
    }
    fun setShuffle(on: Boolean) {
        if (remote { m, id -> m.setShuffle(id, on) }) {
            remoteNow?.let { remoteNow = it.copy(shuffle = on) }
            refresh()
            return
        }
        controller?.shuffleModeEnabled = on
    }

    fun cycleRepeat() {
        remoteNow?.takeIf { MaState.activePlayer != null }?.let { n ->
            val next = when (n.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" }
            if (remote { m, id -> m.setRepeat(id, next) }) {
                remoteNow = n.copy(repeat = next)
                refresh()
                return
            }
        }
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
}
