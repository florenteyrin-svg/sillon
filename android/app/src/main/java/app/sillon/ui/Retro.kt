package app.sillon.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sillon.R
import app.sillon.player.QueueTrack
import coil3.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Full-screen player look: "original" (cover), "devices" (one machine per format), "hifi" (the stack). */
object PlayerSkin {
    private var state: MutableState<String>? = null
    fun skin(ctx: AppContext): MutableState<String> =
        state ?: mutableStateOf(ctx.app.settings.playerSkin).also { state = it }
    fun set(ctx: AppContext, v: String) { ctx.app.settings.playerSkin = v; skin(ctx).value = v }
    fun next(v: String) = when (v) { "original" -> "objet"; "objet" -> "devices"; "devices" -> "hifi"; else -> "original" }
    fun label(v: String) = when (v) { "objet" -> "objet"; "devices" -> "un appareil par format"; "hifi" -> "chaîne hi-fi"; else -> "d'origine" }
    /** These two take the whole screen (their own buttons); "devices" sits above the usual controls. */
    fun isFull(v: String) = v == "objet" || v == "hifi"
}

/** Which machine plays the song: Hi-Res the turntable, CD (and Atmos) the CD player, MP3/AAC the cassette. */
enum class Deck { VINYL, CD, TAPE, STREAM }

fun deckFor(t: QueueTrack): Deck = when {
    t.quality == "hires" -> Deck.VINYL
    t.quality == "cd" || t.quality == "atmos" -> Deck.CD
    t.isCatalog || t.quality.isEmpty() -> Deck.STREAM
    else -> Deck.TAPE
}

internal val Mono = FontFamily(Font(R.font.sillon_sharetechmono))
internal val Marker = FontFamily(Font(R.font.sillon_permanentmarker))
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
internal val Label = FontFamily(Font(R.font.sillon_oswald, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))))

class RetroInfo(
    val track: QueueTrack, val art: String?, val playing: Boolean, val progress: Float,
    val positionMs: Long, val index: Int, val count: Int, val video: String? = null,
)

/** Background of the player behind the machines: a dim living room. */
val RetroBackground = Brush.radialGradient(listOf(Color(0xFF2B2622), Color(0xFF0C0B0A)), radius = 1600f)

@Composable
fun RetroDeck(skin: String, info: RetroInfo, modifier: Modifier = Modifier) {
    val deck = deckFor(info.track)
    if (skin == "hifi") Stage(336.dp, 460.dp, modifier) { HifiStack(info, deck) }
    else Stage(340.dp, 420.dp, modifier) {
        when (deck) {
            Deck.VINYL -> Turntable(info)
            Deck.CD -> CdPlayer(info)
            Deck.TAPE, Deck.STREAM -> Walkman(info)
        }
    }
}

// ---------------------------------------------------------------- helpers

/** Draws in a fixed design size, scaled to fit the space given (the machines keep their proportions). */
@Composable
internal fun Stage(w: Dp, h: Dp, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val sc = min(maxWidth / w, maxHeight / h)
        Box(Modifier.requiredSize(w, h).graphicsLayer { scaleX = sc; scaleY = sc }, content = content)
    }
}

internal fun Modifier.at(x: Number, y: Number, w: Number, h: Number) =
    this.offset(x.toFloat().dp, y.toFloat().dp).size(w.toFloat().dp, h.toFloat().dp)

/** An angle that turns while playing and stops where it is on pause. */
@Composable
internal fun spin(playing: Boolean, degPerSec: Float): Float {
    var a by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing, degPerSec) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val n = withFrameNanos { it }
            a = (a + (n - last) / 1e9f * degPerSec) % 360f
            last = n
        }
    }
    return a
}

/** Seconds that run while playing (for the needles and the equalizer). */
@Composable
internal fun clockSeconds(playing: Boolean): Float {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) { val n = withFrameNanos { it }; t += (n - last) / 1e9f; last = n }
    }
    return t
}

/** Music-like level 0..1 (not measured from the sound: an animation). */
internal fun level(t: Float, seed: Float): Float =
    (0.55f + 0.25f * sin(t * 7.1f + seed) + 0.15f * sin(t * 13.3f + seed * 2.3f) + 0.08f * sin(t * 2.1f + seed)).coerceIn(0f, 1f)

