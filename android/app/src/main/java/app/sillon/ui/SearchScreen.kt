package app.sillon.ui

import app.sillon.data.CatalogPlaylist
import app.sillon.data.Discover
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import app.sillon.data.CatalogSong
import app.sillon.data.CatalogArtistPage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.sillon.data.CatalogAlbum
import app.sillon.data.CatalogSearch
import app.sillon.data.SillonApi
import app.sillon.data.byKind
import app.sillon.data.appleArtwork
import app.sillon.player.toQueueTrack
import kotlinx.coroutines.delay

/** Download arrows tapped during this session: Apple id -> state (the server tells when it is done). */
object Downloads {
    val states = mutableStateMapOf<String, DownloadState>()
}

@Composable
fun SearchScreen() {
    val ctx = LocalApp.current
    var query by rememberSaveable { mutableStateOf("") }
    var appleMusic by rememberSaveable { mutableStateOf(false) }
    var library by kept<SillonApi.LibrarySearch>("library")
    var catalog by kept<CatalogSearch>("catalog")
    var error by remember { mutableStateOf<String?>(null) }
    // The Apple Music tab's home before typing: kept while the app runs (the server keeps it an hour too)
    var discover by remember { mutableStateOf(discoverCache) }
    LaunchedEffect(appleMusic) {
        if (appleMusic && discover == null) runCatching { ctx.api.discover() }.onSuccess { discover = it; discoverCache = it }
    }

    LaunchedEffect(query, appleMusic) {
        error = null
        if (query.isBlank()) { library = null; catalog = null; return@LaunchedEffect }
        delay(350) // wait for the end of typing
        if (appleMusic) runCatching { ctx.api.catalogSearch(query) }.onSuccess { catalog = it }.onFailure { error = it.message }
        else runCatching { ctx.api.search(query) }.onSuccess { library = it }.onFailure { error = it.message }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            ScreenTitle("Recherche")
            TextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Artistes, titres, albums") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                shape = RoundedCornerShape(12.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                SegmentedButton(!appleMusic, { appleMusic = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Serveur") }
                SegmentedButton(appleMusic, { appleMusic = true }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Apple Music") }
            }
        }

        val lib = library
        if (!appleMusic && lib != null && query.isNotBlank()) {
            if (lib.songs.isEmpty() && lib.albums.isEmpty() && lib.artists.isEmpty()) {
                item { Message("Rien sur ton serveur. Essaie l'onglet Apple Music.") }
            }
            if (lib.artists.isNotEmpty()) item { SectionTitle("Artistes") }
            items(lib.artists, key = { "ar-" + it.id }) { a ->
                ArtistRow(a.name, "Artiste" + (if (a.albumCount > 1) " · ${a.albumCount} disques" else ""), ctx.api.artistImageUrl(a.id)) { ctx.openArtist(a.id) }
            }
            lib.albums.byKind().forEach { (title, list) ->
                item(key = "h-$title") { SectionTitle(title) }
                items(list, key = { "al-" + it.id }) { a ->
                    TrackRow(a.name, a.artist, ctx.api.coverUrl(a.id, 150), a.quality, square = true) { ctx.openAlbum(a.id) }
                }
            }
            if (lib.songs.isNotEmpty()) item { SectionTitle("Titres") }
            itemsIndexed(lib.songs, key = { _, s -> "s-" + s.id }) { i, s ->
                TrackRow(s.title, "Titre · ${s.artist}", ctx.api.coverUrl(s.albumId, 150), s.quality, song = { s.toQueueTrack() }) {
                    ctx.play(lib.songs.map { it.toQueueTrack() }, i, mixable = true)
                }
            }
        }

        val cat = catalog
        if (appleMusic && cat != null) {
            item {
                Text("Appuie sur un titre pour l'écouter, la flèche le télécharge sur ton serveur.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
            // Artists first, round like Apple Music: they open the Apple Music artist page
            if (cat.artists.isNotEmpty()) {
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(cat.artists.take(10), key = { "art-" + it.id }) { ar ->
                            Column(Modifier.width(96.dp).clickable { ctx.openCatalogArtist(ar.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                                Artwork(appleArtwork(ar.artworkTemplate, 300), Modifier.size(96.dp), corner = 48.dp)
                                Text(ar.name, maxLines = 2, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (cat.albums.isNotEmpty()) {
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(cat.albums.take(12), key = { it.id }) { a ->
                            AlbumTile(a.name, a.artistLine, appleArtwork(a.artworkTemplate, 300), width = 140.dp, onPlay = { ctx.playCatalogAlbum(a) }) {
                                if (a.inLibrary && a.libraryId != null) ctx.openAlbum(a.libraryId) else ctx.openCatalogAlbum(a.id)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            itemsIndexed(cat.songs, key = { _, s -> "c-" + s.id }) { i, s ->
                val state = when {
                    s.inLibrary -> DownloadState.InLibrary
                    else -> Downloads.states[s.id] ?: DownloadState.None
                }
                TrackRow(s.name, "Titre · ${s.artistName}", appleArtwork(s.artworkTemplate, 150), download = state, song = { ctx.queueTrackOf(s) },
                    onDownload = {
                        Downloads.states[s.id] = DownloadState.Pending
                        ctx.download("song", s.id, s.albumId) { ok -> if (!ok) Downloads.states.remove(s.id) }
                    },
                ) { ctx.playCatalog(cat.songs, i) }
            }
        }
        // Under the songs and albums: the clips that go with the search (Mes Clips, and Apple Music's to download)
        if (query.isNotBlank() && ((appleMusic && cat != null) || (!appleMusic && lib != null))) item(key = "clips") { SearchClipsRow(query) }
        if (error != null) item { Message(if (appleMusic) "Apple Music : $error" else "Serveur : $error") }
        val d = discover
        if (query.isBlank() && appleMusic && d != null) discoverItems(ctx, d)
        else if (query.isBlank()) item {
            Message(if (appleMusic) "Chargement des nouveautés d'Apple Music…" else "Cherche dans ta musique, sur ton serveur.")
        }
    }
}

@Composable
fun CatalogAlbumScreen(id: String) {
    val ctx = LocalApp.current
    var album by kept<CatalogAlbum>("album")
    LaunchedEffect(id) { runCatching { ctx.api.catalogAlbum(id) }.onSuccess { album = it }.onFailure { ctx.toast.value = it.message } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar("Apple Music") }
        val a = album ?: run { item { Message("Chargement…") }; return@LazyColumn }
        val songs = a.songs
        item { LaunchedEffect(a.id) { runCatching { ctx.api.catalogPrepare(songs) } } }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AlbumCover(appleArtwork(a.artworkTemplate, 800), a.animatedVideo, Modifier.fillMaxWidth().aspectRatioSquare())
                Spacer(Modifier.height(14.dp))
                Text(a.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(a.artistName, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium,
                    modifier = if (a.artistId != null) Modifier.clickable { ctx.openCatalogArtist(a.artistId) } else Modifier)
                Text(listOfNotNull(a.year, "${songs.size} titres", "Apple Music").joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (a.hasAtmos) {
                    Text("Dolby Atmos", style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 6.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(5.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
            PlayButtons(onPlay = { ctx.playCatalog(songs, 0) }, onShuffle = { ctx.playCatalog(songs.shuffled(), 0) })
            val albumState = if (a.inLibrary) DownloadState.InLibrary else Downloads.states[a.id] ?: DownloadState.None
            OutlinedButton(
                onClick = {
                    if (albumState == DownloadState.None) {
                        Downloads.states[a.id] = DownloadState.Pending
                        ctx.download("album", a.id) { ok -> if (!ok) Downloads.states.remove(a.id) }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), shape = RoundedCornerShape(12.dp),
            ) {
                if (albumState == DownloadState.None) {
                    Icon(androidx.compose.material.icons.Icons.Outlined.Dns, null, modifier = Modifier.padding(end = 8.dp))
                }
                Text(when (albumState) {
                    DownloadState.None -> "Télécharger l'album sur le serveur"
                    DownloadState.Pending -> "Téléchargement en cours…"
                    DownloadState.InLibrary -> "Déjà dans ma bibliothèque"
                })
            }
            Spacer(Modifier.height(8.dp))
        }
        itemsIndexed(songs, key = { _, s -> s.id }) { i, s ->
            val state = if (s.inLibrary) DownloadState.InLibrary else Downloads.states[s.id] ?: DownloadState.None
            TrackRow(s.name, s.artistName, null, number = s.trackNumber ?: (i + 1), download = state, song = { ctx.queueTrackOf(s) },
                onDownload = {
                    Downloads.states[s.id] = DownloadState.Pending
                    ctx.download("song", s.id, a.id) { ok -> if (!ok) Downloads.states.remove(s.id) }
                }) { ctx.playCatalog(songs, i) }
        }
        item(key = "clips") { AlbumClipsRow(a.id) }
    }
}

/**
 * An Apple Music artist, like its page in Apple Music: photo and logo, "Classement des morceaux" (songs already
 * on the server play from it), albums, then singles and EPs.
 */
@Composable
fun CatalogArtistScreen(id: String) {
    val ctx = LocalApp.current
    var page by kept<CatalogArtistPage>("page")
    var topKept by kept<List<CatalogSong>>("top")
    val top = topKept.orEmpty()
    var allTop by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        runCatching { ctx.api.catalogArtist(id) }.onSuccess { page = it }.onFailure { ctx.toast.value = "Apple Music : ${it.message}" }
    }
    LaunchedEffect(id) {
        runCatching { ctx.api.catalogArtistTop(id) }.onSuccess { topKept = it; runCatching { ctx.api.catalogPrepare(it) } }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        val p = page ?: run { item { BackBar("Apple Music"); Message("Chargement…") }; return@LazyColumn }
        val name = p.artist?.name.orEmpty()
        val albums = p.albums.filter { !it.isSingle }
        val singles = p.albums.filter { it.isSingle }
        item {
            ArtistHeader("apple-$id", name, "Apple Music", photoUrl = appleArtwork(p.artist?.artworkTemplate, 1200),
                logoUrl = ctx.api.catalogArtistLogoUrl(id))
            if (top.isNotEmpty()) PlayButtons(onPlay = { ctx.playCatalog(top, 0) }, onShuffle = { ctx.playCatalog(top.shuffled(), 0) })
        }
        val shown = if (allTop) top else top.take(5)
        if (shown.isNotEmpty()) item {
            SectionTitle("Classement des morceaux", if (top.size > 5) (if (allTop) "Moins" else "Tout voir") else null) { allTop = !allTop }
        }
        itemsIndexed(shown, key = { _, s -> "top-" + s.id }) { i, s ->
            val state = if (s.inLibrary) DownloadState.InLibrary else Downloads.states[s.id] ?: DownloadState.None
            TrackRow(s.name, s.albumName, appleArtwork(s.artworkTemplate, 150), download = state, song = { ctx.queueTrackOf(s) },
                onDownload = {
                    Downloads.states[s.id] = DownloadState.Pending
                    ctx.download("song", s.id, s.albumId) { ok -> if (!ok) Downloads.states.remove(s.id) }
                },
            ) { ctx.playCatalog(shown, i) }
        }
        listOf("Albums" to albums, "Singles et EP" to singles).forEach { (title, list) ->
            if (list.isEmpty()) return@forEach
            item {
                Spacer(Modifier.height(8.dp))
                SectionTitle(title)
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(list, key = { "$title-" + it.id }) { a ->
                        AlbumTile(a.name, a.year, appleArtwork(a.artworkTemplate, 300), width = 150.dp, onPlay = { ctx.playCatalogAlbum(a) }) {
                            if (a.inLibrary && a.libraryId != null) ctx.openAlbum(a.libraryId) else ctx.openCatalogAlbum(a.id)
                        }
                    }
                }
            }
        }
    }
}

private var discoverCache: Discover? = null

/** Like Apple Music's home: top songs, top albums, playlists of the moment, then playlists by mood. */
private fun androidx.compose.foundation.lazy.LazyListScope.discoverItems(ctx: AppContext, d: Discover) {
    if (d.topSongs.isNotEmpty()) {
        item { SectionTitle("Top titres du moment") }
        val songs = d.topSongs.take(10)
        itemsIndexed(songs, key = { _, s -> "top-" + s.id }) { i, s ->
            val state = if (s.inLibrary) DownloadState.InLibrary else Downloads.states[s.id] ?: DownloadState.None
            TrackRow(s.name, "${i + 1}. ${s.artistName}", appleArtwork(s.artworkTemplate, 150), download = state, song = { ctx.queueTrackOf(s) },
                onDownload = {
                    Downloads.states[s.id] = DownloadState.Pending
                    ctx.download("song", s.id, s.albumId) { ok -> if (!ok) Downloads.states.remove(s.id) }
                },
            ) { ctx.playCatalog(d.topSongs, i) }
        }
    }
    if (d.topAlbums.isNotEmpty()) item {
        Spacer(Modifier.height(8.dp))
        SectionTitle("Top albums")
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(d.topAlbums, key = { "ta-" + it.id }) { a ->
                AlbumTile(a.name, a.artistLine, appleArtwork(a.artworkTemplate, 300), width = 150.dp, onPlay = { ctx.playCatalogAlbum(a) }) {
                    if (a.inLibrary && a.libraryId != null) ctx.openAlbum(a.libraryId) else ctx.openCatalogAlbum(a.id)
                }
            }
        }
    }
    val rows = listOf("Playlists du moment" to d.topPlaylists) + d.moods.map { it.title to it.playlists }
    rows.forEach { (title, list) ->
        if (list.isEmpty()) return@forEach
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle(title)
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { "$title-" + it.id }) { p ->
                    AlbumTile(p.name, p.curatorName, appleArtwork(p.artworkTemplate, 300), width = 150.dp, onPlay = { ctx.playCatalogPlaylist(p.id) }) { ctx.openCatalogPlaylist(p.id) }
                }
            }
        }
    }
}

/** An Apple Music playlist: play it, download it all to the server, or song by song. */
@Composable
fun CatalogPlaylistScreen(id: String) {
    val ctx = LocalApp.current
    var playlist by kept<CatalogPlaylist>("playlist")
    LaunchedEffect(id) {
        runCatching { ctx.api.catalogPlaylist(id) }.onSuccess { playlist = it }.onFailure { ctx.toast.value = "Apple Music : ${it.message}" }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackBar("Apple Music") }
        val p = playlist ?: run { item { Message("Chargement…") }; return@LazyColumn }
        val songs = p.tracks
        item { LaunchedEffect(p.id) { runCatching { ctx.api.catalogPrepare(songs) } } }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(appleArtwork(p.artworkTemplate, 800), Modifier.fillMaxWidth().aspectRatioSquare(), corner = 12.dp)
                Spacer(Modifier.height(14.dp))
                Text(p.name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(p.curatorName, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                Text("${songs.size} titres · Apple Music", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (p.description.isNotBlank()) Text(p.description, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 3, modifier = Modifier.padding(top = 6.dp))
            }
            if (songs.isNotEmpty()) PlayButtons(onPlay = { ctx.playCatalog(songs, 0) }, onShuffle = { ctx.playCatalog(songs.shuffled(), 0) })
            val state = Downloads.states[p.id] ?: DownloadState.None
            OutlinedButton(
                onClick = {
                    if (state == DownloadState.None) {
                        Downloads.states[p.id] = DownloadState.Pending
                        ctx.download("playlist", p.id) { ok -> if (!ok) Downloads.states.remove(p.id) }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), shape = RoundedCornerShape(12.dp),
            ) {
                if (state == DownloadState.None) Icon(androidx.compose.material.icons.Icons.Outlined.Dns, null, modifier = Modifier.padding(end = 8.dp))
                Text(if (state == DownloadState.None) "Télécharger la playlist sur le serveur" else "Téléchargement lancé")
            }
            Spacer(Modifier.height(8.dp))
        }
        itemsIndexed(songs, key = { i, s -> "$i-" + s.id }) { i, s ->
            val st = if (s.inLibrary) DownloadState.InLibrary else Downloads.states[s.id] ?: DownloadState.None
            TrackRow(s.name, s.artistName, appleArtwork(s.artworkTemplate, 150), download = st, song = { ctx.queueTrackOf(s) },
                onDownload = {
                    Downloads.states[s.id] = DownloadState.Pending
                    ctx.download("song", s.id, s.albumId) { ok -> if (!ok) Downloads.states.remove(s.id) }
                }) { ctx.playCatalog(songs, i) }
        }
    }
}
