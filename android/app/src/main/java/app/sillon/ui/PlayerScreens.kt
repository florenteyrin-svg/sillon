package app.sillon.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.border
import android.os.Build
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Cast
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import coil3.toBitmap
import coil3.request.allowHardware
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.sillon.data.formatDuration
import app.sillon.player.QueueTrack
import coil3.compose.AsyncImage

internal fun artFor(ctx: AppContext, t: QueueTrack, size: Int) =
    t.artwork ?: ctx.api.coverUrl(if (t.isCatalog || t.albumId.startsWith("al-")) t.albumId.ifEmpty { t.id } else t.id, size)

@Composable
fun MiniPlayer() {
    val ctx = LocalApp.current
    val s by ctx.player.state.collectAsState()
    val t = s.current ?: return
    val st = LocalStyle.current
    var box = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth().shadow(10.dp, st.miniShape)
        .clip(st.miniShape).background(st.mini ?: MaterialTheme.colorScheme.surfaceVariant)
    st.miniBorder?.let { box = box.border(1.5.dp, it, st.miniShape) }
    androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides (st.miniContent ?: MaterialTheme.colorScheme.onSurface)) {
    Row(
        box.clickable { ctx.showPlayer.value = true }.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Artwork(artFor(ctx, t, 150), Modifier.size(44.dp), corner = st.miniCover)
        Column(Modifier.weight(1f)) {
            Text(t.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = qualityColor(t.quality, LocalContentColor.current))
            Text(if (t.isCatalog) "${t.artist} · Apple Music" else t.artist, style = MaterialTheme.typography.bodyMedium,
                color = st.miniSub ?: MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.isBuffering && !s.isPlaying) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        IconButton(onClick = { ctx.player.toggle() }) {
            Icon(if (s.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s.isPlaying) "Pause" else "Lecture")
        }
        IconButton(onClick = { ctx.player.next() }) { Icon(Icons.Filled.SkipNext, "Suivant") }
    }
    }
}

