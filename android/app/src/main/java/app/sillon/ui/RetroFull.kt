package app.sillon.ui

import androidx.compose.runtime.LaunchedEffect
import coil3.toBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import app.sillon.player.QueueTrack
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sin

/** What the full-screen retro players can do (the same actions as the original player). */
class PlayerActions(
    val close: () -> Unit, val toggle: () -> Unit, val previous: () -> Unit, val next: () -> Unit,
    val seek: (Float) -> Unit, val shuffle: () -> Unit, val repeat: () -> Unit, val favorite: () -> Unit,
    val lyrics: () -> Unit, val queue: () -> Unit, val output: () -> Unit,
)

class FullState(
    val track: QueueTrack, val art: String?, val playing: Boolean, val positionMs: Long, val durationMs: Long,
    val index: Int, val count: Int, val shuffle: Boolean, val repeatMode: Int, val favorite: Boolean, val lyricsOk: Boolean,
    val video: String? = null, val songMs: Long = positionMs, val mixing: Float? = null,
) {
    val progress get() = (positionMs.toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    fun info() = RetroInfo(track, art, playing, progress, positionMs, index, count, video)
}

/** The phone's music volume, followed live (buttons on the side included). */
@Composable
private fun rememberVolume(): Pair<Float, (Float) -> Unit> {
    val context = LocalContext.current
    val am = remember { runCatching { context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager }.getOrNull() }
    val stream = android.media.AudioManager.STREAM_MUSIC
    val max = remember { runCatching { am?.getStreamMaxVolume(stream) }.getOrNull()?.coerceAtLeast(1) ?: 1 }
    var vol by remember { mutableFloatStateOf(runCatching { am!!.getStreamVolume(stream).toFloat() / max }.getOrDefault(0.6f)) }
    DisposableEffect(Unit) {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) { am?.let { vol = it.getStreamVolume(stream).toFloat() / max } }
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(context, r, android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        onDispose { runCatching { context.unregisterReceiver(r) } }
    }
    return vol to { v: Float -> val c = v.coerceIn(0f, 1f); vol = c; runCatching { am?.setStreamVolume(stream, round(c * max).toInt(), 0) } }
}

private fun Modifier.swipeDownToClose(onClose: () -> Unit) = pointerInput(Unit) {
    var total = 0f
    detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total > 220f) onClose() }) { c, dy -> total += dy; c.consume() }
}

private fun Modifier.tap(onClick: () -> Unit) =
    clickable(interactionSource = MutableInteractionSource(), indication = null, onClick = onClick)

/** A slim bar to drag: progress or volume. */
@Composable
private fun DragBar(value: Float, color: Color, track: Color, height: Int, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier, knob: Boolean = false) {
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    Box(modifier.height(28.dp).pointerInput(Unit) {
        detectTapGestures { change((it.x / size.width).coerceIn(0f, 1f)); done() }
    }.pointerInput(Unit) {
        detectDragGestures(onDragEnd = { done() }, onDragCancel = { done() }) { c, _ -> change((c.position.x / size.width).coerceIn(0f, 1f)) }
    }, contentAlignment = Alignment.CenterStart) {
        Canvas(Modifier.fillMaxWidth().height(height.dp)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = r)
            drawRoundRect(color, size = Size(size.width * value, size.height), cornerRadius = r)
            if (knob) drawRoundRect(color, Offset(size.width * value + 2.dp.toPx(), -4.dp.toPx()), Size(3.dp.toPx(), size.height + 8.dp.toPx()), CornerRadius(2.dp.toPx()))
        }
    }
}

// ======================================================================= the "objet" player

private enum class Obj { VINYL, CD, TAPE, REEL }

private fun objFor(t: QueueTrack) = when (t.quality) {
    "hires" -> Obj.VINYL; "cd" -> Obj.CD; "atmos" -> Obj.REEL; else -> Obj.TAPE
}

private fun objAccent(o: Obj) = when (o) { Obj.VINYL -> Color(0xFFE2485A); Obj.CD -> Color(0xFFFF7A1A); Obj.TAPE -> Color(0xFFF2A33A); Obj.REEL -> Color(0xFF5FD3C0) }