internal fun fmt(ms: Long): String { val s = (ms / 1000).toInt(); return "%d:%02d".format(s / 60, s % 60) }

internal fun qualityText(t: QueueTrack) = when (t.quality) {
    "hires" -> "HI-RES AUDIO"; "cd" -> "LOSSLESS"; "atmos" -> "DOLBY ATMOS"; "lossy" -> "AAC / MP3"; else -> "APPLE MUSIC"
}

internal fun glowText(c: Color, size: Int, r: Float = 14f) = TextStyle(fontFamily = Mono, fontSize = size.sp, color = c, shadow = Shadow(c, Offset.Zero, r))

/** A record seen from above: grooves, a light sheen, the cover as the label; [angle] turns the label. */
@Composable
internal fun Record(art: String?, angle: Float, modifier: Modifier, video: String? = null) {
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2; val c = center
            drawCircle(Color(0xFF0E0E0E), r, c)
            var g = r * 0.38f; val step = 1.2.dp.toPx()
            while (g < r * 0.97f) { drawCircle(Color(0xFF1D1D1D), g, c, style = Stroke(0.6.dp.toPx())); g += step }
            drawCircle(Color(0xFF050505), r * 0.36f, c, style = Stroke(1.dp.toPx()))
            // The sheen stays still while the record turns, like a lamp reflecting on it
            drawCircle(Brush.sweepGradient(listOf(
                Color.Transparent, Color(0x22FFFFFF), Color.Transparent, Color.Transparent, Color.Transparent,
                Color(0x18FFFFFF), Color.Transparent, Color.Transparent), c), r, c)
        }
        Box(Modifier.fillMaxSize(0.36f).align(Alignment.Center).graphicsLayer { rotationZ = angle }.clip(CircleShape)
            .background(Color(0xFF7A2E2E))) {
            if (art != null) AsyncImage(art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            // The animated cover on the label, turning with the record
            if (video != null) AnimatedCover(video)
        }
        Box(Modifier.align(Alignment.Center).size(7.dp).clip(CircleShape).background(Color(0xFFDDDDDD)).border(1.5.dp, Color(0xFF555555), CircleShape))
    }
}

/** Tonearm angle (from straight down) that puts the needle at [r] from the record centre. */
internal fun armAngle(px: Float, py: Float, len: Float, cx: Float, cy: Float, r: Float): Float {
    var lo = 0f; var hi = 70f
    repeat(30) {
        val m = (lo + hi) / 2; val a = m * PI.toFloat() / 180f
        val d = hypot(px - len * sin(a) - cx, py + len * cos(a) - cy)
        if (d > r) lo = m else hi = m
    }
    return (lo + hi) / 2
}

internal fun DrawScope.tonearm(px: Float, py: Float, len: Float, angle: Float, width: Float) {
    rotate(angle, Offset(px, py)) {
        drawLine(Color(0xFF555555), Offset(px, py), Offset(px, py - len * 0.16f), width * 2.2f, StrokeCap.Round)
        drawLine(Color(0x55000000), Offset(px + width, py + width), Offset(px + width, py + len + width), width, StrokeCap.Round)
        drawLine(Brush.horizontalGradient(listOf(Color(0xFF8A8A8A), Color(0xFFF4F4F4), Color(0xFF8A8A8A)), px - width / 2, px + width / 2),
            Offset(px, py), Offset(px, py + len), width, StrokeCap.Round)
        drawRoundRect(Color(0xFF2A2A2A), Offset(px - width * 1.4f, py + len - width * 0.5f), Size(width * 2.8f, width * 4.4f), CornerRadius(width * 0.4f))
    }
    drawCircle(Brush.radialGradient(listOf(Color(0xFFEEEEEE), Color(0xFF777777)), Offset(px - width, py - width), width * 4f), width * 3.3f, Offset(px, py))
}

// ---------------------------------------------------------------- one machine per format