@Composable
fun NowPlayingScreen(onClose: () -> Unit) {
    val ctx = LocalApp.current
    val s by ctx.player.state.collectAsState()
    val t = s.current
    var showQueue by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var showOutput by remember { mutableStateOf(false) }
    val art = t?.let { artFor(ctx, it, 1200) }
    val video = rememberCoverVideo(t)
    val skin by PlayerSkin.skin(ctx)
    // The "objet" player shows the lyrics in its own look; the hi-fi opens the usual lyrics screen
    val full = PlayerSkin.isFull(skin) && t != null && !showQueue && !(showLyrics && skin == "hifi")

    // Like Apple Music: the cover from the top of the screen down to the title, melting into a blurred copy
    // of itself behind the controls
    Box(Modifier.fillMaxSize().background(Color(0xFF1A1A1F))
        // The player covers the app: listening here is enough to keep touches on its empty parts from the list
        // underneath. They must not be consumed: a finger starting slowly would lose its scroll (the queue).
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
        if (full && t != null) {
            val st = FullState(t, art, s.isPlaying, s.positionMs, s.durationMs, s.index, s.queue.size, s.shuffle, s.repeatMode,
                t.id in ctx.favorites.value, !t.isCatalog, video)
            val actions = PlayerActions(
                close = onClose, toggle = { ctx.player.toggle() }, previous = { ctx.player.previous() }, next = { ctx.player.next() },
                seek = { ctx.player.seekTo((it * s.durationMs.coerceAtLeast(1)).toLong()) },
                shuffle = { ctx.player.setShuffle(!s.shuffle) }, repeat = { ctx.player.cycleRepeat() },
                favorite = { if (t.isCatalog) ctx.favoriteCatalog(t) else ctx.toggleFavorite(t.id) },
                lyrics = { showLyrics = !showLyrics; showQueue = false }, queue = { showQueue = true; showLyrics = false }, output = { showOutput = true },
            )
            if (skin == "hifi") HifiPlayer(st, actions) else ObjetPlayer(st, actions, lyrics = showLyrics)
        } else {
        // Like Apple Music: not a blurred photo but a smooth gradient in the cover's own colours, starting with
        // the colour of the cover's lower edge so the cover melts into it
        val (edge, deep) = coverColors(art)
        val top by androidx.compose.animation.animateColorAsState(edge, androidx.compose.animation.core.tween(600), label = "top")
        val bottom by androidx.compose.animation.animateColorAsState(deep, androidx.compose.animation.core.tween(600), label = "bottom")
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.42f to top, 1f to bottom)))
        // Retro player (Réglages): the song plays on a turntable, a CD player or a cassette, by its quality
        val retro = skin == "devices" && t != null && !showQueue && !showLyrics
        if (retro) Box(Modifier.fillMaxSize().background(RetroBackground))
        // The cover's colours drifting behind the controls
        if (!retro && CoverFx.aura.value) AuraBackground(art, Modifier.fillMaxSize(), strength = 0.55f)
        // Animated cover in full screen: the video behind everything, the controls on a dark fade
        val coverVideo = if (retro) null else video
        val immersive = CoverFx.immersive.value && coverVideo != null && !showQueue && !showLyrics
        var immersiveOn by remember(coverVideo) { mutableStateOf(false) }
        if (immersive && coverVideo != null) {
            CroppedVideo(coverVideo, Modifier.fillMaxSize()) { immersiveOn = it }
            if (immersiveOn) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.3f), 0.18f to Color.Transparent, 0.5f to Color.Transparent, 0.72f to Color.Black.copy(alpha = 0.7f), 1f to Color.Black.copy(alpha = 0.92f))))
        }
        val bigCover = immersive && immersiveOn
        val beat = rememberBeat(CoverFx.breathe.value && !bigCover && !retro, s.isPlaying)
        val tilt = rememberTilt(CoverFx.tilt.value && !bigCover && !retro && !showQueue && !showLyrics)

        Column(Modifier.fillMaxSize()) {
            if (retro && t != null) {
                RetroDeck(skin, RetroInfo(t, art, s.isPlaying, (s.positionMs.toFloat() / s.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f),
                    s.positionMs, s.index, s.queue.size),
                    Modifier.fillMaxWidth().weight(1f).statusBarsPadding().padding(start = 14.dp, end = 14.dp, top = 34.dp, bottom = 10.dp)
                        .pointerInput(Unit) {
                            var total = 0f
                            detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total > 220f) onClose() }) { c, dy -> total += dy; c.consume() }
                        })
            } else if (!showQueue && !showLyrics) Box(
                // The cover in its own square format, across the top
                Modifier.fillMaxWidth().aspectRatio(1f)
                    // Breathes with the bass and leans with the phone (Réglages > Pochettes animées)
                    .coverMotion(tilt, beat)
                    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        // A long, soft fade: no edge between the cover and the background
                        drawRect(
                            androidx.compose.ui.graphics.Brush.verticalGradient(0.62f to Color.Black, 0.85f to Color.Black.copy(alpha = 0.45f), 1f to Color.Transparent),
                            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                        )
                    }
                    // Swipe down on the cover closes the player, like Apple Music
                    .pointerInput(Unit) {
                        var total = 0f
                        detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total > 220f) onClose() }) { c, dy -> total += dy; c.consume() }
                    }
            ) {
                var squareOn by remember(coverVideo) { mutableStateOf(false) }
                val still = !bigCover && !squareOn
                if (art != null && !bigCover) AsyncImage(art, null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clipToBounds().livingZoom(CoverFx.living.value && still))
                // The animated cover in its square (when not in full screen); nothing appears when the album has none
                if (coverVideo != null && !immersive) AnimatedCover(coverVideo) { squareOn = it }
                // A light passing over the cover, which follows the phone's tilt
                if (!bigCover && (CoverFx.living.value && still || CoverFx.tilt.value)) Sheen(shift = { tilt.value.x * 1.2f })
                // The cover opens the album, like Apple Music
                if (t != null) Box(Modifier.fillMaxSize().clickableNoRipple { ctx.showAlbumOf(t) })
            }
            if (retro) Unit
            else if (!showQueue && !showLyrics) Spacer(Modifier.weight(1f))
            else Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp)) {
                Spacer(Modifier.statusBarsPadding().height(40.dp))
                if (t == null) Spacer(Modifier.weight(1f))
                else if (showLyrics) LyricsView(t.id, s.positionMs, s.isPlaying, Modifier.weight(1f))
                else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("À suivre", color = Color.White, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                        // Shuffle and repeat live with the queue, like Apple Music
                        IconButton(onClick = { ctx.player.setShuffle(!s.shuffle) }) {
                            Icon(Icons.Filled.Shuffle, "Aléatoire", tint = if (s.shuffle) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f))
                        }
                        IconButton(onClick = { ctx.player.cycleRepeat() }) {
                            Icon(if (s.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Répéter",
                                tint = if (s.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f))
                        }
                    }
                    QueueList(s.queue, s.index, Modifier.weight(1f))
                }
            }

            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp)) {
                if (t == null) { Message("Rien en lecture"); return@Column }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        // Title: the album; artist: the artist page. Nothing here changes the song playing.
                        Text(t.title, color = qualityColor(t.quality, Color.White), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickableNoRipple { ctx.showAlbumOf(t) })
                        Text(t.artist, color = Color.White.copy(alpha = 0.7f), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickableNoRipple { ctx.showArtistOf(t) })
                        QualityTag(t.quality, color = Color.White, modifier = Modifier.padding(top = 4.dp))
                    }
                    run {
                        // Apple Music song: the heart downloads its album, then puts it in Favoris
                        val fav = t.id in ctx.favorites.value
                        IconButton(onClick = { if (t.isCatalog) ctx.favoriteCatalog(t) else ctx.toggleFavorite(t.id) }) {
                            Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (fav) "Retirer des Favoris" else "Ajouter aux Favoris",
                                tint = if (fav) Color(0xFFFF4D6D) else Color.White, modifier = Modifier.size(26.dp))
                        }
                    }
                    SongMenu(t)
                }

                val dur = s.durationMs.coerceAtLeast(1)
                val pos = seeking ?: (s.positionMs.toFloat() / dur).coerceIn(0f, 1f)
                ThinBar(pos, onChange = { seeking = it }, onDone = { seeking?.let { ctx.player.seekTo((it * dur).toLong()) }; seeking = null },
                    modifier = Modifier.padding(top = 14.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(formatDuration((pos * dur / 1000).toInt()), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    if (s.remote != null) Text("Sur ${s.remote}", color = Color(0xFFD6BCFA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    else if (t.isCatalog) Text("Apple Music", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Text("-" + formatDuration(((dur - pos * dur) / 1000).toInt()), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                }

                Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    // Shuffle and repeat, on the main screen (red when on)
                    IconButton(onClick = { ctx.player.setShuffle(!s.shuffle) }) {
                        Icon(Icons.Filled.Shuffle, "Aléatoire", tint = if (s.shuffle) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f))
                    }
                    IconButton(onClick = { ctx.player.previous() }, modifier = Modifier.size(64.dp)) {
                        Icon(Icons.Filled.FastRewind, "Précédent", tint = Color.White, modifier = Modifier.size(46.dp))
                    }
                    Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
                        if (s.isBuffering && !s.isPlaying) CircularProgressIndicator(Modifier.size(80.dp), color = Color.White.copy(alpha = 0.5f), strokeWidth = 2.dp)
                        IconButton(onClick = { ctx.player.toggle() }, modifier = Modifier.size(80.dp)) {
                            Icon(if (s.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s.isPlaying) "Pause" else "Lecture",
                                tint = Color.White, modifier = Modifier.size(64.dp))
                        }
                    }
                    IconButton(onClick = { ctx.player.next() }, modifier = Modifier.size(64.dp)) {
                        Icon(Icons.Filled.FastForward, "Suivant", tint = Color.White, modifier = Modifier.size(46.dp))
                    }
                    IconButton(onClick = { ctx.player.cycleRepeat() }) {
                        Icon(if (s.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Répéter",
                            tint = if (s.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f))
                    }
                }

                // The phone's volume (Music Assistant speakers have their own, in the output sheet)
                if (s.remote == null) VolumeBar() else Spacer(Modifier.height(32.dp))

                // Lyrics, where it plays, queue: at the bottom like Apple Music
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconButton(onClick = { showLyrics = !showLyrics; showQueue = false }, enabled = !t.isCatalog) {
                        Icon(Icons.Filled.Lyrics, "Paroles", tint = when {
                            t.isCatalog -> Color.White.copy(alpha = 0.25f)
                            showLyrics -> MaterialTheme.colorScheme.primary
                            else -> Color.White.copy(alpha = 0.75f)
                        })
                    }
                    IconButton(onClick = { showOutput = true }) {
                        Icon(Icons.Filled.Cast, "Où écouter", tint = if (s.remote != null) Color(0xFFD6BCFA) else Color.White.copy(alpha = 0.75f))
                    }
                    IconButton(onClick = { showQueue = !showQueue; showLyrics = false }) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, "File d'attente", tint = if (showQueue) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.75f))
                    }
                }
            }
        }

        // A soft shade behind the status bar: the clock and battery stay readable on a light cover
        Box(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.5f), 0.6f to Color.Black.copy(alpha = 0.25f), 1f to Color.Transparent))
            .statusBarsPadding().height(36.dp))

        // The grab handle at the top, like Apple Music: a tap closes the player
        Box(Modifier.align(Alignment.TopCenter).statusBarsPadding().size(width = 96.dp, height = 28.dp).clickableNoRipple { onClose() },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = 40.dp, height = 5.dp).shadow(2.dp, RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.75f)))
        }
        }
        if (showOutput) OutputSheet { showOutput = false }
    }
}