@Composable
fun ObjetPlayer(st: FullState, a: PlayerActions, lyrics: Boolean = false, menu: @Composable () -> Unit = { SongMenu(st.track) }) {
    val t = st.track
    val o = objFor(t)
    val accent = objAccent(o)
    var seeking by remember { mutableStateOf<Float?>(null) }
    val (vol, setVol) = rememberVolume()
    val mono = TextStyle(fontFamily = Mono, fontSize = 10.sp, letterSpacing = 1.2.sp, color = Color(0xFF8B8B90))
    // The background takes the album cover's colours (dark enough for the text), changing smoothly with the song
    val pal = rememberCoverPalette(st.art)
    val base by androidx.compose.animation.animateColorAsState(androidx.compose.ui.graphics.lerp(Color.Black, pal[2], 0.22f), tween(900), label = "base")
    val glowLow by androidx.compose.animation.animateColorAsState(pal[0].copy(alpha = 0.5f), tween(900), label = "low")
    val glowHigh by androidx.compose.animation.animateColorAsState(pal[1].copy(alpha = 0.35f), tween(900), label = "high")
    Box(Modifier.fillMaxSize().background(base).drawBehind {
        drawRect(Brush.radialGradient(listOf(glowLow, Color.Transparent), Offset(size.width / 2, size.height * 0.85f), size.height * 0.7f))
        drawRect(Brush.radialGradient(listOf(glowHigh, Color.Transparent), Offset(size.width * 0.2f, size.height * 0.1f), size.height * 0.5f))
    }) {
        if (CoverFx.aura.value) AuraBackground(st.art, Modifier.fillMaxSize(), strength = 0.28f)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
                IconButton(onClick = a.close) { Icon(Icons.Filled.KeyboardArrowDown, "Fermer", tint = Color(0xFF9A9A9F)) }
                Column(Modifier.weight(1f).padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(t.title, color = Color(0xFFF2F2F2), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.artist, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val spec = listOf("%02d/%02d".format(st.index + 1, st.count), t.spec.ifEmpty { qualityText(t) }).joinToString(" · ")
                    Text(spec, style = mono, maxLines = 1, modifier = Modifier.padding(top = 6.dp), textAlign = TextAlign.Center)
                }
                menu()
            }
            // Lyrics stay in the same look: they take the place of the object
            if (lyrics) LyricsView(t.id, st.songMs, st.playing, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp))
            else Box(Modifier.weight(1f).fillMaxWidth().swipeDownToClose(a.close), contentAlignment = Alignment.Center) {
                val i = st.info()
                when (o) {
                    Obj.VINYL -> Stage(330.dp, 330.dp, Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 10.dp)) { ObjVinyl(i) }
                    Obj.CD -> Stage(310.dp, 310.dp, Modifier.fillMaxSize().padding(14.dp)) { ObjCd(i) }
                    Obj.TAPE -> Stage(320.dp, 210.dp, Modifier.fillMaxSize().padding(14.dp)) { ObjTape(i) }
                    Obj.REEL -> Stage(300.dp, 340.dp, Modifier.fillMaxSize().padding(14.dp)) { ObjReel(i) }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                Row(Modifier.height(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
                    Text("  " + when (o) {
                        Obj.VINYL -> "33⅓ TR/MIN"; Obj.CD -> "LECTURE CD"; Obj.REEL -> "19 CM/S"
                        Obj.TAPE -> if (t.isCatalog) "APPLE MUSIC · FACE A" else "FACE A · TYPE I"
                    }, style = mono.copy(fontSize = 9.sp))
                    Spacer(Modifier.weight(1f))
                    if (st.mixing != null) MixBadge(st.mixing, st.playing, accent)
                }
                val pos = seeking ?: st.progress
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(fmt((pos * st.durationMs).toLong()), style = mono.copy(color = Color(0xFFBBBBBB)))
                    DragBar(pos, accent, Color(0xFF3A3A3E), 3, { seeking = it }, { seeking?.let(a.seek); seeking = null },
                        Modifier.weight(1f).padding(horizontal = 10.dp))
                    Text("-" + fmt(((1 - pos) * st.durationMs).toLong()), style = mono.copy(color = Color(0xFFBBBBBB)))
                }
                Row(Modifier.padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("VOL", style = mono.copy(fontSize = 9.sp))
                    DragBar(vol, accent, Color(0xFF2C2C30), 8, setVol, {}, Modifier.weight(1f).padding(start = 10.dp), knob = true)
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = a.shuffle) { Icon(Icons.Filled.Shuffle, "Aléatoire", tint = accent.copy(alpha = if (st.shuffle) 1f else 0.45f), modifier = Modifier.size(20.dp)) }
                    IconButton(onClick = a.previous) { Icon(Icons.Filled.SkipPrevious, "Précédent", tint = accent, modifier = Modifier.size(30.dp)) }
                    IconButton(onClick = a.toggle, modifier = Modifier.size(70.dp)) {
                        Icon(if (st.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (st.playing) "Pause" else "Lecture", tint = accent, modifier = Modifier.size(54.dp))
                    }
                    IconButton(onClick = a.next) { Icon(Icons.Filled.SkipNext, "Suivant", tint = accent, modifier = Modifier.size(30.dp)) }
                    IconButton(onClick = a.repeat) {
                        Icon(if (st.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Répéter",
                            tint = accent.copy(alpha = if (st.repeatMode != Player.REPEAT_MODE_OFF) 1f else 0.45f), modifier = Modifier.size(20.dp))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    val dim = Color(0xFF8B8B90)
                    IconButton(onClick = a.favorite) {
                        Icon(if (st.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Favori", tint = if (st.favorite) Color(0xFFFF4D6D) else dim)
                    }
                    IconButton(onClick = a.lyrics, enabled = st.lyricsOk) {
                        Icon(Icons.Filled.Lyrics, "Paroles", tint = if (lyrics) accent else dim.copy(alpha = if (st.lyricsOk) 1f else 0.3f))
                    }
                    IconButton(onClick = a.output) { Icon(Icons.Filled.Cast, "Où écouter", tint = dim) }
                    IconButton(onClick = a.queue) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "File d'attente", tint = dim) }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.ObjVinyl(i: RetroInfo) {
    val angle = spin(i.playing, 200f)
    val px = 318f; val py = 52f; val len = 236f
    val target = if (i.playing) armAngle(px, py, len, 165f, 165f, 142f - 78f * i.progress) else 2f
    val arm by animateFloatAsState(target, tween(if (i.playing) 900 else 600), label = "arm")
    Canvas(Modifier.at(0, 0, 330, 330)) {
        val c = center; val r = size.width / 2
        drawCircle(Color(0x99000000), r, c + Offset(0f, 14.dp.toPx()))
        drawCircle(Color(0xFF2B2B2E), r, c)
        drawCircle(Color(0xFF1A1A1C), r - 2.dp.toPx(), c)
        rotate(angle, c) {
            for (k in 0 until 100) rotate(k * 3.6f, c) {
                drawCircle(Color(0xFF5A5A60), 1.6.dp.toPx(), Offset(c.x, 7.dp.toPx()))
            }
        }
    }
    Record(i.art, angle, Modifier.at(18, 18, 294, 294), video = i.video)
    Canvas(Modifier.fillMaxSize()) {
        val u = 1.dp.toPx()
        drawRoundRect(Brush.horizontalGradient(listOf(Color(0xFF555555), Color(0xFFCCCCCC), Color(0xFF555555)), (px - 12) * u, (px + 12) * u),
            Offset((px - 12) * u, 8 * u), Size(24 * u, 34 * u), CornerRadius(4 * u))
        tonearm(px * u, py * u, len * u, arm, 7 * u)
    }
}

@Composable
private fun BoxScope.ObjCd(i: RetroInfo) {
    val angle = spin(i.playing, 300f)
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(Color(0x99000000), size.width / 2, center + Offset(0f, 14.dp.toPx()))
        drawCircle(Color(0xFF333333), size.width / 2, center)
        drawCircle(Color(0xFF111111), size.width / 2 - 2.dp.toPx(), center)
    }
    Box(Modifier.at(10, 10, 290, 290).graphicsLayer { rotationZ = angle }) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.width / 2
            drawCircle(Brush.sweepGradient(listOf(
                Color(0xFFE9ECEF), Color(0xFFFBE6F3), Color(0xFFDFF3FF), Color(0xFFF2F9E3), Color(0xFFE9ECEF), Color(0xFFCFD3D8),
                Color(0xFFF6E1F6), Color(0xFFD9F1FF), Color(0xFFEEF8D8), Color(0xFFE9ECEF), Color(0xFFD7DADF), Color(0xFFE9ECEF)), center), r, center)
            drawCircle(Color(0x8CFFFFFF), r * 0.2f, center, style = Stroke(r * 0.015f))
            drawCircle(Color(0x40000000), r, center, style = Stroke(1f))
        }
        // The album cover printed on the disc, like a picture CD
        if (i.art != null) coil3.compose.AsyncImage(i.art, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.fillMaxSize().padding(4.dp).clip(CircleShape))
        // The animated cover printed on the disc: it turns and moves at the same time
        if (i.video != null) AnimatedCover(i.video, Modifier.fillMaxSize().padding(4.dp).clip(CircleShape))
        else Column(Modifier.offset(44.dp, 70.dp)) {
            Text("SILLON", style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp, color = Color(0xFF55595F)))
            Text("COMPACT DISC · DIGITAL AUDIO", style = TextStyle(fontSize = 6.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp, color = Color(0xFF6A6E74)))
        }
    }
    // The light does not turn with the disc
    Canvas(Modifier.at(10, 10, 290, 290)) {
        val r = size.width / 2
        if (i.art != null) {
            // Rainbow sheen over the print, and the clear plastic ring around the hole
            drawCircle(Brush.sweepGradient(listOf(Color(0x00FFFFFF), Color(0x40F5C8E8), Color(0x40C6E9FF), Color(0x00FFFFFF), Color(0x00FFFFFF),
                Color(0x38E8F7C3), Color(0x40F0D2F6), Color(0x00FFFFFF)), center), r, center)
            drawCircle(Color(0xD9CFD3D8), r * 0.3f, center)
            drawCircle(Color(0x66FFFFFF), r * 0.3f, center, style = Stroke(1.5f))
            drawCircle(Color(0xFFB9BDC2), r, center, style = Stroke(r * 0.03f))
        }
        drawCircle(Brush.linearGradient(0f to Color(0x30FFFFFF), 0.45f to Color.Transparent, 0.75f to Color(0x14000000), 1f to Color.Transparent), r, center)
        drawCircle(Color(0xFFD9DCE0), r * 0.16f, center)
        drawCircle(Color(0xFF9BA0A6), r * 0.115f, center)
        drawCircle(Color(0xFF0F0F10), r * 0.075f, center)
    }
}

/**
 * The cassette (MP3, AAC, streaming): the same drawing as the widget's (Cassette), the album cover stuck on top,
 * the song on the strip. The body is drawn again only when the tape has moved; the reels turn every frame.
 */
@Composable
private fun BoxScope.ObjTape(i: RetroInfo) {
    val angle = spin(i.playing, -140f) // the reels turn anticlockwise, like a real cassette playing
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    var cover by remember(i.art) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(i.art) {
        if (i.art == null) return@LaunchedEffect
        cover = runCatching {
            coil3.SingletonImageLoader.get(context).execute(
                coil3.request.ImageRequest.Builder(context).data(i.art).size(160).build()).image?.toBitmap()
        }.getOrNull()?.let { if (it.config == android.graphics.Bitmap.Config.HARDWARE) it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else it }
    }
    val t = i.track
    val time = if (t.duration > 0) "%d:%02d".format(t.duration / 60, t.duration % 60) else ""
    val step = (i.progress * 300).toInt()
    val body = remember(t.id, cover, step, density) {
        app.sillon.widget.Cassette.body(context, app.sillon.widget.Cassette.Info(t.title, t.artist, t.album, time), cover, step / 300f, density)
            .asImageBitmap()
    }
    Canvas(Modifier.fillMaxSize()) {
        drawRoundRect(Color(0x80000000), Offset(0f, 12.dp.toPx()), size, CornerRadius(12.dp.toPx()))
        drawImage(body, dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()))
        drawIntoCanvas { cv ->
            val nc = cv.nativeCanvas
            nc.save()
            nc.scale(size.width / app.sillon.widget.Cassette.W, size.height / app.sillon.widget.Cassette.H)
            app.sillon.widget.Cassette.reel(nc, app.sillon.widget.Cassette.LEFT_X, app.sillon.widget.Cassette.REEL_Y, angle)
            app.sillon.widget.Cassette.reel(nc, app.sillon.widget.Cassette.RIGHT_X, app.sillon.widget.Cassette.REEL_Y, angle)
            nc.restore()
        }
    }
}