@Composable
internal fun BoxScope.Turntable(i: RetroInfo) {
    val angle = spin(i.playing, 200f) // 33⅓ turns a minute
    val pivotX = 287f; val pivotY = 65f; val len = 250f
    val target = if (i.playing) armAngle(pivotX, pivotY, len, 168f, 180f, 132f - 72f * i.progress) else 0f
    val arm by animateFloatAsState(target, tween(if (i.playing) 900 else 600), label = "arm")
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(Color(0xFF6B4325))) {
        Canvas(Modifier.fillMaxSize()) {
            var x = 0f; var k = 0
            while (x < size.width) {
                drawRect(listOf(Color(0xFF734A29), Color(0xFF5E3A20), Color(0xFF6F4628))[k % 3], Offset(x, 0f), Size(4.dp.toPx(), size.height))
                x += (5 + (k * 7) % 6).dp.toPx(); k++
            }
            drawRect(Brush.horizontalGradient(0f to Color(0x40000000), 0.08f to Color.Transparent, 0.92f to Color.Transparent, 1f to Color(0x4D000000)))
        }
        // Platter with its strobe dots, turning with the record
        Canvas(Modifier.at(18, 30, 300, 300)) {
            drawCircle(Color(0x99000000), size.width / 2, center + Offset(0f, 8.dp.toPx()))
            drawCircle(Color(0xFF888888), size.width / 2, center)
            drawCircle(Color(0xFFC9C9C9), size.width / 2 - 3.dp.toPx(), center)
            rotate(angle) {
                for (d in 0 until 90) rotate(d * 4f) {
                    drawRect(Color(0xFF9A9A9A), Offset(center.x - 1.dp.toPx(), 4.dp.toPx()), Size(2.dp.toPx(), 4.dp.toPx()))
                }
            }
        }
        Record(i.art, angle, Modifier.at(28, 40, 280, 280))
        Canvas(Modifier.fillMaxSize()) {
            val u = 1.dp.toPx()
            drawRoundRect(Brush.horizontalGradient(listOf(Color(0xFF333333), Color(0xFF777777), Color(0xFF333333)), (pivotX - 12) * u, (pivotX + 12) * u),
                Offset((pivotX - 12) * u, 20 * u), Size(24 * u, 32 * u), CornerRadius(5 * u))
            tonearm(pivotX * u, pivotY * u, len * u, arm, 9 * u)
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = 26.dp, bottom = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpeedKey("33", true); SpeedKey("45", false)
        }
        Text(qualityText(i.track), style = glowText(Color(0xFFFFB347), 13, 12f), modifier = Modifier.align(Alignment.BottomEnd)
            .padding(end = 24.dp, bottom = 20.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF1A0F08)).padding(horizontal = 9.dp, vertical = 4.dp))
    }
}

@Composable
internal fun SpeedKey(t: String, on: Boolean) {
    Text(t, style = TextStyle(fontFamily = Label, fontSize = 11.sp, letterSpacing = 1.5.sp, color = if (on) Color(0xFF2A1B10) else Color(0xFFF1E3C8)),
        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(if (on) Color(0xFFE0A04A) else Color(0xFF2A1B10)).padding(horizontal = 9.dp, vertical = 4.dp))
}

@Composable
internal fun BoxScope.CdPlayer(i: RetroInfo) {
    val angle = spin(i.playing, 320f)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp))
        .background(Brush.linearGradient(0f to Color(0xFFE7E8EA), 0.45f to Color(0xFFB9BCC1), 0.6f to Color(0xFFD5D7DA), 1f to Color(0xFFA7AAB0)))) {
        Canvas(Modifier.fillMaxSize()) {
            var y = 0f; val st = 3.dp.toPx()
            while (y < size.height) { drawRect(Color(0x1FFFFFFF), Offset(0f, y), Size(size.width, 1f)); y += st }
        }
        // Lid with its window
        Canvas(Modifier.at(35, 22, 270, 270)) {
            val r = size.width / 2
            drawCircle(Color(0xFF9A9DA3), r, center)
            drawCircle(Color(0xFF555555), r - 6.dp.toPx(), center)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF3A3D44), Color(0xFF1D1F23)), center, r), r - 8.dp.toPx(), center)
        }
        // The disc: rainbow sheen and the cover printed on it, turning
        Canvas(Modifier.at(57, 44, 226, 226)) {
            val r = size.width / 2
            rotate(angle) {
                drawCircle(Brush.sweepGradient(listOf(
                    Color(0xFFD9DDE2), Color(0xFFF5C8E8), Color(0xFFC6E9FF), Color(0xFFE8F7C3), Color(0xFFFFE2B8), Color(0xFFD9DDE2),
                    Color(0xFFBFC4CA), Color(0xFFF0D2F6), Color(0xFFC3ECFF), Color(0xFFEEF6CE), Color(0xFFD9DDE2)), center), r, center)
            }
            drawCircle(Color(0xFF888888), r, center, style = Stroke(1f))
        }
        Box(Modifier.at(95, 82, 150, 150).graphicsLayer { rotationZ = angle }.clip(CircleShape).background(Color(0xFF444444))) {
            if (i.art != null) AsyncImage(i.art, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Canvas(Modifier.at(35, 22, 270, 270)) {
            drawCircle(Color(0xFFCFD3D8), 22.dp.toPx(), center)
            drawCircle(Color(0xFF1D1F23), 15.dp.toPx(), center)
            drawCircle(Color(0xFFAAAAAA), 15.dp.toPx(), center, style = Stroke(3.dp.toPx()))
            drawCircle(Brush.linearGradient(0f to Color(0x47FFFFFF), 0.4f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color(0x14FFFFFF)),
                size.width / 2 - 8.dp.toPx(), center)
        }
        Vfd(i, Modifier.align(Alignment.BottomCenter).padding(start = 24.dp, end = 24.dp, bottom = 22.dp).fillMaxWidth().size(width = 0.dp, height = 68.dp), 34)
    }
}

