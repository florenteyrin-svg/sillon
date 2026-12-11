package app.sillon.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.sillon.data.Album
import app.sillon.data.formatDuration
import app.sillon.player.toQueueTrack
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** Landscape: "vinyl" (covers in perspective, the record sliding out) or "crate" (flipping through a record crate). */
object LandscapePrefs {
    private var state: MutableState<String>? = null
    fun style(ctx: AppContext): MutableState<String> =
        state ?: mutableStateOf(ctx.app.settings.landscapeStyle).also { state = it }
    fun set(ctx: AppContext, v: String) { ctx.app.settings.landscapeStyle = v; style(ctx).value = v }
}

private val Cream = Color(0xFFF3EAD8)
private val CreamDim = Color(0xFFCDB998)
private val Gold = Color(0xFFF2C14E)

/**
 * Phone turned sideways: the albums go by like records on a living-room cabinet. Swipe to browse, tap the
 * album in the middle for its songs, long press to play it.
 */
@Composable
fun LandscapeBrowser() {
    val ctx = LocalApp.current
    val style by LandscapePrefs.style(ctx)
    var sort by rememberSaveable { mutableStateOf("artist") }
    val all by cached("albums-all", ListSerializer(Album.serializer())) {
        val list = mutableListOf<Album>()
        var offset = 0
        while (true) {
            val page = ctx.api.albumList("alphabeticalByName", 500, offset)
            list += page
            if (page.size < 500) break
            offset += 500
        }
        list
    }
    val newest = if (sort == "recent") cached("albums-newest", ListSerializer(Album.serializer())) {
        val list = mutableListOf<Album>()
        var offset = 0
        while (offset < 3000) {
            val page = ctx.api.albumList("newest", 500, offset)
            list += page
            if (page.size < 500) break
            offset += 500
        }
        list
    }.value else null
    val albums = remember(all, newest, sort) {
        val a = all.orEmpty()
        when (sort) {
            "recent" -> newest.orEmpty()
            "year" -> a.sortedWith(compareByDescending<Album> { it.year }.thenBy { it.artist.lowercase() })
            "hires" -> a.filter { it.quality == "hires" || it.quality == "atmos" }.sortedWith(compareBy({ it.artist.lowercase() }, { it.year }))
            else -> a.sortedWith(compareBy({ it.artist.lowercase() }, { it.year }, { it.name.lowercase() }))
        }
    }
    val player by ctx.player.state.collectAsState()
    val playingAlbum = player.current?.albumId
    val pos = remember(sort) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }

    // Covers the portrait screens underneath: every touch stops here
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color(0xFF241912))
            .pointerInput(Unit) {
                // Being a touch target is enough to keep the screens underneath from getting the touch; consuming
                // here would cancel the swipe (the drag detector gives up when its move is consumed)
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            }
    ) {
        val h = maxHeight
        val cover = min(h * 0.42f, 210.dp)
        val stageTop = (h * 0.15f).coerceAtLeast(52.dp)
        val cabinetTop = stageTop + cover + 4.dp
        val density = LocalDensity.current
        val n = albums.size
        val stepPx = with(density) { (cover * 0.36f).toPx() }

        RetroRoom(with(density) { cabinetTop.toPx() })

        fun goTo(i: Int) = scope.launch {
            pos.animateTo(i.coerceIn(0, (n - 1).coerceAtLeast(0)).toFloat(), spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow))
        }

        // The browsing area: drag to move, with momentum, then settle on an album
        Box(
            Modifier.fillMaxSize().pointerInput(sort, n) {
                val tracker = VelocityTracker()
                var dragPos = pos.value
                detectHorizontalDragGestures(
                    onDragStart = { tracker.resetTracking(); dragPos = pos.value },
                    onDragEnd = {
                        val v = tracker.calculateVelocity().x
                        val ahead = (-v / stepPx * 0.3f).coerceIn(-40f, 40f)
                        goTo((dragPos + ahead).roundToInt())
                    },
                    onDragCancel = { goTo(pos.value.roundToInt()) },
                    onHorizontalDrag = { change, dx ->
                        tracker.addPosition(change.uptimeMillis, change.position)
                        dragPos = (dragPos - dx / stepPx).coerceIn(-0.4f, n - 0.6f)
                        val target = dragPos
                        scope.launch { pos.snapTo(target) }
                    },
                )
            }
        ) {
            if (all == null) {
                Text("Chargement…", color = CreamDim, modifier = Modifier.align(Alignment.Center))
            } else if (n == 0) {
                Text("Aucun album", color = CreamDim, modifier = Modifier.align(Alignment.Center))
            } else {
                val p = pos.value
                val center = p.roundToInt().coerceIn(0, n - 1)
                val range = (center - 8).coerceAtLeast(0)..(center + 8).coerceAtMost(n - 1)
                if (style == "crate") CrateFront(cover, stageTop)
                for (i in range) {
                    val a = albums[i]
                    val d = i - p
                    val onTap: () -> Unit = { if (i == center) openAlbum = a.id else { goTo(i) } }
                    if (style == "crate") CrateSleeve(a, d, cover, stageTop, onTap = { onTap() }, onLongPress = { playAlbum(ctx, a.id) })
                    else VinylItem(a, d, cover, stageTop, spinning = player.isPlaying && a.id == playingAlbum,
                        onTap = { onTap() }, onLongPress = { playAlbum(ctx, a.id) })
                }
                val a = albums[center]
                AlbumCaption(a, if (style == "crate") Modifier.zIndex(500f).statusBarsPadding().displayCutoutPadding().padding(start = 8.dp, top = 44.dp).widthIn(max = 300.dp)
                    else Modifier.zIndex(500f).fillMaxWidth().offset(y = cabinetTop + 10.dp), centered = style != "crate")
            }
        }

        // Top bar: count and sort
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().displayCutoutPadding().padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (n > 0) "ALBUMS · $n" else "ALBUMS", color = Cream.copy(alpha = 0.55f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            Spacer(Modifier.weight(1f))
            listOf("artist" to "Artiste", "recent" to "Ajout récent", "year" to "Année", "hires" to "Hi-Res").forEach { (k, label) ->
                val on = sort == k
                Text(label, color = if (on) Gold else CreamDim, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(20.dp))
                        .background(if (on) Gold.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.28f))
                        .clickable { sort = k }.padding(horizontal = 11.dp, vertical = 5.dp))
            }
        }

        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().displayCutoutPadding().padding(horizontal = 8.dp)) {
            MiniPlayer()
        }

        AnimatedVisibility(openAlbum != null, enter = fadeIn(tween(220)), exit = fadeOut(tween(180))) {
            openAlbum?.let { id -> AlbumPanel(id) { openAlbum = null } }
        }
        BackHandler(enabled = openAlbum != null) { openAlbum = null }
    }
}