@Composable
private fun BoxScope.ObjReel(i: RetroInfo) {
    val angle = spin(i.playing, 90f)
    val tm = clockSeconds(i.playing)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Brush.verticalGradient(listOf(Color(0xFF2A2A2C), Color(0xFF1B1B1D))))
        .border(1.dp, Color(0xFF3A3A3E), RoundedCornerShape(12.dp))) {
        Canvas(Modifier.fillMaxSize()) {
            val u = 1.dp.toPx()
            val lc = Offset(76 * u, 80 * u); val rc = Offset(size.width - 76 * u, 80 * u)
            drawLine(Color(0xFF4A2E1A), lc + Offset(0f, 50 * u), Offset(size.width / 2, 178 * u), 2 * u)
            drawLine(Color(0xFF4A2E1A), rc + Offset(0f, 50 * u), Offset(size.width / 2, 178 * u), 2 * u)
            for ((c, amount) in listOf(lc to (1f - i.progress), rc to i.progress)) {
                drawCircle(Color(0x99000000), 64 * u, c + Offset(0f, 4 * u))
                drawCircle(Color(0xFFC9C9CC), 64 * u, c)
                drawCircle(Color(0xFF5A3A24), (22 + 38 * amount) * u, c)
                rotate(angle, c) {
                    for (k in 0 until 3) rotate(k * 120f, c) {
                        drawArc(Color(0xFF1B1B1D), -20f, 40f, true, Offset(c.x - 58 * u, c.y - 58 * u), Size(116 * u, 116 * u), alpha = 0.92f)
                    }
                }
                drawCircle(Color(0xFFAAAAAA), 11 * u, c); drawCircle(Color(0xFF555555), 11 * u, c, style = Stroke(3 * u))
            }
            drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFBFC1C5), Color(0xFF8C8F94)), 162 * u, 202 * u),
                Offset(96 * u, 162 * u), Size(size.width - 192 * u, 40 * u), CornerRadius(5 * u))
            for (k in 0 until 5) drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFE5E5E8), Color(0xFFA9ABB0)), 304 * u, 318 * u),
                Offset((30 + k * 52) * u, 304 * u), Size(38 * u, 14 * u), CornerRadius(3 * u))
        }
        VuMeter(if (i.playing) level(tm, 0.4f) else 0f, Modifier.at(18, 222, 96, 52))
        VuMeter(if (i.playing) level(tm, 2.2f) else 0f, Modifier.at(186, 222, 96, 52))
        Text("%04d".format((i.positionMs / 1000) % 10000), style = glowText(Color(0xFF7DFCD6), 13, 10f),
            modifier = Modifier.offset(124.dp, 236.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF06100D)).padding(horizontal = 6.dp, vertical = 4.dp))
    }
}

