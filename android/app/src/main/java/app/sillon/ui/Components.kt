package app.sillon.ui

import androidx.compose.foundation.background
import app.sillon.player.QueueTrack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.ui.unit.DpOffset
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.TextStyle
import java.util.Locale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun Artwork(url: String?, modifier: Modifier = Modifier, corner: Dp? = null) {
    // No corner given: the cover takes the look of the theme (shape, shadow, frame)
    val st = LocalStyle.current
    val shape = if (corner != null) RoundedCornerShape(corner) else st.cover
    var m = modifier
    if (corner == null) {
        if (st.coverShadow > 0.dp) m = m.shadow(st.coverShadow, shape, ambientColor = st.coverShadowColor, spotColor = st.coverShadowColor)
        st.coverHard?.let { c -> m = m.drawBehind { val o = 3.dp.toPx(); drawRect(c, androidx.compose.ui.geometry.Offset(o, o), size) } }
        st.coverRing?.let { c -> m = m.border(st.coverRingWidth, c, shape) }
    }
    Box(m.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (url != null) {
            var failed by remember(url) { mutableStateOf(false) }
            coil3.compose.AsyncImage(
                model = url, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(), onError = { failed = true }, onSuccess = { failed = false },
            )
            if (failed) NoteIcon()
        } else NoteIcon()
    }
}

@Composable
private fun NoteIcon() = Icon(Icons.Filled.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))

/**
 * Quality is no longer shown by a coloured title: titles stay in the normal colour and a small, discreet
 * line says the quality (Hi-Res, Lossless, Dolby Atmos, Standard for MP3/AAC).
 */
@Composable
fun qualityColor(quality: String?, normal: Color = MaterialTheme.colorScheme.onSurface): Color = normal

/** "Hi-Res · 24/96", "Lossless · CD", "Dolby Atmos", "Standard · AAC 256"; the detail only when it is known. */
fun qualityLabel(quality: String?, bitDepth: Int = 0, samplingRate: Int = 0, suffix: String = "", bitRate: Int = 0): String? {
    val khz = if (samplingRate > 0) (samplingRate / 1000.0).let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.1f".format(it) } else null
    return when (quality) {
        "hires" -> "Hi-Res" + (if (bitDepth > 0 && khz != null) " · $bitDepth/$khz" else "")
        "cd" -> "Lossless" + (if (bitDepth in 1..16) " · CD" else "")
        "atmos" -> "Dolby Atmos"
        "lossy" -> "Standard" + listOfNotNull(suffix.uppercase().takeIf { it.isNotEmpty() && it != "M4A" }
            ?: "AAC".takeIf { suffix.equals("m4a", true) }, bitRate.takeIf { it > 0 }?.toString()).joinToString(" ").let { if (it.isEmpty()) "" else " · $it" }
        else -> null
    }
}

/** Library order: artist A→Z, then that artist's albums A→Z (accents and case ignored). */
val albumOrder: Comparator<app.sillon.data.Album> = java.text.Collator.getInstance(Locale.FRENCH).apply { strength = java.text.Collator.PRIMARY }
    .let { c -> Comparator { a, b -> c.compare(a.artist, b.artist).takeIf { it != 0 } ?: c.compare(a.name, b.name) } }

fun qualityLabel(song: app.sillon.data.Song) = qualityLabel(song.quality, song.bitDepth, song.samplingRate, song.suffix, song.bitRate)

private fun qualityIcon(quality: String?) = when (quality) {
    "hires" -> Icons.Filled.GraphicEq
    "atmos" -> Icons.Filled.SurroundSound
    "lossy" -> Icons.Filled.SignalCellularAlt
    else -> Icons.Outlined.Album
}