@Composable
internal fun Vfd(i: RetroInfo, modifier: Modifier, big: Int, on: Boolean = true) {
    val c = Color(0xFF7DFCD6)
    Row(modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B1512)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (!on) { Text("--  -:--", style = TextStyle(fontFamily = Mono, fontSize = big.sp, color = Color(0xFF1F2A27))); return@Row }
        Text("%02d  %s".format(i.index + 1, fmt(i.positionMs)), style = glowText(c, big), maxLines = 1, modifier = Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            val small = glowText(c, (big / 3.2f).toInt().coerceAtLeast(7), 8f)
            Text("TRACK %02d/%02d".format(i.index + 1, i.count), style = small)
            Text(qualityText(i.track), style = small)
            Text(if (i.playing) "▶ PLAY" else "‖ PAUSE", style = small)
        }
    }
}

@Composable
internal fun BoxScope.Walkman(i: RetroInfo) {
    val angle = spin(i.playing, -140f) // the reels turn anticlockwise, like a real cassette playing
    val t = clockSeconds(i.playing)
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(listOf(Color(0xFF3B3A38), Color(0xFF262524))))) {
        Text("SILLON  ·  STEREO CASSETTE PLAYER", style = TextStyle(fontFamily = Label, fontSize = 10.sp, letterSpacing = 3.sp, color = Color(0xFFB9B1A2)),
            modifier = Modifier.offset(22.dp, 12.dp))
        Box(Modifier.at(18, 38, 304, 250).clip(RoundedCornerShape(10.dp)).background(Color(0xFF0F0E0D)).border(2.dp, Color(0xFF555555), RoundedCornerShape(10.dp)))
        Cassette(i, angle, Modifier.at(32, 54, 276, 218), big = true)
        Text("%03d".format((i.positionMs / 1000) % 1000), style = TextStyle(fontFamily = Mono, fontSize = 18.sp, letterSpacing = 3.sp, color = Color(0xFFEEEEEE)),
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 26.dp, bottom = 30.dp).clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF111111)).padding(horizontal = 8.dp, vertical = 4.dp))
        VuMeter(if (i.playing) level(t, 1f) else 0f, Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 24.dp).size(150.dp, 52.dp))
    }
}

