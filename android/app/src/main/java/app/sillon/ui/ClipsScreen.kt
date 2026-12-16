package app.sillon.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sillon.data.AppleClip
import app.sillon.data.AppleClipArtist
import app.sillon.data.ClipJob
import app.sillon.data.LocalClip
import app.sillon.data.SillonApi
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private val loose = Json { ignoreUnknownKeys = true; coerceInputValues = true }

/** The clips in Mes Clips and the download jobs, shared by the Clips tab and the artist pages. */
object Clips {
    val local = mutableStateOf<List<LocalClip>?>(null)
    val info = mutableStateOf<app.sillon.data.ClipsInfo?>(null)
    val jobs = mutableStateOf<List<ClipJob>>(emptyList())

    suspend fun refresh(api: SillonApi) {
        runCatching { api.clips() }.onSuccess { info.value = it; local.value = it.clips }
    }

    suspend fun refreshJobs(api: SillonApi): Boolean {
        val list = runCatching {
            api.alacarte("GET", "clips/jobs").jsonObject["jobs"]?.let { loose.decodeFromJsonElement<List<ClipJob>>(it) }
        }.getOrNull() ?: return false
        val wasActive = jobs.value.filter { it.active }.map { it.id }.toSet()
        jobs.value = list
        // A clip just finished: it is now in Mes Clips
        if (list.any { it.id in wasActive && it.status == "done" }) refresh(api)
        return list.any { it.active }
    }

    fun jobFor(clipId: String): ClipJob? = jobs.value.firstOrNull { it.clipId == clipId && it.active }
        ?: jobs.value.firstOrNull { it.clipId == clipId }

    suspend fun download(api: SillonApi, clip: AppleClip): String? = runCatching {
        api.alacarte("POST", "clips/download", buildJsonObject {
            put("id", clip.id)
            clip.album?.let { a ->
                put("album", buildJsonObject {
                    put("id", a.id); put("name", a.name); a.artistName?.let { put("artistName", it) }; a.trackNumber?.let { put("trackNumber", it) }
                })
            }
        })
        refreshJobs(api)
        null
    }.getOrElse { it.message ?: "Échec" }

    fun owned(artist: String, title: String): Boolean = localFor(artist, title) != null

    fun localFor(artist: String, title: String): LocalClip? = local.value.orEmpty().firstOrNull {
        it.artist.equals(artist.safe(), true) && it.title.equals(title.safe(), true)
    }

    /** à la carte's file names: no / \ : * ? " < > | */
    private fun String.safe() = replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
}

val ClipJob.active get() = status == "queued" || status == "running"

/** Opens the full-screen player on [list], from [index]. */
fun playClips(context: android.content.Context, api: SillonApi, list: List<LocalClip>, index: Int) {
    if (list.isEmpty()) return
    context.startActivity(android.content.Intent(context, ClipActivity::class.java)
        .putStringArrayListExtra(ClipActivity.URLS, ArrayList(list.map { api.clipVideoUrl(it.id) }))
        .putStringArrayListExtra(ClipActivity.TITLES, ArrayList(list.map { it.title }))
        .putStringArrayListExtra(ClipActivity.ARTISTS, ArrayList(list.map { it.artist }))
        .putExtra(ClipActivity.INDEX, index))
}

/** Polls the download jobs every 2 s while one is queued or running (and once at start). */
@Composable
private fun WatchClipJobs() {
    val ctx = LocalApp.current
    val active = Clips.jobs.value.any { it.active }
    LaunchedEffect(active) {
        while (true) {
            val more = Clips.refreshJobs(ctx.api)
            if (!more) break
            delay(2000)
        }
    }
}

@Composable
fun ClipsScreen() {
    val ctx = LocalApp.current
    LaunchedEffect(Unit) { Clips.refresh(ctx.api) }
    WatchClipJobs()
    Column(Modifier.fillMaxSize()) {
        val n = Clips.local.value?.size
        val size = Clips.info.value?.totalSize ?: 0
        ScreenTitle("Clips", n?.let { (if (it == 1) "1 clip" else "$it clips") + (if (size > 0) " · " + app.sillon.data.formatBytes(size.toDouble()) else "") })
        MyClips()
    }
}

