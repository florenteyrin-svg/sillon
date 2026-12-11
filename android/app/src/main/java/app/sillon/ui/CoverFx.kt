package app.sillon.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.sillon.data.Settings
import app.sillon.player.QueueTrack
import app.sillon.widget.SpectrumEngine
import coil3.compose.AsyncImage
import coil3.toBitmap
import coil3.request.allowHardware
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Covers that move: Apple Music's animated covers (looping silent videos) wherever a cover is big,
 * and for still covers an aura of their colours, a beat they breathe to, a slow zoom with a passing light,
 * a 3D tilt that follows the phone, and a bedside screen while the phone charges sideways.
 * Each one can be turned off in Réglages.
 */
object CoverFx {
    private var loaded = false
    /** Animated covers: "on", "wifi" (only on an unmetered network) or "off". */
    val video = mutableStateOf("on")
    val immersive = mutableStateOf(true)
    val aura = mutableStateOf(true)
    val breathe = mutableStateOf(true)
    val living = mutableStateOf(true)
    val tilt = mutableStateOf(true)
    val dock = mutableStateOf(true)

    private val flags get() = listOf("fxImmersive" to immersive, "fxAura" to aura, "fxBreathe" to breathe,
        "fxLiving" to living, "fxTilt" to tilt, "fxDock" to dock)

    fun load(s: Settings) {
        if (loaded) return
        loaded = true
        video.value = s.get("fxVideo", "on")
        flags.forEach { (k, st) -> st.value = s.get(k, "1") == "1" }
    }

    fun set(s: Settings, state: MutableState<Boolean>, on: Boolean) {
        state.value = on
        flags.firstOrNull { it.second === state }?.let { s.put(it.first, if (on) "1" else "0") }
    }

    fun setVideo(s: Settings, v: String) { video.value = v; s.put("fxVideo", v) }
    fun nextVideo(v: String) = when (v) { "on" -> "wifi"; "wifi" -> "off"; else -> "on" }
    fun videoLabel(v: String) = when (v) { "wifi" -> "en Wi-Fi seulement"; "off" -> "jamais"; else -> "toujours" }

    fun videoAllowed(context: Context): Boolean = when (video.value) {
        "off" -> false
        "wifi" -> runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        }.getOrDefault(false)
        else -> true
    }
}

/** Apple's animated covers of the albums seen, by Apple album id ("" when there is none). */
private val catalogVideos = HashMap<String, String>()

/**
 * The animated cover of the song's album, or null (turned off, or none). For a library song the address is
 * always given: the video simply never appears when the album has none.
 */
@Composable
fun rememberCoverVideo(t: QueueTrack?): String? {
    val ctx = LocalApp.current
    val context = LocalContext.current
    if (t == null || !CoverFx.videoAllowed(context)) return null
    if (!t.isCatalog) return remember(t.albumId, t.id) { ctx.api.animatedCoverUrl(t.albumId.takeIf { it.startsWith("al-") } ?: t.id) }
    if (t.albumId.isEmpty()) return null
    var video by remember(t.albumId) { mutableStateOf(catalogVideos[t.albumId]) }
    LaunchedEffect(t.albumId) {
        if (video == null) runCatching { ctx.api.catalogAlbum(t.albumId) }.onSuccess {
            val v = it?.animatedVideo.orEmpty()
            catalogVideos[t.albumId] = v
            video = v
        }
    }
    return video?.takeIf { it.isNotEmpty() }
}

/** The square video cropped to fill its box whatever its shape (full screen, a wide band). */
@Composable
fun CroppedVideo(url: String, modifier: Modifier = Modifier.fillMaxSize(), onReady: (Boolean) -> Unit = {}) {
    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val side = max(maxWidth.value, maxHeight.value).dp
        AnimatedCover(url, Modifier.requiredSize(side), onReady)
    }
}

// ------------------------------------------------------------------ colours of the cover

/** Three lively colours of the cover (left, right, bottom), for the aura. */
@Composable
fun rememberCoverPalette(url: String?): List<Color> {
    val context = LocalContext.current
    var colors by remember { mutableStateOf(listOf(Color(0xFF4A3A6A), Color(0xFF6A3A4A), Color(0xFF2A3A6A))) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val bmp = runCatching {
            coil3.SingletonImageLoader.get(context).execute(
                coil3.request.ImageRequest.Builder(context).data(url).size(64).allowHardware(false).build()).image?.toBitmap()
        }.getOrNull() ?: return@LaunchedEffect
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, 24, 24, true)
        fun avg(xs: IntRange, ys: IntRange): Color {
            var r = 0L; var g = 0L; var b = 0L; var n = 0
            for (y in ys) for (x in xs) { val p = small.getPixel(x, y); r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255; n++ }
            val hsv = FloatArray(3)
            android.graphics.Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), hsv)
            hsv[1] = (hsv[1] * 1.35f).coerceAtMost(0.9f)
            hsv[2] = hsv[2].coerceIn(0.35f, 0.75f)
            return Color(android.graphics.Color.HSVToColor(hsv))
        }
        colors = listOf(avg(0..7, 0..15), avg(16..23, 0..15), avg(0..23, 16..23))
    }
    return colors
}