private fun playAlbum(ctx: AppContext, id: String) {
    ctx.scope.launch {
        runCatching { ctx.api.album(id) }.onSuccess { a -> ctx.play(a.song.map { it.toQueueTrack() }) }
            .onFailure { ctx.toast.value = it.message ?: "Lecture impossible" }
    }
}

@Composable
private fun AlbumCaption(a: Album, modifier: Modifier, centered: Boolean) {
    Column(modifier, horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        Text(a.name, color = Cream, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start, modifier = Modifier.padding(horizontal = 24.dp))
        Text(listOfNotNull(a.artist, a.year.takeIf { it > 0 }?.toString()).joinToString(" · "), color = CreamDim, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp))
        QualityTag(a.quality, color = Cream, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
    }
}

// ---------------------------------------------------------------- Vinyl style

@Composable
private fun VinylItem(a: Album, d: Float, cover: Dp, stageTop: Dp, spinning: Boolean, onTap: () -> Unit, onLongPress: () -> Unit) {
    val ctx = LocalApp.current
    val ad = abs(d)
    val density = LocalDensity.current
    val coverPx = with(density) { cover.toPx() }
    val x = if (ad < 1f) d * coverPx * 1.0f else sign(d) * (coverPx * 1.0f + (ad - 1f) * coverPx * 0.36f)
    val url = ctx.api.coverUrl(a.id, 400)
    Box(
        Modifier.zIndex(100f - ad).fillMaxWidth().offset(y = stageTop),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            Modifier.size(cover).graphicsLayer {
                translationX = x
                rotationY = -d.coerceIn(-1f, 1f) * 62f
                val s = 1f - 0.12f * min(ad, 1f)
                scaleX = s; scaleY = s
                cameraDistance = 14f * this.density
            }
        ) {
            // The record slides out of the sleeve of the album in the middle (Sillon's logo)
            if (ad < 1f) {
                VinylDisc(url, cover * 0.94f, spinning, Modifier.align(Alignment.Center).graphicsLayer { translationX = (1f - ad) * coverPx * 0.5f })
            }
            Artwork(url, Modifier.fillMaxSize().shadow(14.dp, RoundedCornerShape(3.dp)).pointerInput(a.id) {
                detectTapGestures(onTap = { onTap() }, onLongPress = { onLongPress() })
            }, corner = 3.dp)
            // Reflection on the varnished cabinet
            Artwork(url, Modifier.fillMaxSize().offset(y = cover + 2.dp).graphicsLayer {
                scaleY = -1f; alpha = 0.22f; compositingStrategy = CompositingStrategy.Offscreen
            }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black), blendMode = BlendMode.DstIn)
            }, corner = 3.dp)
        }
    }
}