/** A cassette: J-card written in felt pen, rainbow stripe, the window with the two reels. */
@Composable
internal fun Cassette(i: RetroInfo, angle: Float, modifier: Modifier, big: Boolean) {
    Box(modifier.clip(RoundedCornerShape(if (big) 8.dp else 3.dp)).background(Brush.verticalGradient(listOf(Color(0xFFECE5D6), Color(0xFFD8CFBC))))) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth.value; val h = maxHeight.value
            if (big) {
                Box(Modifier.at(12, 10, w - 24, 40).clip(RoundedCornerShape(3.dp)).background(Color(0xFFFFFAF0))) {
                    Canvas(Modifier.fillMaxSize()) {
                        var y = 13.dp.toPx(); while (y < size.height) { drawRect(Color(0xFF9FC3E6), Offset(0f, y), Size(size.width, 1.dp.toPx())); y += 14.dp.toPx() }
                    }
                    Text("${i.track.title} – ${i.track.artist}", style = TextStyle(fontFamily = Marker, fontSize = 19.sp, color = Color(0xFF1D3C8F)),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
                }
            }
            Canvas(Modifier.at(w * 0.04f, if (big) 52 else h * 0.06f, w * 0.92f, if (big) 16 else h * 0.09f)) {
                listOf(0xFFF6A21A, 0xFFEF6A1F, 0xFFD9352B, 0xFF8F2A5C).forEachIndexed { k, c ->
                    drawRect(Color(c), Offset(size.width / 4 * k, 0f), Size(size.width / 4 + 1, size.height))
                }
            }
            val ww = w * 0.8f; val wh = if (big) 84f else h * 0.45f; val wx = (w - ww) / 2; val wy = if (big) 78f else h * 0.24f
            Canvas(Modifier.at(wx, wy, ww, wh)) {
                val u = size.height / 84f
                val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, CornerRadius(size.height / 2))) }
                clipPath(path) {
                    drawRect(Color(0xE6281E19))
                    val lc = Offset(size.width * 0.22f, size.height / 2); val rc = Offset(size.width * 0.78f, size.height / 2)
                    // The tape goes from the left reel to the right one as the song plays
                    drawCircle(Color(0xFF5A3A24), (46f - 24f * i.progress) * u, lc)
                    drawCircle(Color(0xFF5A3A24), (22f + 24f * i.progress) * u, rc)
                    for (c in listOf(lc, rc)) {
                        drawCircle(Color(0xFFF4F1EA), 20f * u, c)
                        rotate(angle, c) { for (k in 0 until 6) rotate(k * 60f, c) { drawRect(Color(0xFFBDB6A8), Offset(c.x - 2f * u, c.y - 19f * u), Size(4f * u, 8f * u)) } }
                        drawCircle(Color(0xFF2A2420), 8f * u, c)
                    }
                }
                drawPath(path, Color(0xFF9B927F), style = Stroke(3f * u))
            }
            if (big) {
                Text("A", style = TextStyle(fontFamily = Label, fontSize = 18.sp, color = Color(0xFF5D4630)), modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 8.dp))
                Text("TYPE I · NORMAL · 90", style = TextStyle(fontFamily = Label, fontSize = 10.sp, letterSpacing = 2.sp, color = Color(0xFF7B6D60)),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 10.dp))
            }
        }
    }
}

@Composable
internal fun VuMeter(level: Float, modifier: Modifier, on: Boolean = true) {
    val needle by animateFloatAsState(-38f + 64f * level, tween(120), label = "vu")
    Canvas(modifier.clip(RoundedCornerShape(5.dp)).background(Color(0xFF2A2620))) {
        val pad = 3.dp.toPx()
        drawRoundRect(if (on) Brush.verticalGradient(listOf(Color(0xFFFFE7A8), Color(0xFFF0C96A))) else Brush.verticalGradient(listOf(Color(0xFF5D5442), Color(0xFF4A4335))),
            Offset(pad, pad), Size(size.width - 2 * pad, size.height - 2 * pad), CornerRadius(2.dp.toPx()))
        val pivot = Offset(size.width / 2, size.height * 1.15f); val r = size.height * 0.95f
        drawArc(Color(0xFF3A2A10), -130f, 80f, false, Offset(pivot.x - r, pivot.y - r), Size(2 * r, 2 * r), style = Stroke(1.5.dp.toPx()))
        drawArc(Color(0xFFC8202F), -68f, 18f, false, Offset(pivot.x - r, pivot.y - r), Size(2 * r, 2 * r), style = Stroke(3.dp.toPx()))
        rotate(needle, pivot) { drawLine(Color(0xFF1A1A1A), pivot, Offset(pivot.x, pivot.y - r * 1.05f), 1.6.dp.toPx()) }
    }
}

// ---------------------------------------------------------------- the hi-fi stack