/** The cover's colours drifting slowly, like coloured lights behind it. */
@Composable
fun AuraBackground(art: String?, modifier: Modifier = Modifier.fillMaxSize(), strength: Float = 0.7f) {
    val pal = rememberCoverPalette(art)
    val tr = rememberInfiniteTransition(label = "aura")
    val a by tr.animateFloat(0f, 1f, infiniteRepeatable(tween(7000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "a")
    val b by tr.animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b")
    val c by tr.animateFloat(0f, 1f, infiniteRepeatable(tween(8000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "c")
    Canvas(modifier) {
        fun blob(color: Color, x: Float, y: Float, r: Float) {
            val center = Offset(size.width * x, size.height * y)
            val radius = size.maxDimension * r
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = strength), color.copy(alpha = 0f)), center, radius), radius, center)
        }
        blob(pal[0], 0.15f + 0.45f * a, 0.35f + 0.25f * b, 0.55f)
        blob(pal[1], 0.85f - 0.5f * b, 0.55f + 0.2f * c, 0.5f)
        blob(pal[2], 0.3f + 0.4f * c, 0.85f - 0.2f * a, 0.5f)
    }
}

// ------------------------------------------------------------------ the beat

/** 0..1, follows the bass of the music playing (0 when paused, turned off, or without the microphone permission). */
@Composable
fun rememberBeat(enabled: Boolean, playing: Boolean): State<Float> {
    val context = LocalContext.current
    val v = remember { mutableFloatStateOf(0f) }
    DisposableEffect(enabled) {
        if (enabled) SpectrumEngine.wantBeat(context, true)
        onDispose { if (enabled) SpectrumEngine.wantBeat(context, false) }
    }
    LaunchedEffect(enabled, playing) {
        if (!enabled || !playing) { v.floatValue = 0f; return@LaunchedEffect }
        while (true) withFrameNanos {
            val target = SpectrumEngine.beat
            v.floatValue += (target - v.floatValue) * (if (target > v.floatValue) 0.45f else 0.1f)
        }
    }
    return v
}

// ------------------------------------------------------------------ the slow zoom and the passing light

/** A slow zoom wandering over the still cover (apply to the image itself, inside a clipped box). */
@Composable
fun Modifier.livingZoom(enabled: Boolean): Modifier {
    if (!enabled) return this
    val tr = rememberInfiniteTransition(label = "living")
    val p by tr.animateFloat(0f, 1f, infiniteRepeatable(tween(14000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "p")
    return this.graphicsLayer {
        val s = 1.06f + 0.16f * p
        scaleX = s; scaleY = s
        translationX = -size.width * 0.05f * p
        translationY = size.height * 0.04f * p
    }
}

/** A light that sweeps across the cover now and then; [shift] moves it with the phone's tilt. */
@Composable
fun Sheen(modifier: Modifier = Modifier.fillMaxSize(), shift: () -> Float = { 0f }) {
    val tr = rememberInfiniteTransition(label = "sheen")
    val x by tr.animateFloat(-1f, -1f, infiniteRepeatable(keyframes {
        durationMillis = 8000
        -1f at 0; -1f at 4500 using LinearEasing; 2f at 6500
    }), label = "x")
    Canvas(modifier) {
        val pos = (x + shift()) * size.width
        drawRect(Brush.linearGradient(
            0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.18f), 1f to Color.Transparent,
            start = Offset(pos - size.width * 0.35f, 0f), end = Offset(pos + size.width * 0.35f, size.height * 0.6f)))
    }
}

// ------------------------------------------------------------------ the 3D tilt

/**
 * How the phone moves (-0.5..0.5 on each side): the cover leans when the phone is turned, then settles back
 * flat when it is held still, whatever the angle it is held at.
 */
@Composable
fun rememberTilt(enabled: Boolean): State<Offset> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(Offset.Zero) }
    DisposableEffect(enabled) {
        val sm = if (enabled) context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager else null
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        var bx = Float.NaN; var by = 0f; var sx = 0f; var sy = 0f
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val x = e.values[0]; val y = e.values[1]
                if (bx.isNaN()) { bx = x; by = y }
                bx += (x - bx) * 0.012f; by += (y - by) * 0.012f
                sx += ((x - bx) - sx) * 0.25f; sy += ((y - by) - sy) * 0.25f
                state.value = Offset((sx / 6f).coerceIn(-0.5f, 0.5f), (sy / 6f).coerceIn(-0.5f, 0.5f))
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (sensor != null) sm?.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sm?.unregisterListener(l); state.value = Offset.Zero }
    }
    return state
}