// ======================================================================= the full-screen hi-fi

@Composable
fun HifiPlayer(st: FullState, a: PlayerActions) {
    val t = st.track
    val deck = deckFor(t)
    val tm = clockSeconds(st.playing)
    val (vol, setVol) = rememberVolume()
    var seeking by remember { mutableStateOf<Float?>(null) }
    // The cabinet: walnut sides, dark back
    Box(Modifier.fillMaxSize().background(Color(0xFF151313)).drawBehind {
        val side = size.width * 0.05f
        for (x0 in listOf(0f, size.width - side)) {
            drawRect(Brush.horizontalGradient(listOf(Color(0xFF3B2414), Color(0xFF5A3A22), Color(0xFF4A2E1A)), x0, x0 + side), Offset(x0, 0f), Size(side, size.height))
        }
        var x = 0f; while (x < size.width) { drawRect(Color(0x2E000000), Offset(x, 0f), Size(1f, size.height)); x += 5.dp.toPx() }
    }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().height(22.dp).tap(a.close), contentAlignment = Alignment.Center) {
                if (st.mixing != null) MixBadge(st.mixing, st.playing, Color(0xFFF2A33A))
                else Box(Modifier.size(40.dp, 5.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.4f)))
            }
            Stage(342.dp, 748.dp, Modifier.weight(1f).fillMaxWidth().padding(bottom = 6.dp)) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HifiTurntable(st, deck == Deck.VINYL, Modifier.swipeDownToClose(a.close))
                    HifiAmp(st, deck, tm, vol, setVol, seeking, { seeking = it }, { seeking?.let(a.seek); seeking = null }, a)
                    HifiCd(st, deck == Deck.CD, a)
                    HifiTape(st, deck == Deck.TAPE)
                    Row(Modifier.fillMaxWidth().height(178.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Speaker(if (st.playing) level(tm, 0.9f) else 0f, Modifier.weight(1f))
                        Speaker(if (st.playing) level(tm, 1.7f) else 0f, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private val BlackFace = Brush.verticalGradient(listOf(Color(0xFF2A2A2D), Color(0xFF161618)))
private fun nameStyle(c: Color = Color(0xFF8D8D92), size: Float = 7.5f) = TextStyle(fontFamily = Label, fontSize = size.sp, letterSpacing = 2.sp, color = c)

@Composable
private fun Unit3(height: Int, on: Boolean, modifier: Modifier = Modifier, dim: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(4.dp)).background(BlackFace)) {
        Canvas(Modifier.fillMaxSize()) { var x = 0f; while (x < size.width) { drawRect(Color(0x09FFFFFF), Offset(x, 0f), Size(1f, size.height)); x += 3.dp.toPx() } }
        content()
        if (!on && dim) Box(Modifier.fillMaxSize().background(Color(0x8C000000)))
    }
}

@Composable
private fun Led(on: Boolean, modifier: Modifier) =
    Box(modifier.size(5.dp).clip(CircleShape).background(if (on) Color(0xFFFF3B3B) else Color(0xFF3A1010)))

@Composable
private fun HifiTurntable(st: FullState, on: Boolean, modifier: Modifier) {
    val angle = spin(st.playing && on, 200f)
    val arm by animateFloatAsState(if (on && st.playing) 34f + 9f * st.progress else 6f, tween(800), label = "tt-arm")
    Unit3(150, on, modifier) {
        Canvas(Modifier.at(40, 12, 224, 104)) {
            drawOval(Color(0xFF4D4D50), Offset(0f, 6.dp.toPx()), Size(size.width, size.height - 6.dp.toPx()))
            drawOval(Color(0xFF9B9B9E), Offset.Zero, Size(size.width, size.height - 6.dp.toPx()))
        }
        Box(Modifier.at(48, 15, 208, 92)) {
            Box(Modifier.requiredSize(208.dp).align(Alignment.Center).graphicsLayer { scaleY = 92f / 208f }) { Record(st.art, angle, Modifier.fillMaxSize()) }
        }
        Canvas(Modifier.fillMaxSize()) { val u = 1.dp.toPx(); tonearm(282 * u, 22 * u, 88 * u, arm, 4.5f * u) }
        // dust cover
        Box(Modifier.at(3, 3, 336, 121).clip(RoundedCornerShape(4.dp)).border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(4.dp))
            .background(Brush.linearGradient(0f to Color(0x24FFFFFF), 0.45f to Color(0x05FFFFFF), 1f to Color(0x12FFFFFF))))
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(24.dp).background(Brush.verticalGradient(listOf(Color(0xFF1C1C1E), Color(0xFF0F0F10))))) {
            Text("SILLON · DIRECT DRIVE TURNTABLE", style = nameStyle(), modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp))
            Row(Modifier.align(Alignment.CenterEnd).padding(end = 26.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SpeedKey("33", on); SpeedKey("45", false)
            }
        }
        Led(on, Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 9.dp))
    }
}

