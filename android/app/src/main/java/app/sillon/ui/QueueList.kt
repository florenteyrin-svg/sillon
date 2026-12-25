package app.sillon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.sillon.player.QueueTrack

/** A line of the queue. [song]: its place in the player's list. The same song twice gets two keys. */
private data class QueueRow(val key: String, val track: QueueTrack, val song: Int)

private fun rowsOf(queue: List<QueueTrack>, order: List<Int>): List<QueueRow> {
    val seen = HashMap<String, Int>()
    return order.mapNotNull { i ->
        val t = queue.getOrNull(i) ?: return@mapNotNull null
        val n = seen.merge(t.id, 1, Int::plus)
        QueueRow("${t.id}#$n", t, i)
    }
}

/** The line being carried by the finger. The list on screen changes at once; the player is told when it is dropped. */
private class QueueDrag(val list: LazyListState) {
    var rows by mutableStateOf(emptyList<QueueRow>())
    var key by mutableStateOf<String?>(null)
    var top by mutableFloatStateOf(0f) // where the finger holds the line, in the list's window
    var locked = -1
    private var from = 0

    private fun shown(k: String?) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k }

    fun offset(k: String): Float = if (k == key) shown(k)?.let { top - it.offset } ?: 0f else 0f

    fun start(k: String) {
        val item = shown(k) ?: return
        from = rows.indexOfFirst { it.key == k }
        top = item.offset.toFloat()
        key = k
    }

    fun by(dy: Float) { if (key != null) { top += dy; settle() } }

    /** Changes places with the line whose middle has been passed. */
    fun settle() {
        val me = shown(key) ?: return
        val middle = top + me.size / 2f
        val over = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != key && middle >= it.offset && middle <= it.offset + it.size } ?: return
        // Only once past its middle: two lines must not swap back and forth
        val passed = if (over.index > me.index) middle > over.offset + over.size / 2f else middle < over.offset + over.size / 2f
        val a = rows.indexOfFirst { it.key == key }
        val b = rows.indexOfFirst { it.key == over.key }
        if (!passed || a < 0 || b < 0 || rows[b].song <= locked) return
        // The list holds on to its first line: when that one moves, the view must not follow it
        if (minOf(me.index, over.index) <= list.firstVisibleItemIndex) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        rows = rows.toMutableList().apply { add(b, removeAt(a)) }
    }

    /** The move made, as places before and after, or null when the line is back where it was. */
    fun drop(): Pair<Int, Int>? {
        val to = rows.indexOfFirst { it.key == key }
        key = null
        return if (to >= 0 && to != from) from to to else null
    }

    /** How fast the list goes on by itself while the line is held near an edge (pixels per second). */
    fun pull(): Float {
        val me = shown(key) ?: return 0f
        val end = list.layoutInfo.viewportEndOffset
        val edge = me.size.toFloat()
        val low = top + me.size - (end - edge)
        val high = edge / 2 - top
        return when {
            low > 0 -> (low / edge).coerceAtMost(1.5f) * 1100f
            high > 0 -> -(high / edge).coerceAtMost(1.5f) * 1100f
            else -> 0f
        }
    }
}

/**
 * The queue in the order it plays, opened at the song playing: a tap plays, the handle moves a song, the cross
 * takes it out. Apart from the player, so that the passing time does not draw it again.
 * [remote]: the queue is a speaker's; what it has already been given, up to [locked], stays where it is.
 */
@Composable
internal fun QueueList(queue: List<QueueTrack>, order: List<Int>, index: Int, remote: Boolean, locked: Int, modifier: Modifier) {
    val ctx = LocalApp.current
    val touch = LocalHapticFeedback.current
    val list = rememberLazyListState(order.indexOf(index).coerceAtLeast(0))
    val drag = remember { QueueDrag(list) }
    val source = remember(queue, order) { rowsOf(queue, order) }
    var taken by remember { mutableStateOf<List<QueueRow>?>(null) }
    // The player's queue, except while a line is carried. After a drop the list stays as it was left until the player answers.
    if (taken !== source && drag.key == null) { taken = source; drag.rows = source }
    drag.locked = if (remote) locked else -1
    val dropped by rememberUpdatedState { drag.drop()?.let { (a, b) -> ctx.player.moveInQueue(a, b) } }
    val carried = drag.key
    LaunchedEffect(carried) {
        if (carried == null) return@LaunchedEffect
        var before = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val v = drag.pull()
            if (v != 0f && list.scrollBy(v * (now - before) / 1e9f) != 0f) drag.settle()
            before = now
        }
    }
    LazyColumn(modifier, state = list) {
        itemsIndexed(drag.rows, key = { _, r -> r.key }, contentType = { _, _ -> 0 }) { _, r ->
            val held = drag.key == r.key
            Row(
                (if (held) Modifier.zIndex(1f).graphicsLayer { translationY = drag.offset(r.key) }
                    .background(Color(0xF22A2A30), RoundedCornerShape(10.dp)) else Modifier.animateItem())
                    .fillMaxWidth().clickable { ctx.player.skipTo(r.song) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(artFor(ctx, r.track, 150), Modifier.size(44.dp), corner = 6.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.Center) {
                    Text(r.track.title, color = if (r.song == index) MaterialTheme.colorScheme.primary else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.track.artist, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                if (!remote || r.song > locked) {
                    // The song playing stays: "suivant" is there to leave it
                    if (r.song != index) IconButton(onClick = { ctx.player.removeFromQueue(r.song) }) {
                        Icon(Icons.Filled.Close, "Enlever ${r.track.title}", tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.size(48.dp).pointerInput(r.key) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            drag.start(r.key)
                            touch.performHapticFeedback(HapticFeedbackType.LongPress)
                            drag(down.id) { drag.by(it.positionChange().y); it.consume() }
                            dropped()
                        }
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.DragHandle, "Déplacer ${r.track.title}", tint = Color.White.copy(alpha = 0.7f))
                    }
                } else Box(Modifier.size(48.dp))
            }
        }
    }
}