@Composable
private fun VinylDisc(labelUrl: String?, size: Dp, spinning: Boolean, modifier: Modifier) {
    val angle = if (spinning) {
        val t = rememberInfiniteTransition(label = "vinyl")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "angle").value
    } else 0f
    Box(modifier.size(size).shadow(12.dp, CircleShape).graphicsLayer { rotationZ = angle }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            drawCircle(Color(0xFF111113), r)
            var k = r * 0.36f
            while (k < r * 0.97f) {
                drawCircle(Color.White.copy(alpha = 0.035f), k, style = Stroke(width = 1f))
                k += r * 0.035f
            }
            drawCircle(Color.Black, r * 0.97f, style = Stroke(width = r * 0.03f))
            // Light on the grooves
            drawArc(Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.10f), Color.Transparent)),
                startAngle = -60f, sweepAngle = 50f, useCenter = true, topLeft = Offset.Zero, size = this.size)
            drawArc(Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.07f), Color.Transparent)),
                startAngle = 120f, sweepAngle = 50f, useCenter = true, topLeft = Offset.Zero, size = this.size)
        }
        Artwork(labelUrl, Modifier.size(size * 0.33f).clip(CircleShape), corner = size)
        Box(Modifier.size(size * 0.035f).clip(CircleShape).background(Color(0xFF1A1410)))
    }
}

// ---------------------------------------------------------------- Crate style

@Composable
private fun CrateSleeve(a: Album, d: Float, cover: Dp, stageTop: Dp, onTap: () -> Unit, onLongPress: () -> Unit) {
    val ctx = LocalApp.current
    val ad = abs(d)
    val density = LocalDensity.current
    val coverPx = with(density) { cover.toPx() }
    val lift = 1f - min(ad, 1f)
    Box(
        // The album picked comes up out of the crate, in front of its front panel
        Modifier.zIndex(if (ad < 0.5f) 300f else 100f - ad).fillMaxWidth().offset(y = stageTop),
        contentAlignment = Alignment.TopCenter,
    ) {
        Artwork(ctx.api.coverUrl(a.id, 400), Modifier.size(cover).graphicsLayer {
            translationX = d * coverPx * 0.42f
            translationY = coverPx * 0.42f - lift * coverPx * 0.5f
            rotationZ = d.coerceIn(-1f, 1f) * 7f
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
        }.shadow(if (ad < 0.5f) 16.dp else 6.dp, RoundedCornerShape(2.dp)).pointerInput(a.id) {
            detectTapGestures(onTap = { onTap() }, onLongPress = { onLongPress() })
        }, corner = 2.dp)
    }
}