/** The queue, opened at the song playing. Apart from the player, so that the passing time does not draw it again. */
@Composable
private fun QueueList(queue: List<QueueTrack>, index: Int, modifier: Modifier) {
    val ctx = LocalApp.current
    val list = androidx.compose.foundation.lazy.rememberLazyListState(index.coerceIn(0, (queue.size - 1).coerceAtLeast(0)))
    LazyColumn(modifier, state = list) {
        itemsIndexed(queue, contentType = { _, _ -> 0 }) { i, q ->
            Row(Modifier.fillMaxWidth().clickable { ctx.player.skipTo(i) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Artwork(artFor(ctx, q, 150), Modifier.size(44.dp), corner = 6.dp)
                Column(Modifier.weight(1f)) {
                    Text(q.title, color = if (i == index) MaterialTheme.colorScheme.primary else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(q.artist, color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/**
 * The two colours of the player's background, from the cover: its lower edge, and a deeper shade of the
 * whole picture for the bottom of the screen. Kept dark enough for white text.
 */
@Composable
private fun coverColors(url: String?): Pair<Color, Color> {
    val context = LocalContext.current
    var colors by remember { mutableStateOf(Color(0xFF2A2A30) to Color(0xFF141418)) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val bmp = runCatching {
            coil3.SingletonImageLoader.get(context).execute(
                coil3.request.ImageRequest.Builder(context).data(url).size(64).allowHardware(false).build()).image?.toBitmap()
        }.getOrNull() ?: return@LaunchedEffect
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, 32, 32, true)
        fun avg(rows: IntRange): Color {
            var r = 0L; var g = 0L; var b = 0L; var n = 0
            for (y in rows) for (x in 0 until 32) { val p = small.getPixel(x, y); r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255; n++ }
            return Color(r / n / 255f, g / n / 255f, b / n / 255f)
        }
        fun dim(c: Color, maxLum: Float): Color {
            var x = c
            while (x.luminance() > maxLum) x = Color(x.red * 0.88f, x.green * 0.88f, x.blue * 0.88f)
            return x
        }
        val edge = avg(27..31)
        val whole = avg(0..31)
        val deep = Color((whole.red + edge.red) / 2 * 0.6f, (whole.green + edge.green) / 2 * 0.6f, (whole.blue + edge.blue) / 2 * 0.6f)
        colors = dim(edge, 0.32f) to dim(deep, 0.12f)
    }
    return colors
}

/** The "…" of Apple Music: album and artist pages, play next, keep on the phone. */
@Composable
internal fun SongMenu(t: QueueTrack) {
    val ctx = LocalApp.current
    var open by remember { mutableStateOf(false) }
    var spectrumOf by remember { mutableStateOf<QueueTrack?>(null) } // stays on its song when the next one starts
    spectrumOf?.let { SpectrumDialog(it) { spectrumOf = null } }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreHoriz, "Plus", tint = Color.White, modifier = Modifier.size(28.dp)) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable fun entry(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) =
                androidx.compose.material3.DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = { open = false; action() })
            entry("Voir l'album", Icons.Filled.Album) { ctx.showAlbumOf(t) }
            if (!t.isCatalog) {
                entry("Voir l'artiste", Icons.Filled.Person) { ctx.showArtistOf(t) }
                entry("Album à la suite", Icons.AutoMirrored.Filled.QueueMusic) {
                    ctx.player.queueAfter("album") { ok -> ctx.toast.value = if (ok) "Album « ${t.album} » ajouté à la suite" else "Album introuvable sur le serveur" }
                }
                entry("Artiste à la suite (aléatoire)", Icons.Filled.Shuffle) {
                    ctx.player.queueAfter("artist") { ok -> ctx.toast.value = if (ok) "Titres de ${t.artist} ajoutés à la suite (aléatoire)" else "Artiste introuvable sur le serveur" }
                }
                entry("Voir son spectre", Icons.Filled.GraphicEq) { spectrumOf = t }
                if (app.sillon.data.Offline.has(t.id)) entry("Retirer du téléphone", Icons.Filled.PhoneAndroid) {
                    app.sillon.data.Offline.remove(listOf(t.id)); ctx.toast.value = "Retiré du téléphone"
                } else entry("Télécharger sur le téléphone", Icons.Filled.PhoneAndroid) {
                    app.sillon.data.Offline.download(listOf(t)); ctx.toast.value = "Téléchargement sur le téléphone. Suivi dans la notification."
                }
            }
        }
    }
}

/** Apple Music's thin bar: grows under the finger, a tap or a slide sets the value. */
@Composable
internal fun ThinBar(value: Float, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val change by androidx.compose.runtime.rememberUpdatedState(onChange)
    val done by androidx.compose.runtime.rememberUpdatedState(onDone)
    var active by remember { mutableStateOf(false) }
    val h by androidx.compose.animation.core.animateDpAsState(if (active) 12.dp else 6.dp, label = "bar")
    Box(modifier.fillMaxWidth().height(30.dp).pointerInput(Unit) {
        val w = size.width.toFloat().coerceAtLeast(1f)
        awaitEachGesture {
            val down = awaitFirstDown()
            active = true
            change((down.position.x / w).coerceIn(0f, 1f)); down.consume()
            while (true) {
                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) break
                change((c.position.x / w).coerceIn(0f, 1f)); c.consume()
            }
            active = false
            done()
        }
    }, contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.22f))) {
            Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White.copy(alpha = if (active) 1f else 0.75f)))
        }
    }
}