/** The cover leaning with [tilt] and growing with [beat]. */
fun Modifier.coverMotion(tilt: State<Offset>, beat: State<Float>, maxAngle: Float = 22f): Modifier = this.graphicsLayer {
    val t = tilt.value
    rotationY = -t.x * maxAngle
    rotationX = -t.y * maxAngle
    cameraDistance = 14f * density
    val s = 1f + 0.035f * beat.value
    scaleX = s; scaleY = s
}

// ------------------------------------------------------------------ settings

@Composable
fun CoverFxDialog(settings: Settings, onClose: () -> Unit) {
    val video by CoverFx.video
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("OK") } },
        title = { Text("Pochettes animées") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.fillMaxWidth().clickable { CoverFx.setVideo(settings, CoverFx.nextVideo(video)) }.padding(vertical = 4.dp)) {
                    Text("Vidéo des pochettes : " + CoverFx.videoLabel(video), fontWeight = FontWeight.SemiBold)
                    Text("Les pochettes animées d'Apple Music (touche pour changer)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FxSwitch(settings, CoverFx.immersive, "Plein écran", "La vidéo remplit tout le lecteur d'origine")
                FxSwitch(settings, CoverFx.aura, "Aura de couleurs", "Les couleurs de la pochette flottent derrière")
                FxSwitch(settings, CoverFx.breathe, "Respiration au rythme", "La pochette bat avec la musique")
                FxSwitch(settings, CoverFx.living, "Pochette vivante", "Zoom lent et reflet sur les pochettes fixes")
                FxSwitch(settings, CoverFx.tilt, "Effet 3D", "La pochette s'incline quand le téléphone bouge")
                FxSwitch(settings, CoverFx.dock, "Mode chargeur", "En charge et à l'horizontale : pochette et heure en grand")
            }
        },
    )
}

@Composable
private fun FxSwitch(settings: Settings, state: MutableState<Boolean>, title: String, sub: String) {
    Row(Modifier.fillMaxWidth().clickable { CoverFx.set(settings, state, !state.value) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(state.value, { CoverFx.set(settings, state, it) })
    }
}

// ------------------------------------------------------------------ the bedside screen

/** Whether the phone is plugged in, followed live. */
@Composable
fun rememberCharging(): Boolean {
    val context = LocalContext.current
    var charging by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 }
        }
        val sticky = runCatching {
            ContextCompat.registerReceiver(context, r, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.getOrNull()
        sticky?.let { charging = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 }
        onDispose { runCatching { context.unregisterReceiver(r) } }
    }
    return charging
}

/**
 * Phone charging sideways: the cover big (animated when it can be), the time, the song, three buttons.
 * The screen stays on. A tap anywhere else goes back to the albums.
 */
@Composable
fun DockScreen(onLeave: () -> Unit) {
    val ctx = LocalApp.current
    val s by ctx.player.state.collectAsState()
    val t = s.current ?: return
    val art = artFor(ctx, t, 1000)
    val video = rememberCoverVideo(t)
    var videoOn by remember(video) { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000L * (60 - (System.currentTimeMillis() / 1000 % 60))) } }
    Box(Modifier.fillMaxSize().background(Color(0xFF0B0A0C)).clickable(onClick = onLeave)) {
        AuraBackground(art, strength = 0.45f)
        Row(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Box(Modifier.fillMaxHeight().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(Color(0xFF222222))) {
                if (art != null && !videoOn) AsyncImage(art, null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().livingZoom(CoverFx.living.value))
                if (video != null) AnimatedCover(video, Modifier.fillMaxSize()) { videoOn = it }
                if (!videoOn && CoverFx.living.value) Sheen()
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(SimpleDateFormat("HH:mm", Locale.FRENCH).format(now), color = Color.White,
                    style = androidx.compose.ui.text.TextStyle(fontFamily = Label, fontSize = 92.sp, lineHeight = 92.sp))
                Text(SimpleDateFormat("EEEE d MMMM", Locale.FRENCH).format(now).replaceFirstChar { it.uppercase() },
                    color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                Text(t.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.artist, color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    DockButton(Icons.Filled.SkipPrevious, "Précédent", 44) { ctx.player.previous() }
                    DockButton(if (s.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s.isPlaying) "Pause" else "Lecture", 56) { ctx.player.toggle() }
                    DockButton(Icons.Filled.SkipNext, "Suivant", 44) { ctx.player.next() }
                }
            }
        }
    }
}

@Composable
private fun DockButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, size: Int, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size((size * 0.55f).dp))
    }
}
