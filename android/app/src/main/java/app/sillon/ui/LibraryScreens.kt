package app.sillon.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.sillon.data.Album
import app.sillon.data.byKind
import app.sillon.data.Artist
import app.sillon.data.LibraryStatus
import app.sillon.data.Playlist
import app.sillon.data.Song
import app.sillon.data.formatDuration
import app.sillon.player.toQueueTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import app.sillon.data.appleArtwork
import androidx.compose.runtime.collectAsState

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    val h = LocalStyle.current.header
    ThemedHeader {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)) {
            StyledTitle(title)
            if (subtitle != null) Text(subtitle, color = h?.sub ?: MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun BackBar(title: String = "") {
    val ctx = LocalApp.current
    val h = LocalStyle.current.header?.takeIf { it.bar != Color.Transparent }
    Row(Modifier.fillMaxWidth().background(h?.bar ?: Color.Transparent).statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { ctx.nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = h?.content ?: MaterialTheme.colorScheme.primary) }
        Text(title, style = MaterialTheme.typography.titleMedium, color = h?.content ?: Color.Unspecified)
    }
}

@Composable
fun PlayButtons(onPlay: () -> Unit, onShuffle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalButton(onClick = onPlay, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.padding(3.dp)); Text("Lecture", fontWeight = FontWeight.SemiBold)
        }
        FilledTonalButton(onClick = onShuffle, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.Filled.Shuffle, null); Spacer(Modifier.padding(3.dp)); Text("Aléatoire", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun LibraryScreen() {
    val ctx = LocalApp.current
    val status by cached("library-status", LibraryStatus.serializer()) { ctx.api.status() }
    val newest by cached("home-newest", ListSerializer(Album.serializer())) { ctx.api.albumList("newest", 20) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            val s = status
            ScreenTitle("Bibliothèque", s?.let { "${it.tracks} titres · ${it.hires} Hi-Res · ${it.cd} CD" })
            NavRow("Playlists") { ctx.nav.navigate("playlists") }
            NavRow("Artistes") { ctx.nav.navigate("artists") }
            NavRow("Albums") { ctx.nav.navigate("albums") }
            NavRow("Titres") { ctx.nav.navigate("songs") }
            NavRow("Favoris") { ctx.openPlaylist(app.sillon.data.FAVORITES_ID) }
            NavRow("Albums préférés") { ctx.nav.navigate("favorite-albums") }
            NavRow("Sur le téléphone") { ctx.nav.navigate("offline") }
            Spacer(Modifier.height(16.dp))
            SectionTitle("Ajoutés récemment")
        }
        items(newest.orEmpty().chunked(2)) { pair ->
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { a -> Box(Modifier.weight(1f)) { AlbumTile(a.name, a.artist, ctx.api.coverUrl(a.id, 400), a.quality, onPlay = { ctx.playAlbum(a.id) }) { ctx.openAlbum(a.id) } } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun AlbumsScreen() {
    val ctx = LocalApp.current
    val albums by cached("albums-all", ListSerializer(Album.serializer())) {
        val all = mutableListOf<Album>()
        var offset = 0
        while (true) {
            val page = ctx.api.albumList("alphabeticalByArtist", 500, offset)
            all += page
            if (page.size < 500) break
            offset += 500
        }
        all.sortedWith(albumOrder)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar(); ScreenTitle("Albums", albums?.let { "${it.size} albums" }) }
        items(albums.orEmpty().chunked(2), key = { it.first().id }) { pair ->
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { a -> Box(Modifier.weight(1f)) { AlbumTile(a.name, a.artist, ctx.api.coverUrl(a.id, 400), a.quality, onPlay = { ctx.playAlbum(a.id) }) { ctx.openAlbum(a.id) } } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ArtistsScreen() {
    val ctx = LocalApp.current
    val artists by cached("artists-all", ListSerializer(Artist.serializer())) { ctx.api.artists() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar(); ScreenTitle("Artistes") }
        items(artists.orEmpty(), key = { it.id }) { a ->
            TrackRow(a.name, if (a.albumCount > 1) "${a.albumCount} albums" else "1 album", ctx.api.coverUrl(a.id, 150)) { ctx.openArtist(a.id) }
        }
    }
}

@Composable
fun PlaylistsScreen() {
    val ctx = LocalApp.current
    val playlists by cached("home-playlists", ListSerializer(Playlist.serializer())) { ctx.api.playlists() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar(); ScreenTitle("Playlists") }
        items(playlists.orEmpty(), key = { it.id }) { p ->
            TrackRow(p.name, (if (p.smart) "Intelligente · " else "") + "${p.songCount} titres", ctx.api.coverUrl(p.id, 150)) { ctx.openPlaylist(p.id) }
        }
    }
}

/** All songs, loaded page by page as you scroll (22 000+ titles). */
@Composable
fun SongsScreen() {
    val ctx = LocalApp.current
    val held = kept<androidx.compose.runtime.snapshots.SnapshotStateList<Song>>("songs")
    val songs = remember { held.value ?: mutableStateListOf<Song>().also { held.value = it } }
    var loading by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > songs.size - 40 } }
    LaunchedEffect(nearEnd, songs.size) {
        if (nearEnd && !loading && !done) {
            loading = true
            runCatching { ctx.api.songs(songs.size, 500) }.onSuccess { page -> songs += page; if (page.size < 500) done = true }
                .onFailure { ctx.toast.value = it.message }
            loading = false
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            BackBar(); ScreenTitle("Titres")
            PlayButtons(
                onPlay = { ctx.play(songs.map { it.toQueueTrack() }, mixable = true) },
                onShuffle = { ctx.scope.launchShuffleAll(ctx) },
            )
        }
        itemsIndexed(songs, key = { _, s -> s.id }) { i, s ->
            TrackRow(s.title, "${s.artist} · ${s.album}", ctx.api.coverUrl(s.albumId, 150), s.quality, song = { s.toQueueTrack() }) {
                ctx.play(songs.map { it.toQueueTrack() }, i, mixable = true)
            }
        }
    }
}

/** Shuffle the whole library: a random selection from the server, so it starts at once. */
private fun CoroutineScope.launchShuffleAll(ctx: AppContext) {
    launch {
        runCatching { ctx.api.randomSongs(300) }.onSuccess { ctx.play(it.map { s -> s.toQueueTrack() }, mixable = true) }
            .onFailure { ctx.toast.value = it.message }
    }
}

/** Songs kept on the phone: they play without network. */
@Composable
fun OfflineScreen() {
    val ctx = LocalApp.current
    val list = app.sillon.data.Offline.tracks.values.toList().reversed()
    val waiting = app.sillon.data.Offline.pending.size
    val mb = remember(list.size) { app.sillon.data.Offline.bytesUsed() / (1024 * 1024) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            BackBar()
            ScreenTitle("Sur le téléphone", "${list.size} titres · ${if (mb >= 1024) "%.1f Go".format(mb / 1024f) else "$mb Mo"}" +
                (if (waiting > 0) " · $waiting en cours" else ""))
            val p = app.sillon.data.Offline.progress.value
            if (p != null || waiting > 0) Column(
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(if (p != null) "Téléchargement ${p.done + 1} / ${p.count}" else "En attente…", fontWeight = FontWeight.SemiBold)
                if (p != null) {
                    Text(p.title, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.material3.LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(if (p.total > 0) "${p.bytes / (1024 * 1024)} / ${p.total / (1024 * 1024)} Mo" else "${p.bytes / (1024 * 1024)} Mo",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val failed = app.sillon.data.Offline.failed.values.toList()
            if (failed.isNotEmpty()) Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${failed.size} titre(s) pas téléchargé(s) : serveur injoignable ?", color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = { app.sillon.data.Offline.download(failed) }) { Text("Réessayer") }
            }
            if (list.isNotEmpty()) {
                PlayButtons(onPlay = { ctx.play(list) }, onShuffle = { ctx.play(list, shuffle = true) })
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                var checking by remember { mutableStateOf(false) }
                androidx.compose.material3.TextButton(enabled = !checking, modifier = Modifier.padding(horizontal = 12.dp), onClick = {
                    checking = true
                    scope.launch {
                        ctx.toast.value = runCatching { app.sillon.data.Offline.refresh(wifiOnly = false) }.fold(
                            { n -> if (n == 0) "Tout est à jour" else "$n titre(s) remplacé(s) sur le serveur : téléchargement en cours" },
                            { "Vérification impossible : ${it.message}" })
                        checking = false
                    }
                }) { Text(if (checking) "Vérification…" else "Mettre à jour les titres remplacés") }
            }
        }
        if (list.isEmpty()) item { Message("Touche le téléphone entouré sur un album, une playlist ou dans le lecteur pour garder des titres sans réseau") }
        itemsIndexed(list, key = { _, t -> t.id }) { i, t ->
            TrackRow(t.title, t.artist, ctx.api.coverUrl(t.albumId.ifEmpty { t.id }, 150), t.quality, onPhone = true, song = { t }) { ctx.play(list, i) }
        }
    }
}

@Composable
fun FavoriteAlbumsScreen() {
    val ctx = LocalApp.current
    val albums by cached("favorite-albums", ListSerializer(Album.serializer())) { ctx.api.starredAlbums() }
    // Follows the hearts changed meanwhile
    val list = albums.orEmpty().filter { it.id in ctx.favoriteAlbums.value || ctx.favoriteAlbums.value.isEmpty() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar(); ScreenTitle("Albums préférés", "${list.size} albums") }
        if (albums != null && list.isEmpty()) item { Message("Touche le cœur sur la page d'un album pour l'ajouter ici") }
        items(list.chunked(2)) { pair ->
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { a -> Box(Modifier.weight(1f)) { AlbumTile(a.name, a.artist, ctx.api.coverUrl(a.id, 400), a.quality, onPlay = { ctx.playAlbum(a.id) }) { ctx.openAlbum(a.id) } } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun StarredScreen() {
    val ctx = LocalApp.current
    val songs by cached("starred", ListSerializer(Song.serializer())) { ctx.api.starred() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar(); ScreenTitle("Favoris") }
        val list = songs.orEmpty()
        if (list.isEmpty()) item { Message("Pas encore de favoris") }
        itemsIndexed(list, key = { _, s -> s.id }) { i, s ->
            TrackRow(s.title, s.artist, ctx.api.coverUrl(s.albumId, 150), s.quality, song = { s.toQueueTrack() }) { ctx.play(list.map { it.toQueueTrack() }, i, mixable = true) }
        }
    }
}

@Composable
fun AlbumScreen(id: String) {
    val ctx = LocalApp.current
    val album by cached("album-$id", Album.serializer()) { ctx.api.album(id) }
    val player by ctx.player.state.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar() }
        val a = album ?: run { item { Message("Chargement…") }; return@LazyColumn }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AlbumCover(ctx.api.coverUrl(a.id, 800), if (a.animatedCover) ctx.api.animatedCoverUrl(a.id) else null,
                    Modifier.fillMaxWidth().aspectRatioSquare())
                Spacer(Modifier.height(14.dp))
                Text(a.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, color = qualityColor(a.quality))
                Text(a.artist, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 2.dp).clickableNoRipple { ctx.openArtist(a.artistId) })
                QualityTag(a.quality, a.song.firstOrNull { it.quality == a.quality }?.let { qualityLabel(it) } ?: qualityLabel(a.quality),
                    modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(listOfNotNull(a.year.takeIf { it > 0 }?.toString(), "${a.songCount} titres", formatDuration(a.duration)).joinToString(" · "),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    // Favourite album (not its songs): listed in "Albums préférés" and first in Android Auto
                    OfflineButton(a.song.map { it.toQueueTrack() }, "L'album")
                    val fav = a.id in ctx.favoriteAlbums.value
                    IconButton(onClick = { ctx.toggleFavoriteAlbum(a.id) }) {
                        Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            if (fav) "Retirer des Albums préférés" else "Ajouter aux Albums préférés",
                            tint = if (fav) androidx.compose.ui.graphics.Color(0xFFFF4D6D) else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // An album plays in order, never mixed (DJ mix is for playlists and all songs)
            PlayButtons(onPlay = { ctx.play(a.song.map { it.toQueueTrack() }) }, onShuffle = { ctx.play(a.song.map { it.toQueueTrack() }, shuffle = true) })
        }
        itemsIndexed(a.song, key = { _, s -> s.id }) { i, s ->
            TrackRow(s.title, if (s.artist != a.artist) s.artist else formatDuration(s.duration), null, s.quality.takeIf { it != a.quality },
                number = s.track, playing = player.current?.id == s.id, onPhone = app.sillon.data.Offline.has(s.id), song = { s.toQueueTrack() }) { ctx.play(a.song.map { it.toQueueTrack() }, i) }
        }
        item(key = "clips") { LibraryAlbumClipsRow(a.artist, a.name, a.song.map { it.title to it.track }) }
    }
}

@Composable
fun ArtistScreen(id: String) {
    val ctx = LocalApp.current
    val artist by cached("artist-$id", Artist.serializer()) { ctx.api.artist(id) }
    // Quietly empty when Apple Music cannot be reached: the page stays the library's
    var top by kept<List<app.sillon.data.CatalogSong>>("top-$id")
    LaunchedEffect(id) { runCatching { ctx.api.artistTop(id) }.onSuccess { top = it } }
    var allTop by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        val a = artist ?: run { item { BackBar(); Message("Chargement…") }; return@LazyColumn }
        item {
            ArtistHeader(id, a.name, a.album.byKind().joinToString(" · ") { (title, l) -> "${l.size} " + title.lowercase().let { t -> if (l.size == 1) (if (t.startsWith("single")) "single" else t.removeSuffix("s")) else if (t.startsWith("single")) "singles" else t } })
            PlayButtons(
                onPlay = { ctx.scope.playAlbums(ctx, a.album, false) },
                onShuffle = { ctx.scope.playAlbums(ctx, a.album, true) },
            )
        }
        // "Classement des morceaux", like Apple Music: the artist's most played songs. Those on the server play
        // from it, the others from Apple Music (with the button to download them)
        val shown = if (allTop) top.orEmpty() else top.orEmpty().take(5)
        if (shown.isNotEmpty()) item {
            SectionTitle("Classement des morceaux", if (top.orEmpty().size > 5) (if (allTop) "Moins" else "Tout voir") else null) { allTop = !allTop }
        }
        itemsIndexed(shown, key = { _, s -> "top-" + s.id }) { i, s ->
            val state = if (s.inLibrary) DownloadState.InLibrary else Downloads.states[s.id] ?: DownloadState.None
            TrackRow(s.name, listOfNotNull(s.albumName.ifEmpty { null }, if (s.inLibrary) null else "Apple Music").joinToString(" · "),
                appleArtwork(s.artworkTemplate, 150), download = state, song = { ctx.queueTrackOf(s) },
                onDownload = {
                    Downloads.states[s.id] = DownloadState.Pending
                    ctx.download("song", s.id, s.albumId) { ok -> if (!ok) Downloads.states.remove(s.id) }
                },
            ) { ctx.playCatalog(shown, i) }
        }
        item(key = "clips") { ArtistClipsRow(a.name) }
        // Sorted like the folders: Albums, Singles, Compilations
        a.album.byKind().forEach { (title, list) ->
        item(key = "h-$title") { Spacer(Modifier.height(8.dp)); SectionTitle(title) }
        items(list.chunked(2)) { pair ->
            Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { al ->
                    Box(Modifier.weight(1f)) {
                        AlbumTile(al.name, al.year.takeIf { it > 0 }?.toString(), ctx.api.coverUrl(al.id, 400), al.quality, onPlay = { ctx.playAlbum(al.id) }) { ctx.openAlbum(al.id) }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        }
    }
}

private fun CoroutineScope.playAlbums(ctx: AppContext, albums: List<Album>, shuffle: Boolean) {
    launch {
        runCatching { albums.flatMap { ctx.api.album(it.id).song } }
            .onSuccess { ctx.play(it.map { s -> s.toQueueTrack() }, shuffle = shuffle) }
            .onFailure { ctx.toast.value = it.message }
    }
}

@Composable
fun PlaylistScreen(id: String) {
    val ctx = LocalApp.current
    val playlist by cached("playlist-$id", Playlist.serializer()) { ctx.api.playlist(id) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar() }
        val p = playlist ?: run { item { Message("Chargement…") }; return@LazyColumn }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(ctx.api.coverUrl(p.id, 800), Modifier.fillMaxWidth().aspectRatioSquare(), corner = 12.dp)
                Spacer(Modifier.height(14.dp))
                Text(p.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((if (p.smart) "Playlist intelligente · " else "") + "${p.entry.size} titres · ${formatDuration(p.duration)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OfflineButton(p.entry.map { it.toQueueTrack() }, "La playlist", followId = p.id)
                }
            }
            PlayButtons(onPlay = { ctx.play(p.entry.map { it.toQueueTrack() }, mixable = true) },
                onShuffle = { ctx.play(p.entry.map { it.toQueueTrack() }, shuffle = true, mixable = true) })
        }
        itemsIndexed(p.entry, key = { i, s -> "$i-${s.id}" }) { i, s ->
            TrackRow(s.title, s.artist, ctx.api.coverUrl(s.albumId, 150), s.quality, onPhone = app.sillon.data.Offline.has(s.id), song = { s.toQueueTrack() }) { ctx.play(p.entry.map { it.toQueueTrack() }, i, mixable = true) }
        }
    }
}

/** Brings the Jellyfin favourites into the "Favoris" playlist. The password goes to Jellyfin only, nothing is kept. */
@Composable
private fun JellyfinImportDialog(onClose: () -> Unit) {
    val ctx = LocalApp.current
    var url by remember { mutableStateOf("http://10.0.0.2:8096") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Importer de Jellyfin") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (result != null) Text(result!!)
                else {
                    Text("Tes favoris Jellyfin vont dans ta playlist Favoris, et tes écoutes dans « Les plus écoutés ». Tu peux recommencer sans rien doubler.",
                        style = MaterialTheme.typography.bodyMedium)
                    androidx.compose.material3.OutlinedTextField(url, { url = it.trim() }, label = { Text("Adresse de Jellyfin") }, singleLine = true)
                    androidx.compose.material3.OutlinedTextField(user, { user = it.trim() }, label = { Text("Utilisateur Jellyfin") }, singleLine = true)
                    androidx.compose.material3.OutlinedTextField(password, { password = it }, label = { Text("Mot de passe Jellyfin") }, singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    if (busy) Text("Import en cours…", color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = {
            if (result != null) androidx.compose.material3.TextButton(onClick = onClose) { Text("OK") }
            else androidx.compose.material3.TextButton(enabled = !busy && url.length > 8 && user.isNotEmpty(), onClick = {
                busy = true
                ctx.scope.launch {
                    runCatching { ctx.api.importJellyfin(url, user, password) }
                        .onSuccess { r ->
                            ctx.loadFavorites()
                            val missing = r.missing.orEmpty()
                            result = "${r.imported} favoris sur ${r.total} ajoutés à ta playlist Favoris.\n" +
                                "${r.playsImported} titres écoutés sur ${r.played} repris dans « Les plus écoutés »." +
                                (if (missing.isNotEmpty()) "\n\nFavoris pas trouvés dans ta bibliothèque :\n" + missing.joinToString("\n") else "")
                        }
                        .onFailure { ctx.toast.value = it.message }
                    busy = false
                }
            }) { Text("Importer") }
        },
        dismissButton = { if (result == null) androidx.compose.material3.TextButton(enabled = !busy, onClick = onClose) { Text("Annuler") } },
    )
}

/**
 * Like Apple Music: the artist's photo across the top, melting into the page, the name written over it.
 * Without a photo, the plain title.
 */
@Composable
fun ArtistHeader(id: String, name: String, subtitle: String, photoUrl: String? = null, logoUrl: String? = null) {
    val ctx = LocalApp.current
    var photo by remember(id) { mutableStateOf(true) }
    if (!photo) { BackBar(); ScreenTitle(name, subtitle); return }
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().aspectRatioSquare()) {
        coil3.compose.AsyncImage(
            photoUrl ?: ctx.api.artistImageUrl(id), name, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            onError = { photo = false }, modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
            0f to androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.35f), 0.25f to androidx.compose.ui.graphics.Color.Transparent,
            0.6f to androidx.compose.ui.graphics.Color.Transparent, 1f to bg)))
        IconButton(onClick = { ctx.nav.popBackStack() }, modifier = Modifier.statusBarsPadding().padding(8.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = androidx.compose.ui.graphics.Color.White)
        }
        // Like Apple Music: the artist's own logo (stylised name) when Apple has one, else the name written
        // 0 loading, 1 shown, 2 none. Loaded at its real size from the start (a picture loaded tiny and
        // enlarged afterwards would be a blur)
        var logo by remember(id) { mutableStateOf(0) }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (logo != 2) coil3.compose.AsyncImage(
                coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(logoUrl ?: ctx.api.artistLogoUrl(id)).size(coil3.size.Size.ORIGINAL).build(),
                name, contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                onSuccess = { logo = 1 }, onError = { logo = 2 },
                modifier = Modifier.fillMaxWidth(0.82f).heightIn(max = 110.dp).padding(bottom = 6.dp)
                    .then(if (logo == 1) Modifier else Modifier.height(0.dp)),
            )
            if (logo != 1) Text(name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, maxLines = 2,
                color = androidx.compose.ui.graphics.Color.White, textAlign = TextAlign.Center)
            Text(subtitle, color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f))
        }
    }
}

/** Réglages, opened from the gear on the Écouter page. */
@Composable
fun SettingsScreen() {
    val ctx = LocalApp.current
    var showImport by remember { mutableStateOf(false) }
    if (showImport) JellyfinImportDialog { showImport = false }
    var security by remember { mutableStateOf<String?>(null) }
    security?.let { SecurityDialog(it) { security = null } }
    val version = remember {
        runCatching { ctx.app.packageManager.getPackageInfo(ctx.app.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            BackBar()
            ScreenTitle("Réglages", null)
            NavRow("Apple Music : téléchargements et compte") { ctx.nav.navigate("alacarte") }
            NavRow("Importer de Jellyfin (favoris et écoutes)") { showImport = true }
            var cacheMb by remember { mutableStateOf(app.sillon.player.StreamCache.sizeBytes(ctx.app) / 1_000_000) }
            NavRow("Vider le cache d'écoute ($cacheMb Mo sur 2 Go)") {
                app.sillon.player.StreamCache.clear(ctx.app)
                cacheMb = app.sillon.player.StreamCache.sizeBytes(ctx.app) / 1_000_000
                ctx.toast.value = "Cache d'écoute vidé"
            }
            run {
                var pick by remember { mutableStateOf(false) }
                if (pick) ThemePickerDialog(ctx) { pick = false }
                NavRow("Thème : " + Themes.byId(Themes.id.value).name) { pick = true }
            }
            run {
                val skin by PlayerSkin.skin(ctx)
                NavRow("Lecteur : " + PlayerSkin.label(skin)) { PlayerSkin.set(ctx, PlayerSkin.next(skin)) }
            }
            run {
                var open by remember { mutableStateOf(false) }
                if (open) CoverFxDialog(ctx.app.settings) { open = false }
                NavRow("Pochettes animées et effets") { open = true }
            }
            NavRow("Mix DJ entre les titres : " + if (DjMix.on(ctx)) "activé" else "désactivé") { DjMix.toggle(ctx) }
            if (DjMix.on(ctx)) MixSteps()
            run {
                var open by remember { mutableStateOf(false) }
                if (open) LockScreenDialog { open = false }
                NavRow("Pochette sur l'écran verrouillé") { open = true }
            }
            run {
                val style by LandscapePrefs.style(ctx)
                NavRow("Téléphone à l'horizontale : " + if (style == "crate") "bac à disques" else "vinyles") {
                    LandscapePrefs.set(ctx, if (style == "crate") "vinyl" else "crate")
                }
            }
            NavRow("Changer le mot de passe") { security = "password" }
            NavRow("Déconnecter les autres appareils") { security = "key" }
            Spacer(Modifier.height(24.dp))
            Text("Serveur : ${ctx.app.settings.serverUrl}\nCompte : ${ctx.app.settings.userName}\nSillon $version",
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
        }
    }
}

/**
 * "password": a new password (at least 12 characters; a long one from a password manager is best).
 * "key": signs every other app out (a lost phone); this one stays signed in.
 * The current password is asked each time.
 */
@Composable
private fun SecurityDialog(kind: String, onClose: () -> Unit) {
    val ctx = LocalApp.current
    var current by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val isPassword = kind == "password"
    val hidden = androidx.compose.ui.text.input.PasswordVisualTransformation()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (isPassword) "Changer le mot de passe" else "Déconnecter les autres appareils") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isPassword) Text("Le PC, les autres téléphones et toute appli connectée avec ton compte devront se reconnecter. Ce téléphone reste connecté.",
                    style = MaterialTheme.typography.bodyMedium)
                androidx.compose.material3.OutlinedTextField(current, { current = it }, label = { Text("Mot de passe actuel") },
                    visualTransformation = hidden, singleLine = true)
                if (isPassword) {
                    androidx.compose.material3.OutlinedTextField(new1, { new1 = it }, label = { Text("Nouveau (12 caractères minimum)") },
                        visualTransformation = hidden, singleLine = true)
                    androidx.compose.material3.OutlinedTextField(new2, { new2 = it }, label = { Text("Nouveau, encore une fois") },
                        visualTransformation = hidden, singleLine = true)
                    Text("Pense à mettre le nouveau mot de passe dans Music Assistant (fournisseur Subsonic). Tes applis restent connectées.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = !busy && current.isNotEmpty(), onClick = {
                if (isPassword && new1.length < 12) { error = "12 caractères minimum"; return@TextButton }
                if (isPassword && new1 != new2) { error = "Les deux nouveaux mots de passe sont différents"; return@TextButton }
                busy = true; error = null
                ctx.scope.launch {
                    runCatching { if (isPassword) ctx.api.changePassword(current, new1) else ctx.api.renewKey(current) }
                        .onSuccess {
                            ctx.toast.value = if (isPassword) "Mot de passe changé" else "Les autres appareils sont déconnectés"
                            onClose()
                        }
                        .onFailure { error = it.message; busy = false }
                }
            }) { Text(if (isPassword) "Changer" else "Déconnecter") }
        },
        dismissButton = { androidx.compose.material3.TextButton(enabled = !busy, onClick = onClose) { Text("Annuler") } },
    )
}