@Composable
internal fun BoxScope.HifiStack(i: RetroInfo, deck: Deck) {
    val t = clockSeconds(i.playing)
    val vinylAngle = spin(i.playing && deck == Deck.VINYL, 200f)
    val reelAngle = spin(i.playing && deck == Deck.TAPE, -140f)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        // Turntable
        HifiUnit(128, deck == Deck.VINYL, "SILLON · PL-24 TURNTABLE · HI-RES", Color(0xFF2E1F14), Color(0xFF24170E)) {
            Canvas(Modifier.fillMaxSize()) {
                var x = 0f; while (x < size.width) { drawRect(Color(0x1F000000), Offset(x, 0f), Size(2.dp.toPx(), size.height)); x += 9.dp.toPx() }
            }
            Canvas(Modifier.at(38, 14, 204, 92)) {
                drawOval(Color(0xFF6D6D6D), Offset(0f, 6.dp.toPx()), Size(size.width, size.height - 6.dp.toPx()))
                drawOval(Color(0xFFBDBDBD), Offset.Zero, Size(size.width, size.height - 6.dp.toPx()))
            }
            Box(Modifier.at(46, 16, 188, 80)) {
                Box(Modifier.requiredSize(188.dp).align(Alignment.Center).graphicsLayer { scaleY = 80f / 188f }) {
                    Record(i.art, vinylAngle, Modifier.fillMaxSize())
                }
            }
            val arm by animateFloatAsState(if (deck == Deck.VINYL && i.playing) 34f + 8f * i.progress else 6f, tween(800), label = "arm2")
            Canvas(Modifier.fillMaxSize()) { val u = 1.dp.toPx(); tonearm(258 * u, 22 * u, 80 * u, arm, 4.5f * u) }
            Column(Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SpeedKey("33", deck == Deck.VINYL); SpeedKey("45", false)
            }
            Box(Modifier.fillMaxSize().padding(2.dp).border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(4.dp))
                .background(Brush.linearGradient(0f to Color(0x1AFFFFFF), 0.4f to Color(0x05FFFFFF), 1f to Color(0x0FFFFFFF))))
        }
        // Amplifier: always on, its source follows the format
        HifiUnit(92, true, "STEREO AMPLIFIER · A-90", Color(0xFFCFD0D3), Color(0xFF9FA2A7), dark = false) {
            VuMeter(if (i.playing) level(t, 0.3f) else 0f, Modifier.at(12, 10, 84, 52))
            VuMeter(if (i.playing) level(t, 2.1f) else 0f, Modifier.at(104, 10, 84, 52))
            val src = when (deck) { Deck.VINYL -> "PHONO"; Deck.CD -> if (i.track.quality == "atmos") "ATMOS" else "CD"; Deck.TAPE -> "TAPE"; Deck.STREAM -> "STREAM" }
            Column(Modifier.offset(200.dp, 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf("PHONO", if (src == "ATMOS") "ATMOS" else "CD", "TAPE", "STREAM").forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(if (s == src) Color(0xFFFF7A1A) else Color(0xFF555555)))
                        Text("  $s", style = TextStyle(fontFamily = Label, fontSize = 8.sp, letterSpacing = 1.2.sp, color = if (s == src) Color(0xFF111111) else Color(0xFF555555)))
                    }
                }
            }
            Canvas(Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp).size(50.dp)) {
                drawCircle(Color(0xFF7A7D83), size.width / 2 + 3.dp.toPx(), center)
                drawCircle(Brush.radialGradient(listOf(Color(0xFFF6F6F6), Color(0xFF8D9096)), Offset(size.width * 0.4f, size.height * 0.35f), size.width * 0.7f), size.width / 2, center)
                rotate(40f) { drawLine(Color(0xFFFF7A1A), Offset(center.x, 5.dp.toPx()), Offset(center.x, 15.dp.toPx()), 3.dp.toPx()) }
            }
        }
        // Graphic equalizer
        HifiUnit(52, true, "GRAPHIC EQUALIZER", Color(0xFF2C2C2E), Color(0xFF1B1B1D)) {
            Canvas(Modifier.at(10, 7, 316, 32).clip(RoundedCornerShape(3.dp)).background(Color(0xFF06100D))) {
                val n = 16; val gap = 3.dp.toPx(); val bw = (size.width - 12.dp.toPx() - gap * (n - 1)) / n
                for (k in 0 until n) {
                    val lv = if (i.playing) (0.25f + 0.7f * abs(sin(t * (1.7f + k * 0.37f) + k * 1.3f)) * (1f - k / 40f)) else 0.06f
                    val h = (size.height - 6.dp.toPx()) * lv
                    val x = 6.dp.toPx() + k * (bw + gap); val bottom = size.height - 3.dp.toPx()
                    drawRect(Brush.verticalGradient(0f to Color(0xFFFF4D4D), 0.18f to Color(0xFFFFD23F), 0.4f to Color(0xFF2EE6A6), 1f to Color(0xFF2EE6A6),
                        startY = 3.dp.toPx(), endY = bottom), Offset(x, bottom - h), Size(bw, h))
                }
            }
        }
        // CD player
        HifiUnit(70, deck == Deck.CD, "CD PLAYER · CD-16", Color(0xFFCFD0D3), Color(0xFFA5A8AD), dark = false) {
            Box(Modifier.at(12, 12, 150, 14).clip(RoundedCornerShape(2.dp)).background(Brush.verticalGradient(listOf(Color(0xFF222222), Color(0xFF444444)))))
            Text("COMPACT DISC DIGITAL AUDIO", style = TextStyle(fontFamily = Label, fontSize = 6.5.sp, letterSpacing = 1.4.sp, color = Color(0xFF555555)),
                modifier = Modifier.offset(12.dp, 30.dp))
            Vfd(i, Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 12.dp).size(156.dp, 38.dp), 19, on = deck == Deck.CD)
        }
        // Double cassette deck
        HifiUnit(96, deck == Deck.TAPE, "DOUBLE CASSETTE DECK", Color(0xFF2C2C2E), Color(0xFF1B1B1D), nameRight = true) {
            Box(Modifier.at(12, 8, 120, 66).clip(RoundedCornerShape(4.dp)).background(Color(0xFF0B0B0B)).border(2.dp, Color(0xFF444444), RoundedCornerShape(4.dp)))
            Cassette(i, reelAngle, Modifier.at(18, 14, 108, 54), big = false)
            Box(Modifier.at(140, 8, 120, 66).clip(RoundedCornerShape(4.dp)).background(Color(0xFF0B0B0B)).border(2.dp, Color(0xFF444444), RoundedCornerShape(4.dp)))
            Text(if (deck == Deck.TAPE && i.playing) "▶ A" else "A", style = TextStyle(fontFamily = Label, fontSize = 8.sp, letterSpacing = 1.5.sp,
                color = if (deck == Deck.TAPE) Color(0xFFFFB347) else Color(0xFF666666), shadow = if (deck == Deck.TAPE) Shadow(Color(0xFFFF9A1F), Offset.Zero, 10f) else null),
                modifier = Modifier.offset(16.dp, 78.dp))
            Text("%03d".format(if (deck == Deck.TAPE) (i.positionMs / 1000) % 1000 else 0), style = TextStyle(fontFamily = Mono, fontSize = 13.sp, letterSpacing = 2.sp, color = Color(0xFFDDDDDD)),
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 12.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF111111)).padding(horizontal = 5.dp, vertical = 2.dp))
        }
    }
}