@Composable
private fun CrateFront(cover: Dp, stageTop: Dp) {
    Box(Modifier.zIndex(200f).fillMaxWidth().offset(y = stageTop + cover * 0.95f), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.width(cover * 3.9f).height(cover * 0.7f).shadow(16.dp, RoundedCornerShape(4.dp)).clip(RoundedCornerShape(4.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF8A5D39), Color(0xFF6A4429))))
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Color(0xFFA3734A), size = Size(size.width, 5.dp.toPx()))
                var x = 0f
                while (x < size.width) { drawLine(Color.Black.copy(alpha = 0.14f), Offset(x, 0f), Offset(x, size.height), 1f); x += 9.dp.toPx() }
            }
            Text("S I L L O N", color = Color(0xFF1E120A).copy(alpha = 0.55f), fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                fontSize = 15.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        }
    }
}

// ---------------------------------------------------------------- Retro living room

@Composable
private fun RetroRoom(cabinetTopPx: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val top = cabinetTopPx.coerceAtMost(size.height)
        // Wood-panelled wall
        drawRect(Brush.verticalGradient(listOf(Color(0xFF3B2A1F), Color(0xFF2B1E16)), endY = top), size = Size(w, top))
        var x = 0f
        val plank = 58.dp.toPx()
        while (x < w) { drawRect(Color.Black.copy(alpha = 0.18f), Offset(x, 0f), Size(2f, top)); x += plank }
        // Striped wallpaper band at the top
        val band = top * 0.32f
        x = 0f
        var alt = false
        val stripe = 18.dp.toPx()
        while (x < w) { drawRect(if (alt) Color(0xFF4C311F) else Color(0xFF5A3B26), Offset(x, 0f), Size(stripe, band), alpha = 0.55f); x += stripe; alt = !alt }
        drawRect(Color(0xFF6B4A30), Offset(0f, band), Size(w, 3.dp.toPx()))
        // Warm lamp light
        val lamp = Offset(64.dp.toPx(), 58.dp.toPx())
        drawCircle(Brush.radialGradient(listOf(Color(0x66FFC478), Color.Transparent), lamp, w * 0.32f), w * 0.32f, lamp)
        drawLamp(lamp)
        drawShelf(Offset(w - 200.dp.toPx(), top * 0.45f))
        drawPlant(Offset(w - 46.dp.toPx(), top - 4.dp.toPx()))
        // Cabinet the records stand on
        drawRect(Brush.verticalGradient(listOf(Color(0xFF6A4429), Color(0xFF4E311E), Color(0xFF2E1D12)), startY = top, endY = size.height),
            Offset(0f, top), Size(w, size.height - top))
        drawRect(Color(0xFF8A5D39), Offset(0f, top), Size(w, 4.dp.toPx()))
        x = 0f
        while (x < w) { drawRect(Color.Black.copy(alpha = 0.07f), Offset(x, top), Size(1f, size.height - top)); x += 7.dp.toPx() }
    }
}

private fun DrawScope.drawLamp(at: Offset) {
    val sw = 70.dp.toPx(); val sh = 46.dp.toPx()
    drawRect(Color(0xFF2A1D13), Offset(at.x - 2.dp.toPx(), at.y), Size(4.dp.toPx(), size.height))
    val shade = Path().apply {
        moveTo(at.x - sw * 0.32f, at.y - sh * 0.6f); lineTo(at.x + sw * 0.32f, at.y - sh * 0.6f)
        lineTo(at.x + sw * 0.5f, at.y + sh * 0.4f); lineTo(at.x - sw * 0.5f, at.y + sh * 0.4f); close()
    }
    drawPath(shade, Brush.verticalGradient(listOf(Color(0xFFE9B56A), Color(0xFFC98A3C)), at.y - sh * 0.6f, at.y + sh * 0.4f))
}

