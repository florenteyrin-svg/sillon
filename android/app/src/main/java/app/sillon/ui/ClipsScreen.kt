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
        api.alacarte("POST", "clips/download", buildJsonObject { put("id", clip.id) })
        refreshJobs(api)
        null
    }.getOrElse { it.message ?: "Échec" }

    fun owned(artist: String, title: String): Boolean = local.value.orEmpty().any {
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
    var tab by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(Unit) { Clips.refresh(ctx.api) }
    WatchClipJobs()
    Column(Modifier.fillMaxSize()) {
        val n = Clips.local.value?.size
        val size = Clips.info.value?.totalSize ?: 0
        ScreenTitle("Clips", n?.let { (if (it == 1) "1 clip" else "$it clips") + (if (size > 0) " · " + app.sillon.data.formatBytes(size.toDouble()) else "") })
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            listOf("Mes clips", "Télécharger").forEachIndexed { i, label ->
                SegmentedButton(selected = tab == i, onClick = { tab = i }, shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
            }
        }
        if (tab == 0) MyClips() else DownloadClips()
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
        list.isEmpty() -> Message("Aucun clip pour l'instant. Va dans « Télécharger » pour en ajouter.")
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

@Composable
private fun DownloadClips() {
    val ctx = LocalApp.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var clips by remember { mutableStateOf<List<AppleClip>?>(null) }
    var artists by remember { mutableStateOf<List<AppleClipArtist>>(emptyList()) }
    var artistName by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun load(path: String, artist: String?) {
        busy = true; error = null
        scope.launch {
            runCatching { ctx.api.alacarte("GET", path).jsonObject }
                .onSuccess { o ->
                    clips = o["clips"]?.let { loose.decodeFromJsonElement<List<AppleClip>>(it) } ?: emptyList()
                    if (artist == null) artists = o["artists"]?.let { loose.decodeFromJsonElement<List<AppleClipArtist>>(it) } ?: emptyList()
                    artistName = artist
                }
                .onFailure { error = it.message }
            busy = false
        }
    }
    fun search() { if (query.isNotBlank()) load("clips/search?q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8"), null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                placeholder = { Text("Un clip ou un artiste") }, singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }))
        }
        if (clips == null && !busy) item { Column { LibraryClipsCard() } }
        error?.let { e ->
            item {
                val token = e.contains("media-user-token", true)
                Text(if (token) "Les clips demandent le media-user-token d'Apple Music. Ajoute-le dans Réglages › Apple Music : téléchargements et compte."
                    else e, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                if (token) TextButton(onClick = { ctx.nav.navigate("alacarte") }, Modifier.padding(horizontal = 12.dp)) { Text("Ouvrir les réglages") }
            }
        }
        if (busy) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        if (artistName == null && artists.isNotEmpty()) {
            item { SectionTitle("Artistes") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(artists, key = { it.id }) { a ->
                        Column(Modifier.width(84.dp).combinedClickableCompat { load("clips/artist/${a.id}", a.name) },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            AsyncImage(a.artwork, null, Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant))
                            Text(a.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        val list = clips
        if (list != null && !busy) {
            val todo = list.filter { !it.inLibrary && !Clips.owned(it.artistName, it.name) && Clips.jobFor(it.id)?.active != true }
            item {
                SectionTitle(artistName?.let { "Clips · $it" } ?: "Clips",
                    if (artistName != null && todo.size > 1) "Tout télécharger" else null) {
                    scope.launch {
                        todo.forEach { c -> Clips.download(ctx.api, c)?.let { ctx.toast.value = it; return@launch } }
                        ctx.toast.value = "${todo.size} clips en file d'attente"
                    }
                }
            }
            if (list.isEmpty()) item { Message("Aucun clip trouvé") }
            items(list, key = { it.id }) { c -> AppleClipRow(c) }
        }
    }
}

@Composable
private fun AppleClipRow(c: AppleClip) {
    val ctx = LocalApp.current
    val scope = rememberCoroutineScope()
    val job = Clips.jobFor(c.id)
    val owned = c.inLibrary || Clips.owned(c.artistName, c.name) || job?.status == "done"
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(c.artwork, 120.dp, if (c.has4K) "4K" else null, c.durationMs?.let { app.sillon.data.formatDuration((it / 1000).toInt()) })
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(listOfNotNull(c.artistName, c.year).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (job?.status == "failed") Text(job.error ?: "Échec", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, maxLines = 2)
        }
        val accent = MaterialTheme.colorScheme.primary
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            when {
                owned -> Icon(Icons.Filled.Check, "Dans Mes Clips", tint = Color(0xFF3DDC84))
                job?.status == "running" -> {
                    CircularProgressIndicator(progress = { (job.progress / 100.0).toFloat().coerceIn(0f, 1f) }, Modifier.size(34.dp),
                        strokeWidth = 3.dp, color = accent)
                    Text("${job.progress.toInt()}", fontSize = 10.sp)
                }
                job?.status == "queued" -> Icon(Icons.Filled.Schedule, "En file d'attente", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Icon(Icons.Filled.Download, "Télécharger", tint = accent,
                    modifier = Modifier.size(40.dp).clip(CircleShape).combinedClickableCompat {
                        scope.launch { Clips.download(ctx.api, c)?.let { ctx.toast.value = it } }
                    }.padding(8.dp))
            }
        }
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

/**
 * The "Clips" row of an artist page: the clips already in Mes Clips, then (when à la carte answers) the
 * artist's other Apple Music clips with their download button.
 */
@Composable
fun ArtistClipsRow(artist: String) {
    val ctx = LocalApp.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apple by remember(artist) { mutableStateOf<List<AppleClip>>(emptyList()) }
    LaunchedEffect(artist) {
        if (Clips.local.value == null) Clips.refresh(ctx.api)
        apple = runCatching {
            ctx.api.alacarte("GET", "clips/search?q=" + java.net.URLEncoder.encode(artist, "UTF-8")).jsonObject["clips"]
                ?.let { loose.decodeFromJsonElement<List<AppleClip>>(it) }.orEmpty()
                .filter { it.artistName.equals(artist, true) }
        }.getOrDefault(emptyList())
    }
    WatchClipJobs()
    val mine = Clips.local.value.orEmpty().filter { it.artist.equals(artist, true) }
    val others = apple.filter { !it.inLibrary && !Clips.owned(it.artistName, it.name) }
    if (mine.isEmpty() && others.isEmpty()) return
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
                else -> "Toucher pour télécharger"
            }
            Box {
                ClipTile(c.name, sub, c.artwork, 170.dp) {
                    if (job?.active != true) scope.launch { Clips.download(ctx.api, c)?.let { ctx.toast.value = it } }
                }
                if (job?.active != true) Icon(Icons.Filled.Download, null, tint = Color.White,
                    modifier = Modifier.padding(5.dp).size(22.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(3.dp))
            }
        }
    }
}

/** Estimated size of clips not downloaded yet, from the bytes per second of those already in Mes Clips. */
private fun estimate(clips: List<AppleClip>): Double {
    val rate = Clips.info.value?.bytesPerSecond?.takeIf { it > 0 } ?: 3_000_000.0 // ~ a 4K clip
    return clips.sumOf { (it.durationMs ?: 240_000L) / 1000.0 } * rate
}

/**
 * "Clips de ma bibliothèque": the switch that downloads an album's clips with it, and the search for the clips of
 * every album already there (how many, how much room they take, and the button to get them).
 */
@Composable
private fun LibraryClipsCard() {
    val ctx = LocalApp.current
    val scope = rememberCoroutineScope()
    var withAlbums by remember { mutableStateOf<Boolean?>(null) }
    var scan by remember { mutableStateOf<app.sillon.data.ClipScan?>(null) }
    var showList by rememberSaveable { mutableStateOf(false) }
    var favOnly by rememberSaveable { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    // The songs with the heart (Favoris): their clips are the ones worth the room
    var favs by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(Unit) {
        favs = runCatching { ctx.api.starred() }.getOrNull()?.flatMap { song ->
            songArtists(song.artist).map { "$it|${clipKey(song.title)}" }
        }?.toSet()
    }
    LaunchedEffect(Unit) {
        withAlbums = runCatching {
            loose.decodeFromJsonElement<app.sillon.data.AlacarteSettings>(ctx.api.alacarte("GET", "settings")).downloadClips
        }.getOrNull()
    }
    LaunchedEffect(tick) {
        while (true) {
            scan = runCatching { loose.decodeFromJsonElement<app.sillon.data.ClipScan>(ctx.api.alacarte("GET", "clips/scan")) }.getOrNull() ?: break
            if (scan?.running != true) break
            delay(2000)
        }
    }
    fun post(path: String, done: String? = null, body: kotlinx.serialization.json.JsonObject? = null) {
        scope.launch {
            runCatching { ctx.api.alacarte("POST", path, body) }
                .onSuccess { if (done != null) ctx.toast.value = done; Clips.refreshJobs(ctx.api); tick++ }
                .onFailure { ctx.toast.value = it.message }
        }
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Text("Clips de ma bibliothèque", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
        withAlbums?.let { on ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Télécharger les clips avec les albums")
                    Text("Chaque album téléchargé ajoute ses clips à la file", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.material3.Switch(checked = on, onCheckedChange = { v ->
                    withAlbums = v
                    scope.launch {
                        runCatching { ctx.api.alacarte("PUT", "settings", buildJsonObject { put("downloadClips", v) }) }
                            .onFailure { withAlbums = !v; ctx.toast.value = it.message }
                    }
                })
            }
        }
        val info = Clips.info.value
        val s = scan
        Spacer(Modifier.height(10.dp))
        when {
            s == null -> Text("Recherche indisponible", color = MaterialTheme.colorScheme.onSurfaceVariant)
            s.running -> {
                Text("Recherche… ${s.scanned} / ${s.total} albums · ${s.found.size} clips trouvés", style = MaterialTheme.typography.bodyMedium)
                if (s.total > 0) androidx.compose.material3.LinearProgressIndicator(progress = { s.scanned.toFloat() / s.total },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                s.current?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                TextButton(onClick = { post("clips/scan/stop") }) { Text("Arrêter") }
            }
            else -> {
                val todo = s.found.filter { !it.inLibrary && !Clips.owned(it.artistName, it.name) }
                val waiting = todo.count { Clips.jobFor(it.id)?.active == true }
                if (s.finishedAt == null) Text("Cherche les clips des albums que tu as déjà.", style = MaterialTheme.typography.bodyMedium)
                else if (todo.isEmpty()) Text("Tous les clips de tes albums sont dans Mes Clips (${s.scanned} albums vérifiés).",
                    style = MaterialTheme.typography.bodyMedium)
                else {
                    val free = info?.freeSpace?.takeIf { it >= 0 }?.let { "Espace libre : " + app.sillon.data.formatBytes(it.toDouble()) }
                    val liked = favs?.let { f -> todo.filter { isFavorite(it, f) } }
                    if (liked != null) {
                        Text("Mes Favoris : ${liked.size} clips · environ ${app.sillon.data.formatBytes(estimate(liked))}", fontWeight = FontWeight.SemiBold)
                        Text("Les clips des titres que tu as aimés (cœur)", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Tous les albums : ${todo.size} clips · environ ${app.sillon.data.formatBytes(estimate(todo))}",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                    free?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (waiting > 0) Text("$waiting en file d'attente", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val likedLeft = liked.orEmpty().filter { Clips.jobFor(it.id)?.active != true }
                    if (likedLeft.isNotEmpty()) androidx.compose.material3.Button(modifier = Modifier.padding(top = 8.dp), onClick = {
                        post("clips/scan/download", "${likedLeft.size} clips des Favoris ajoutés à la file",
                            buildJsonObject { put("ids", kotlinx.serialization.json.JsonArray(likedLeft.map { kotlinx.serialization.json.JsonPrimitive(it.id) })) })
                    }) { Text("Télécharger les ${likedLeft.size} des Favoris") }
                }
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    if (todo.size > waiting) androidx.compose.material3.OutlinedButton(onClick = { post("clips/scan/download", "${todo.size - waiting} clips ajoutés à la file") }) {
                        Text("Tout télécharger")
                    }
                    androidx.compose.material3.OutlinedButton(onClick = { post("clips/scan") }) {
                        Text(if (s.finishedAt == null) "Chercher" else "Relancer")
                    }
                }
                if (todo.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showList = !showList }) { Text(if (showList) "Masquer la liste" else "Voir la liste") }
                    if (showList && favs != null) {
                        androidx.compose.material3.FilterChip(favOnly, { favOnly = true }, { Text("Favoris") })
                        Spacer(Modifier.width(6.dp))
                        androidx.compose.material3.FilterChip(!favOnly, { favOnly = false }, { Text("Tout") })
                    }
                }
            }
        }
        TidyRow()
        info?.let {
            Text("Mes Clips : ${it.clips.size} clips · ${app.sillon.data.formatBytes(it.totalSize.toDouble())}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
    }
    if (showList) scan?.found?.filter { !it.inLibrary && !Clips.owned(it.artistName, it.name) }
        ?.filter { c -> !favOnly || favs?.let { isFavorite(c, it) } != false }?.forEach { AppleClipRow(it) }
}

/** Mes Clips sorted like Mes FLAC ("Artiste - Album/NN. Titre.mp4"): progress, and the button to run it again. */
@Composable
private fun TidyRow() {
    val ctx = LocalApp.current
    val scope = rememberCoroutineScope()
    var t by remember { mutableStateOf<app.sillon.data.ClipTidy?>(null) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(tick) {
        while (true) {
            t = runCatching { loose.decodeFromJsonElement<app.sillon.data.ClipTidy>(ctx.api.alacarte("GET", "clips/tidy")) }.getOrNull() ?: break
            if (t?.running != true) { if (tick > 0) Clips.refresh(ctx.api); break }
            delay(2000)
        }
    }
    val s = t ?: return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Ranger par album", style = MaterialTheme.typography.bodyMedium)
            Text(when {
                s.running -> "En cours : ${s.done} / ${s.total}"
                s.finishedAt != null -> "Dossiers « Artiste - Album » · ${s.moved} déplacés au dernier passage"
                else -> "Dossiers « Artiste - Album », comme Mes FLAC"
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!s.running) TextButton(onClick = {
            scope.launch { runCatching { ctx.api.alacarte("POST", "clips/tidy") }.onFailure { ctx.toast.value = it.message }; tick++ }
        }) { Text("Ranger") }
    }
}

/** Same idea as à la carte's titleKey: lower case, no accents, no "(feat. …)", letters and digits only. */
private fun clipKey(s: String): String = java.text.Normalizer.normalize(
    s.lowercase().replace(Regex("\\s*[(\\[](feat\\.?|ft\\.?|with|avec)\\s[^)\\]]*[)\\]]"), ""), java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

/** "A feat. B", "A & B", "A, B": each artist on its own. */
private fun songArtists(artist: String): List<String> =
    (listOf(artist) + artist.split(Regex("\\s*(,|&|;| feat\\.? | ft\\.? | x | et | and )\\s*", RegexOption.IGNORE_CASE)))
        .map { clipKey(it) }.filter { it.isNotEmpty() }.distinct()

private fun isFavorite(c: AppleClip, favs: Set<String>): Boolean =
    songArtists(c.artistName).any { "$it|${clipKey(c.name)}" in favs }