/** The phone's media volume, following the volume keys too. */
@Composable
private fun VolumeBar() {
    val context = LocalContext.current
    val am = remember { context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager }
    val stream = android.media.AudioManager.STREAM_MUSIC
    val max = remember { am.getStreamMaxVolume(stream).coerceAtLeast(1) }
    var vol by remember { mutableStateOf(am.getStreamVolume(stream).toFloat() / max) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) { vol = am.getStreamVolume(stream).toFloat() / max }
        }
        androidx.core.content.ContextCompat.registerReceiver(context, r, android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(r) } }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.AutoMirrored.Filled.VolumeMute, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(20.dp))
        ThinBar(dragging ?: vol, onChange = {
            dragging = it
            am.setStreamVolume(stream, kotlin.math.round(it * max).toInt(), 0)
        }, onDone = { dragging?.let { vol = kotlin.math.round(it * max) / max }; dragging = null }, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(20.dp))
    }
}

/**
 * Synced lyrics like Apple Music: the line being sung is bright and kept in view, the others dimmed;
 * a tap on a line goes to that moment. Lyrics without timing are shown as plain text.
 */
@Composable
internal fun LyricsView(songId: String, positionMs: Long, playing: Boolean, modifier: Modifier) {
    val ctx = LocalApp.current
    var lyrics by remember(songId) { mutableStateOf<app.sillon.data.Lyrics?>(null) }
    LaunchedEffect(songId) {
        lyrics = runCatching { ctx.api.lyrics(songId) }.getOrDefault(app.sillon.data.Lyrics())
    }
    // The player reports its position twice a second: in between, the time runs on here so lines change on the beat
    var now by remember { mutableStateOf(positionMs) }
    LaunchedEffect(positionMs, playing) {
        val base = positionMs
        val since = System.currentTimeMillis()
        now = base
        while (playing) {
            kotlinx.coroutines.delay(50)
            now = base + (System.currentTimeMillis() - since)
        }
    }
    val l = lyrics
    Box(modifier.fillMaxWidth()) {
        when {
            l == null -> {}
            l.line.isEmpty() -> Text("Pas de paroles pour ce titre", color = Color.White.copy(alpha = 0.7f),
                fontSize = 18.sp, modifier = Modifier.align(Alignment.Center))
            else -> {
                val synced = l.synced && l.line.any { it.start != null }
                val current = if (synced) l.line.indexOfLast { (it.start ?: Long.MAX_VALUE) <= now + 150 } else -1
                val list = androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(current) {
                    if (current >= 0) list.animateScrollToItem(maxOf(0, current - 2))
                }
                LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 24.dp)) {
                    itemsIndexed(l.line) { i, line ->
                        val active = !synced || i == current
                        Text(
                            line.value.ifEmpty { "♪" },
                            color = Color.White.copy(alpha = if (active) 1f else if (i < current) 0.35f else 0.5f),
                            fontSize = if (synced) 26.sp else 20.sp, fontWeight = FontWeight.Bold, lineHeight = if (synced) 32.sp else 28.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = if (synced) 10.dp else 4.dp)
                                .then(if (synced && line.start != null) Modifier.clickableNoRipple { ctx.player.seekTo(line.start) } else Modifier),
                        )
                    }
                }
            }
        }
    }
}