/** The discreet quality line: thin icon + small spaced capitals, dimmed. */
@Composable
fun QualityTag(quality: String?, label: String? = qualityLabel(quality), color: Color = MaterialTheme.colorScheme.onSurfaceVariant, modifier: Modifier = Modifier) {
    val text = label ?: return
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(qualityIcon(quality), null, tint = color.copy(alpha = 0.7f), modifier = Modifier.size(12.dp))
        Text(text.uppercase(), color = color.copy(alpha = 0.75f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val st = LocalStyle.current
    val t = if (st.sectionUpper) text.uppercase(Locale.FRENCH) else text
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (st.sectionChip != null) {
            Box(Modifier.weight(1f)) {
                Text(t, style = MaterialTheme.typography.titleLarge, color = st.sectionChipText,
                    modifier = Modifier.background(st.sectionChip).padding(horizontal = 8.dp, vertical = 2.dp))
            }
        } else Text(t, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(if (st.sectionUpper) action.uppercase(Locale.FRENCH) else action, color = MaterialTheme.colorScheme.primary,
                style = LocalTextStyle.current.merge(TextStyle(fontFamily = st.row.fontFamily)),
                modifier = Modifier.clickable(onClick = onAction).padding(8.dp))
        }
    }
}

@Composable
fun AlbumTile(title: String, subtitle: String?, artUrl: String?, quality: String? = null, width: Dp? = null,
    onPlay: (() -> Unit)? = null, song: (() -> QueueTrack)? = null, onClick: () -> Unit) {
    QueueMenu(song) { press -> Column(
        (if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).then(press(onClick)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val st = LocalStyle.current
        Box {
            Artwork(artUrl, Modifier.fillMaxWidth().aspectRatio(1f))
            if (st.priceTag) PriceTag(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = 8.dp))
            // Plays it all without opening it; the finger has more room than the circle
            if (onPlay != null) Box(Modifier.align(Alignment.BottomEnd).size(48.dp).clip(CircleShape).clickable(onClick = onPlay), contentAlignment = Alignment.Center) {
                Box(Modifier.size(34.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.PlayArrow, "Lire $title", tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false), color = qualityColor(quality))
        }
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        QualityTag(quality)
    } }
}

/** Around a song: a tap does what it did, a long press asks where to put it in the queue. Not a song: only the tap. */
@Composable
private fun QueueMenu(song: (() -> QueueTrack)?, content: @Composable (press: (() -> Unit) -> Modifier) -> Unit) {
    if (song == null) { content { Modifier.clickable(onClick = it) }; return }
    val ctx = LocalApp.current
    var open by remember { mutableStateOf(false) }
    Box {
        content { Modifier.combinedClickable(onLongClickLabel = "File d'attente", onLongClick = { open = true }, onClick = it) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, offset = DpOffset(20.dp, 0.dp)) {
            DropdownMenuItem(text = { Text("Lire juste après") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null) },
                onClick = { open = false; ctx.player.enqueue(song(), next = true) })
            DropdownMenuItem(text = { Text("Ajouter à la fin de la file d'attente") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                onClick = { open = false; ctx.player.enqueue(song(), next = false) })
        }
    }
}

/** State of the small download arrow next to an Apple Music result. */
enum class DownloadState { None, Pending, InLibrary }

@Composable
fun TrackRow(
    title: String,
    subtitle: String,
    artUrl: String?,
    quality: String? = null,
    number: Int? = null,
    playing: Boolean = false,
    download: DownloadState? = null,
    onDownload: (() -> Unit)? = null,
    onPhone: Boolean = false,
    square: Boolean = false, // a square cover whatever the theme (beside round artists)
    song: (() -> QueueTrack)? = null, // a song: a long press offers the queue
    onClick: () -> Unit,
) {
    Column {
        QueueMenu(song) { press -> Row(
            Modifier.fillMaxWidth().then(press(onClick)).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (number != null) {
                Text(if (number > 0) number.toString() else "", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(24.dp), fontSize = 15.sp)
            } else {
                Artwork(artUrl, Modifier.size(48.dp), corner = if (square || LocalStyle.current.isClassic) 6.dp else null)
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = if (playing) MaterialTheme.colorScheme.primary else qualityColor(quality))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onPhone) Icon(Icons.Filled.PhoneAndroid, "Sur le téléphone", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    QualityTag(quality)
                }
            }
            when (download) {
                DownloadState.None -> IconButton(onClick = { onDownload?.invoke() }) {
                    // Apple Music: downloaded to the server (into the music library)
                    Icon(Icons.Outlined.Dns, "Télécharger sur le serveur", tint = MaterialTheme.colorScheme.primary)
                }
                DownloadState.Pending -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                }
                DownloadState.InLibrary -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.CheckCircle, "Dans ma bibliothèque", tint = Color(0xFF1F9D55))
                }
                null -> {}
            }
        } }
        HorizontalDivider(Modifier.padding(start = if (number != null) 56.dp else 80.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** An artist in a list: the photo in a circle, bigger than the covers, so that it is not taken for an album. */
@Composable
fun ArtistRow(name: String, subtitle: String, photoUrl: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            // Under the photo: seen while it loads, or when Apple Music has none
            Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(36.dp))
            if (photoUrl != null) coil3.compose.AsyncImage(photoUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
fun NavRow(title: String, onClick: () -> Unit) {
    val st = LocalStyle.current
    val card = st.rowCard
    val outer = if (card != null) Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp)).background(card) else Modifier
    Column(outer) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = if (card != null) 16.dp else 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Text(if (st.rowUpper) title.uppercase(Locale.FRENCH) else title,
                style = LocalTextStyle.current.merge(TextStyle(fontSize = 19.sp)).merge(st.row), modifier = Modifier.weight(1f))
            Text("›", fontSize = 22.sp, color = if (st.isClassic) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        }
        if (card == null) HorizontalDivider(Modifier.padding(start = 58.dp), thickness = st.dividerWidth,
            color = st.divider ?: MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun Message(text: String) {
    Box(Modifier.fillMaxWidth().height(160.dp).padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun Modifier.aspectRatioSquare(): Modifier = this.aspectRatio(1f)

@Composable
fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(
    interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
    indication = null, onClick = onClick,
)

/**
 * Phone in a circle: keeps these server songs on the phone, to play them without network.
 * Empty circle = not on the phone, ring turning = downloading, filled circle = on the phone (tap to remove).
 */
@Composable
fun OfflineButton(tracks: List<app.sillon.player.QueueTrack>, label: String, tint: Color = MaterialTheme.colorScheme.primary,
                  followId: String? = null) {
    val ctx = LocalApp.current
    val list = tracks.filter { !it.isCatalog }
    if (list.isEmpty()) return
    val onPhone = list.count { app.sillon.data.Offline.has(it.id) }
    val waiting = list.count { app.sillon.data.Offline.pending.containsKey(it.id) }
    val failedHere = list.count { app.sillon.data.Offline.failed.containsKey(it.id) }
    val all = onPhone == list.size
    // Progress counts the song downloading now byte by byte, so the ring moves even on a big Hi-Res file
    val cur = app.sillon.data.Offline.progress.value
    val fraction = (onPhone + (if (cur != null && list.any { it.id == cur.id }) cur.fraction else 0f)) / list.size
    var confirm by remember { mutableStateOf(false) }
    if (all && followId != null) androidx.compose.runtime.LaunchedEffect(followId) { app.sillon.data.Offline.follow(followId) }
    Box(Modifier.size(48.dp).clip(CircleShape).clickable {
        when {
            all -> confirm = true
            waiting > 0 -> ctx.nav.navigate("offline")
            else -> {
                // A playlist downloaded to the phone stays in step: its new songs come by themselves
                followId?.let { app.sillon.data.Offline.follow(it) }
                app.sillon.data.Offline.download(list)
                ctx.toast.value = (if (failedHere > 0) "Nouvel essai : " else "Téléchargement sur le téléphone : ") +
                    "${list.size - onPhone} titre(s). Suivi dans la notification."
            }
        }
    }, contentAlignment = Alignment.Center) {
        when {
            all -> Box(Modifier.size(34.dp).clip(CircleShape).background(tint), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PhoneAndroid, "$label : sur le téléphone", tint = if (tint.luminance() > 0.5f) Color.Black else Color.White, modifier = Modifier.size(20.dp))
            }
            waiting > 0 -> {
                CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(34.dp), color = tint, strokeWidth = 2.5.dp,
                    trackColor = tint.copy(alpha = 0.25f))
                Icon(Icons.Filled.PhoneAndroid, "Téléchargement…", tint = tint, modifier = Modifier.size(18.dp))
            }
            else -> Box(Modifier.size(34.dp).border(2.dp, if (failedHere > 0) Color(0xFFFF4D6D) else tint, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PhoneAndroid, "$label : télécharger sur le téléphone", tint = tint, modifier = Modifier.size(20.dp))
            }
        }
    }
    if (confirm) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Retirer du téléphone ?") },
        text = { Text("$label ne sera plus disponible sans réseau. Rien n'est supprimé du serveur.") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = {
            followId?.let { app.sillon.data.Offline.unfollow(it) }
            app.sillon.data.Offline.remove(list.map { it.id }); confirm = false
        }) { Text("Retirer") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text("Annuler") } },
    )
}