@Composable
private fun MyClips() {
    val ctx = LocalApp.current
    val context = LocalContext.current
    val list = Clips.local.value
    var asking by remember { mutableStateOf<LocalClip?>(null) }
    when {
        list == null -> Message("Chargement…")
        list.isEmpty() -> Message("Aucun clip pour l'instant. Cherche un titre ou un album : ses clips sont proposés en dessous.")
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            list.groupBy { it.artist }.forEach { (artist, clips) ->
                item(key = "a-$artist") { SectionTitle(artist, clips.size.toString()) {} }
                item(key = "r-$artist") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        itemsIndexed(clips, key = { _, c -> c.id }) { i, c ->
                            ClipTile(c.title, c.album, if (c.hasThumb) ctx.api.clipThumbUrl(c.id) else null, 180.dp,
                                onLong = { asking = c }) { playClips(context, ctx.api, clips, i) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
    asking?.let { c ->
        AlertDialog(onDismissRequest = { asking = null },
            title = { Text(c.title) }, text = { Text(c.artist) },
            confirmButton = {
                TextButton(onClick = {
                    asking = null
                    ctx.scope.launch {
                        runCatching { ctx.api.deleteClip(c.id) }
                            .onSuccess { ctx.toast.value = "Clip supprimé"; Clips.refresh(ctx.api) }
                            .onFailure { ctx.toast.value = it.message }
                    }
                }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = {
                    asking = null
                    ctx.scope.launch {
                        runCatching { ctx.api.search(c.artist).artists.firstOrNull { it.name.equals(c.artist, true) } }
                            .getOrNull()?.let { ctx.nav.navigate("artist/${it.id}") } ?: run { ctx.toast.value = "Artiste absent de la bibliothèque" }
                    }
                }) { Text("Voir l'artiste") }
            })
    }
}

/** A 16:9 thumbnail with its badges. */
@Composable
private fun Thumb(url: String?, width: Dp, badge: String? = null, duration: String? = null) {
    Box(Modifier.width(width).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (url != null) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else Icon(Icons.Filled.Movie, null, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f))))
        if (badge != null) Text(badge, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(5.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp))
        if (duration != null) Text(duration, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipTile(title: String, subtitle: String?, thumb: String?, width: Dp, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.width(width).combinedClickable(onLongClick = onLong, onClick = onClick)) {
        Thumb(thumb, width)
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        if (subtitle != null) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)

/** The "Clips" row of an artist page: its clips in Mes Clips, then its other Apple Music clips to download. */
@Composable
fun ArtistClipsRow(artist: String) {
    val ctx = LocalApp.current
    var apple by remember(artist) { mutableStateOf<List<AppleClip>>(emptyList()) }
    LaunchedEffect(artist) {
        if (Clips.local.value == null) Clips.refresh(ctx.api)
        apple = appleClips(ctx.api, "clips/search?q=" + java.net.URLEncoder.encode(artist, "UTF-8")).filter { it.artistName.equals(artist, true) }
    }
    ClipsRow(Clips.local.value.orEmpty().filter { it.artist.equals(artist, true) }, apple)
}

/** Under the search results: the clips that match, those in Mes Clips first, then Apple Music's to download. */
@Composable
fun SearchClipsRow(query: String) {
    val ctx = LocalApp.current
    var apple by remember { mutableStateOf<List<AppleClip>>(emptyList()) }
    LaunchedEffect(query) {
        apple = emptyList()
        if (query.isBlank()) return@LaunchedEffect
        if (Clips.local.value == null) Clips.refresh(ctx.api)
        delay(500)
        apple = appleClips(ctx.api, "clips/search?q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8"))
    }
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val mine = if (words.isEmpty()) emptyList() else Clips.local.value.orEmpty().filter { c ->
        val hay = "${c.artist} ${c.title} ${c.album ?: ""}".lowercase()
        words.all { it in hay }
    }
    ClipsRow(mine, apple)
}

/** On an Apple Music album page: the clips of its songs (downloaded ones play, the others download into its folder). */
@Composable
fun AlbumClipsRow(appleAlbumId: String) {
    val ctx = LocalApp.current
    var apple by remember(appleAlbumId) { mutableStateOf<List<AppleClip>>(emptyList()) }
    LaunchedEffect(appleAlbumId) {
        if (Clips.local.value == null) Clips.refresh(ctx.api)
        apple = appleClips(ctx.api, "clips/album/$appleAlbumId")
    }
    ClipsRow(apple.mapNotNull { Clips.localFor(it.artistName, it.name) }, apple)
}

/**
 * On an album of the library: the clips of its songs, those in Mes Clips and the artist's others to download
 * (they go to "Artiste - Album", at the song's number, like the album in Mes FLAC).
 */
@Composable
fun LibraryAlbumClipsRow(artist: String, album: String, songs: List<Pair<String, Int>>) {
    val ctx = LocalApp.current
    val numbers = remember(songs) { songs.associate { titleKey(it.first) to it.second } }
    var apple by remember(artist, album) { mutableStateOf<List<AppleClip>>(emptyList()) }
    LaunchedEffect(artist, album) {
        if (Clips.local.value == null) Clips.refresh(ctx.api)
        apple = appleClips(ctx.api, "clips/search?q=" + java.net.URLEncoder.encode(artist, "UTF-8"))
            .filter { titleKey(it.artistName).contains(titleKey(artist)) && titleKey(it.name) in numbers }
            .map { it.copy(album = app.sillon.data.ClipAlbum(name = album, artistName = artist, trackNumber = numbers[titleKey(it.name)])) }
    }
    val mine = Clips.local.value.orEmpty().filter {
        (it.album != null && it.album.equals(album, true)) || (titleKey(it.artist).contains(titleKey(artist)) && titleKey(it.title) in numbers)
    }
    ClipsRow(mine, apple)
}

/** Like à la carte's titleKey: lower case, no accents, no "(feat. …)", letters and digits only. */
private fun titleKey(s: String): String = java.text.Normalizer.normalize(
    s.lowercase().replace(Regex("\\s*[(\\[](feat\\.?|ft\\.?|with|avec)\\s[^)\\]]*[)\\]]"), ""), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

private suspend fun appleClips(api: SillonApi, path: String): List<AppleClip> = runCatching {
    api.alacarte("GET", path).jsonObject["clips"]?.let { loose.decodeFromJsonElement<List<AppleClip>>(it) }.orEmpty()
}.getOrDefault(emptyList())

/** A row of clips: [mine] play, the [apple] ones not in Mes Clips yet download with a touch. */
@Composable
private fun ClipsRow(mine: List<LocalClip>, apple: List<AppleClip>) {
    val ctx = LocalApp.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    WatchClipJobs()
    val others = apple.filter { !it.inLibrary && !Clips.owned(it.artistName, it.name) }
    if (mine.isEmpty() && others.isEmpty()) return
    Column {
        Spacer(Modifier.height(8.dp))
        SectionTitle("Clips")
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(mine, key = { _, c -> c.id }) { i, c ->
                ClipTile(c.title, "Dans Mes Clips", if (c.hasThumb) ctx.api.clipThumbUrl(c.id) else null, 170.dp) { playClips(context, ctx.api, mine, i) }
            }
            items(others, key = { "apple-" + it.id }) { c ->
                val job = Clips.jobFor(c.id)
                val sub = when (job?.status) {
                    "running" -> "Téléchargement ${job.progress.toInt()} %"
                    "queued" -> "En file d'attente"
                    "done" -> "Arrivé dans Mes Clips"
                    "failed" -> "Échec : toucher pour réessayer"
                    else -> listOfNotNull(c.artistName, "à télécharger").joinToString(" · ")
                }
                Box {
                    ClipTile(c.name, sub, c.artwork, 170.dp) {
                        if (job?.active != true) scope.launch { Clips.download(ctx.api, c)?.let { ctx.toast.value = it } }
                    }
                    if (job?.active != true) Icon(Icons.Filled.Download, null, tint = Color.White,
                        modifier = Modifier.padding(5.dp).size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp))
                    else CircularProgressIndicator(progress = { (job.progress / 100.0).toFloat().coerceIn(0f, 1f) },
                        Modifier.padding(5.dp).size(22.dp), strokeWidth = 3.dp, color = Color.White)
                }
            }
        }
    }
}