/** One element of the stack; when it is not the one playing it stays dark with its power light off. */
@Composable
internal fun HifiUnit(height: Int, on: Boolean, name: String, top: Color, bottom: Color, dark: Boolean = true, nameRight: Boolean = false,
                     content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().size(width = 0.dp, height = height.dp).clip(RoundedCornerShape(5.dp))
        .background(Brush.verticalGradient(listOf(top, bottom)))) {
        if (!dark) Canvas(Modifier.fillMaxSize()) {
            var x = 0f; while (x < size.width) { drawRect(Color(0x24FFFFFF), Offset(x, 0f), Size(1f, size.height)); x += 3.dp.toPx() }
        }
        content()
        val style = TextStyle(fontFamily = Label, fontSize = 7.5.sp, letterSpacing = 2.sp, color = if (dark) Color(0xFF8B8B8F) else Color(0xFF444444))
        Text(name, style = style, modifier = Modifier.align(if (nameRight) Alignment.BottomEnd else Alignment.BottomStart)
            .padding(start = 10.dp, end = if (nameRight) 22.dp else 0.dp, bottom = 4.dp))
        if (!on) Box(Modifier.fillMaxSize().background(Color(0x99000000)))
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 9.dp, bottom = 6.dp).size(5.dp).clip(CircleShape)
            .background(if (on) Color(0xFFFF3B3B) else Color(0xFF3A1010)))
    }
}