/** An album's still cover, with its animated cover playing over it when there is one (library or Apple Music). */
@Composable
fun AlbumCover(art: String?, animated: String?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp))) {
        Artwork(art, Modifier.fillMaxSize(), corner = 12.dp)
        if (animated != null) AnimatedCover(animated)
    }
}

@OptIn(UnstableApi::class)
@Composable
fun AnimatedCover(url: String, modifier: Modifier = Modifier.fillMaxSize(), onReady: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val ctx = LocalApp.current
    val exo = remember(url) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(ctx.api.http)))
            .build().apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = true
            }
    }
    var ready by remember(url) { mutableStateOf(false) }
    val report = androidx.compose.runtime.rememberUpdatedState(onReady)
    DisposableEffect(exo) {
        val l = object : Player.Listener {
            override fun onRenderedFirstFrame() { ready = true; report.value(true) }
        }
        exo.addListener(l)
        onDispose { exo.removeListener(l); exo.release(); report.value(false) }
    }
    // A TextureView (not a SurfaceView) so the video melts into the background like the still cover
    Box(modifier) {
        AndroidView(
            factory = { c -> android.view.TextureView(c).also { exo.setVideoTextureView(it) } },
            // Shown only once the first frame is drawn, so the still cover never flashes black
            modifier = Modifier.fillMaxSize().then(if (ready) Modifier else Modifier.width(0.dp)),
        )
    }
}