@Composable
private fun HifiAmp(st: FullState, deck: Deck, tm: Float, vol: Float, setVol: (Float) -> Unit,
                    seeking: Float?, onSeek: (Float) -> Unit, onSeekDone: () -> Unit, a: PlayerActions) {
    val t = st.track
    val cyan = Color(0xFF7DFCD6)
    val src = when (deck) { Deck.VINYL -> "PHONO"; Deck.CD -> if (t.quality == "atmos") "ATMOS" else "CD"; Deck.TAPE -> "TAPE"; Deck.STREAM -> "STREAM" }
    Unit3(212, true) {
        // The big display does the work of the player's screen
        Box(Modifier.at(10, 10, 322, 124).clip(RoundedCornerShape(5.dp)).background(Brush.verticalGradient(listOf(Color(0xFF08120F), Color(0xFF040907))))
            .padding(horizontal = 10.dp, vertical = 8.dp)) {
            val small = glowText(cyan, 9, 8f).copy(letterSpacing = 1.sp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(src, style = small, modifier = Modifier.border(1.dp, cyan.copy(alpha = 0.6f), RoundedCornerShape(2.dp)).padding(horizontal = 4.dp))
                Text("  " + t.spec.ifEmpty { qualityText(t) }.uppercase(Locale.FRENCH), style = small, maxLines = 1, overflow = TextOverflow.Clip, modifier = Modifier.weight(1f))
                Text("TRACK %02d/%02d".format(st.index + 1, st.count), style = small)
            }
            Text(t.title.uppercase(Locale.FRENCH), style = glowText(cyan, 19, 12f).copy(letterSpacing = 1.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 20.dp, end = 70.dp))
            Text(t.artist.uppercase(Locale.FRENCH), style = glowText(cyan, 11, 8f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 44.dp, end = 70.dp))
            val pos = seeking ?: st.progress
            Text(fmt((pos * st.durationMs).toLong()), style = glowText(cyan, 24, 12f), modifier = Modifier.align(Alignment.TopEnd).padding(top = 30.dp))
            // Progress in segments: tap or drag to move in the song
            val change by rememberUpdatedState(onSeek); val done by rememberUpdatedState(onSeekDone)
            Canvas(Modifier.fillMaxWidth().padding(top = 70.dp).height(14.dp)
                .pointerInput(Unit) { detectTapGestures { change((it.x / size.width).coerceIn(0f, 1f)); done() } }
                .pointerInput(Unit) { detectDragGestures(onDragEnd = { done() }, onDragCancel = { done() }) { c, _ -> change((c.position.x / size.width).coerceIn(0f, 1f)) } }) {
                val n = 28; val gap = 2.dp.toPx(); val w = (size.width - gap * (n - 1)) / n; val lit = (pos * n).toInt()
                for (k in 0 until n) drawRect(if (k < lit) cyan else cyan.copy(alpha = 0.15f), Offset(k * (w + gap), 4.dp.toPx()), Size(w, 5.dp.toPx()))
            }
            Canvas(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(22.dp)) {
                val n = 20; val gap = 2.dp.toPx(); val w = (size.width - gap * (n - 1)) / n; val amber = Color(0xFFFFB347)
                for (k in 0 until n) {
                    val lv = if (st.playing) (0.2f + 0.75f * abs(sin(tm * (1.6f + k * 0.33f) + k * 1.7f)) * (1f - k / 30f)) else 0.08f
                    var y = size.height
                    while (y > size.height * (1 - lv)) { drawRect(amber, Offset(k * (w + gap), y - 2.dp.toPx()), Size(w, 2.dp.toPx())); y -= 3.dp.toPx() }
                }
            }
        }
        // Source keys: lit by the format playing
        Row(Modifier.offset(12.dp, 144.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("PHONO", if (src == "ATMOS") "ATMOS" else "CD", "TAPE", "STREAM").forEach { s ->
                val lit = s == src
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(34.dp, 12.dp).clip(RoundedCornerShape(2.dp)).background(Brush.verticalGradient(listOf(Color(0xFF3A3A3D), Color(0xFF222222))))
                        .then(if (lit) Modifier.border(1.dp, Color(0xFFFF9A1F), RoundedCornerShape(2.dp)) else Modifier))
                    Text(s, style = nameStyle(if (lit) Color(0xFFFFB347) else Color(0xFF999999)).copy(letterSpacing = 1.sp), modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
        // Function keys: the player's other buttons
        Row(Modifier.offset(12.dp, 178.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill(if (st.favorite) "♥ FAVORI" else "♡ FAVORI", st.favorite, a.favorite)
            Pill("PAROLES", false, if (st.lyricsOk) a.lyrics else ({}))
            Pill("FILE", false, a.queue)
            Pill("SORTIE", false, a.output)
            Pill("ALÉA", st.shuffle, a.shuffle)
            Pill(if (st.repeatMode == Player.REPEAT_MODE_ONE) "RÉP 1" else "RÉP", st.repeatMode != Player.REPEAT_MODE_OFF, a.repeat)
        }
        // Volume knob: drag up or down to turn it
        val setV by rememberUpdatedState(setVol); val curV by rememberUpdatedState(vol)
        Canvas(Modifier.offset(272.dp, 140.dp).size(58.dp).pointerInput(Unit) {
            detectDragGestures { c, d -> c.consume(); setV(curV + (d.x - d.y) / 300f) }
        }) {
            drawCircle(Color(0xFF3A3A3D), size.width / 2, center)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF5A5A5E), Color(0xFF1A1A1C)), Offset(size.width * 0.4f, size.height * 0.3f), size.width * 0.7f), size.width / 2 - 3.dp.toPx(), center)
            rotate(-135f + 270f * vol, center) {
                drawLine(Color(0xFFFF7A1A), Offset(center.x, 7.dp.toPx()), Offset(center.x, 18.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
            }
        }
        Text("VOLUME", style = nameStyle(size = 6.5f), modifier = Modifier.offset(284.dp, 201.dp))
        Led(true, Modifier.offset(258.dp, 146.dp))
    }
}

@Composable
private fun Pill(text: String, on: Boolean, onClick: () -> Unit) {
    Text(text, style = nameStyle(if (on) Color(0xFFFFB347) else Color(0xFFAAAAAA), 7f).copy(letterSpacing = 1.sp),
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Brush.verticalGradient(listOf(Color(0xFF3A3A3D), Color(0xFF222222))))
            .clickable(onClick = onClick).padding(horizontal = 7.dp, vertical = 4.dp))
}

@Composable
private fun HifiCd(st: FullState, on: Boolean, a: PlayerActions) {
    val cyan = Color(0xFF7DFCD6)
    // The transport keys stay usable whatever the format: they are the player's controls
    Unit3(84, on, dim = false) {
        Box(Modifier.at(12, 12, 180, 16).clip(RoundedCornerShape(2.dp)).background(Brush.verticalGradient(listOf(Color(0xFF0A0A0A), Color(0xFF2A2A2C)))))
        Text("COMPACT DISC DIGITAL AUDIO", style = nameStyle(Color(0xFF777777), 6.5f).copy(letterSpacing = 1.4.sp), modifier = Modifier.offset(12.dp, 32.dp))
        Text("CD-16", style = nameStyle(), modifier = Modifier.offset(204.dp, 32.dp))
        Box(Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp).size(92.dp, 30.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF040907)),
            contentAlignment = Alignment.Center) {
            if (on) Text("%02d %s".format(st.index + 1, fmt(st.positionMs)), style = glowText(cyan, 15, 10f))
            else Text("-- -:--", style = TextStyle(fontFamily = Mono, fontSize = 15.sp, color = Color(0xFF13251F)))
        }
        Led(on, Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 12.dp))
        Row(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key("⏮", 40) { a.previous() }
            Key("◀◀", 40) { a.seek((st.progress - 10_000f / st.durationMs.coerceAtLeast(1)).coerceAtLeast(0f)) }
            Key(if (st.playing) "❚❚" else "▶", 56, cyan) { a.toggle() }
            Key("▶▶", 40) { a.seek((st.progress + 10_000f / st.durationMs.coerceAtLeast(1)).coerceAtMost(0.999f)) }
            Key("⏭", 40) { a.next() }
            Key("■", 40) { if (st.playing) a.toggle(); a.seek(0f) }
        }
    }
}