private fun DrawScope.drawShelf(at: Offset) {
    val colors = listOf(0xFF4A2F5E, 0xFFD9B26A, 0xFF5B2E91, 0xFF9CC2A5, 0xFF7A1F2B, 0xFFD98E2B, 0xFF6B2A4E, 0xFF86B6D9, 0xFF2F3A2A, 0xFFD8B98A, 0xFF3D405B, 0xFFE07A5F, 0xFF1F4E5F)
    var x = at.x + 6.dp.toPx()
    colors.forEachIndexed { i, c ->
        val bw = (9 + i % 3).dp.toPx()
        val bh = (46 + (i * 37) % 30).dp.toPx()
        drawRect(Color(c).copy(alpha = 0.8f), Offset(x, at.y - bh), Size(bw - 1.5f, bh))
        x += bw
    }
    drawRect(Color(0xFF5C3D27), Offset(at.x, at.y), Size(x - at.x + 6.dp.toPx(), 6.dp.toPx()))
}

private fun DrawScope.drawPlant(base: Offset) {
    drawRect(Color(0xFF8C5A3C), Offset(base.x - 14.dp.toPx(), base.y - 22.dp.toPx()), Size(28.dp.toPx(), 22.dp.toPx()))
    listOf(Triple(0f, -52f, 20f), Triple(-14f, -38f, 15f), Triple(14f, -38f, 15f), Triple(-6f, -66f, 12f)).forEachIndexed { i, (dx, dy, r) ->
        drawCircle(if (i % 2 == 0) Color(0xFF4F6B3A) else Color(0xFF3E5A2E), r.dp.toPx(), Offset(base.x + dx.dp.toPx(), base.y + dy.dp.toPx()))
    }
}

// ---------------------------------------------------------------- Album songs

@Composable
private fun AlbumPanel(id: String, onClose: () -> Unit) {
    val ctx = LocalApp.current
    val album by cached("album-$id", Album.serializer()) { ctx.api.album(id) }
    val player by ctx.player.state.collectAsState()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(
        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onClose,
    )) {
        Row(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().displayCutoutPadding().padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            val a = album
            Column(Modifier.fillMaxHeight().width(240.dp), verticalArrangement = Arrangement.Center) {
                Artwork(ctx.api.coverUrl(id, 600), Modifier.size(170.dp).shadow(16.dp, RoundedCornerShape(4.dp)), corner = 4.dp)
                Spacer(Modifier.height(12.dp))
                if (a != null) {
                    Text(a.name, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(a.artist, a.year.takeIf { it > 0 }?.toString()).joinToString(" · "), color = CreamDim, fontSize = 13.sp, maxLines = 1)
                    QualityTag(a.quality, a.song.firstOrNull { it.quality == a.quality }?.let { qualityLabel(it) } ?: qualityLabel(a.quality),
                        color = Cream, modifier = Modifier.padding(top = 4.dp))
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { ctx.play(a.song.map { it.toQueueTrack() }) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Icon(Icons.Filled.PlayArrow, null); Text("Lecture")
                        }
                        FilledTonalButton(onClick = { ctx.play(a.song.map { it.toQueueTrack() }, shuffle = true) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Icon(Icons.Filled.Shuffle, null)
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(Color(0xE6161012))) {
                if (a == null) Text("Chargement…", color = CreamDim, modifier = Modifier.align(Alignment.Center))
                else MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(onSurface = Cream, onSurfaceVariant = CreamDim)) {
                    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                        itemsIndexed(a.song, key = { _, s -> s.id }) { i, s ->
                            TrackRow(s.title, if (s.artist != a.artist) s.artist else formatDuration(s.duration), null, s.quality.takeIf { it != a.quality },
                                number = s.track, playing = player.current?.id == s.id) { ctx.play(a.song.map { it.toQueueTrack() }, i) }
                        }
                    }
                }
            }
        }
    }
}