@Composable
private fun Key(text: String, width: Int, color: Color = Color(0xFFDDDDDD), onClick: () -> Unit) {
    Box(Modifier.size(width.dp, 22.dp).clip(RoundedCornerShape(3.dp)).background(Brush.verticalGradient(listOf(Color(0xFF4A4A4E), Color(0xFF262628))))
        .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, style = TextStyle(fontSize = 10.sp, color = color, shadow = if (color != Color(0xFFDDDDDD)) Shadow(color, Offset.Zero, 10f) else null))
    }
}

@Composable
private fun HifiTape(st: FullState, on: Boolean) {
    val angle = spin(st.playing && on, -140f)
    Unit3(96, on) {
        for (x in listOf(12, 152)) Box(Modifier.at(x, 10, 132, 62).clip(RoundedCornerShape(4.dp)).background(Color(0xFF070707))
            .border(2.dp, Color(0xFF3A3A3D), RoundedCornerShape(4.dp)))
        Cassette(st.info(), angle, Modifier.at(18, 16, 120, 50), big = false)
        Text("%03d".format(if (on) (st.positionMs / 1000) % 1000 else 0), style = TextStyle(fontFamily = Mono, fontSize = 13.sp, letterSpacing = 2.sp, color = Color(0xFFDDDDDD)),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 12.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF111111)).padding(horizontal = 5.dp, vertical = 2.dp))
        Text("DOUBLE CASSETTE DECK · A / B", style = nameStyle(), modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 6.dp))
        Led(on, Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 8.dp))
    }
}

@Composable
private fun Speaker(level: Float, modifier: Modifier) {
    val pulse by animateFloatAsState(1f + 0.04f * level, tween(90), label = "woofer")
    Box(modifier.height(178.dp).clip(RoundedCornerShape(6.dp)).background(Brush.verticalGradient(listOf(Color(0xFF262628), Color(0xFF151517))))) {
        Canvas(Modifier.align(Alignment.TopCenter).padding(top = 14.dp).size(36.dp)) {
            drawCircle(Color(0xFF444444), size.width / 2, center)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFDDDDDD), Color(0xFF333333), Color(0xFF111111)), center, size.width / 2), size.width / 2 - 3.dp.toPx(), center)
        }
        Canvas(Modifier.align(Alignment.TopCenter).padding(top = 58.dp).size(106.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }) {
            val r = size.width / 2
            drawCircle(Color(0xFF2E2E30), r, center)
            drawCircle(Color(0xFF3A3A3C), r - 3.dp.toPx(), center)
            drawCircle(Color(0xFF161616), r * 0.74f, center)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF333333), Color(0xFF222222)), center, r * 0.68f), r * 0.68f, center)
            drawCircle(Color(0xFF202020), r * 0.24f, center)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF666666), Color(0xFF3A3A3A)), center - Offset(r * 0.04f, r * 0.04f), r * 0.14f), r * 0.13f, center)
        }
        Text("SILLON", style = nameStyle(Color(0xFF777777), 7f).copy(letterSpacing = 3.sp), modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp))
    }
}
