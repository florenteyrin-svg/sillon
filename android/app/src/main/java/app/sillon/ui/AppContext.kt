package app.sillon.ui

import app.sillon.data.FavoriteStore
import app.sillon.data.trackList
import app.sillon.data.FavoriteWatch
import app.sillon.data.FAVORITES_ID
import app.sillon.data.Offline
import app.sillon.data.QUEUE_BY_PHONE
import app.sillon.data.queueDeviceLabel
import app.sillon.data.formatDuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavHostController
import app.sillon.SillonApp
import app.sillon.data.CatalogAlbum
import app.sillon.data.CatalogSong
import app.sillon.data.RecentItem
import app.sillon.data.appleArtwork
import app.sillon.player.CATALOG_PREFIX
import app.sillon.player.QueueTrack
import app.sillon.player.toQueueTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer

class AppContext(
    val app: SillonApp,
    val player: PlayerConnection,
    val nav: NavHostController,
    val scope: CoroutineScope,
    val showPlayer: MutableState<Boolean>,
    val toast: MutableState<String?>,
) {
    val api get() = app.api

    /** Songs marked with the heart (kept in the "Favoris" playlist on the server). */
    val favorites = FavoriteStore.ids // shared with Android Auto and the notification

    /** Albums marked with the heart on their page ("Albums préférés", also in Android Auto). */
    val favoriteAlbums = mutableStateOf<Set<String>>(emptySet())

    fun loadFavorites() {
        scope.launch { runCatching { api.starred() }.onSuccess { list -> FavoriteStore.set(list.map { it.id }.toSet()) } }
        scope.launch { runCatching { api.starredAlbums() }.onSuccess { list -> favoriteAlbums.value = list.map { it.id }.toSet() } }
    }

    fun toggleFavoriteAlbum(id: String) {
        val on = id !in favoriteAlbums.value
        favoriteAlbums.value = if (on) favoriteAlbums.value + id else favoriteAlbums.value - id
        scope.launch {
            runCatching { api.star(id, on) }
                .onSuccess { toast.value = if (on) "Ajouté aux Albums préférés" else "Retiré des Albums préférés" }
                .onFailure {
                    favoriteAlbums.value = if (on) favoriteAlbums.value - id else favoriteAlbums.value + id
                    toast.value = "Impossible : ${it.message}"
                }
        }
    }

    /** Heart on an Apple Music song: its whole album goes to the server, then the song into Favoris. */
    fun favoriteCatalog(t: app.sillon.player.QueueTrack) {
        if (t.id in favorites.value) { toast.value = "Déjà demandé : l'album arrive sur le serveur"; return }
        if (t.albumId.isEmpty()) { toast.value = "Album inconnu pour ce titre"; return }
        favorites.value = favorites.value + t.id
        scope.launch {
            runCatching { api.catalogFavorite(t) }
                .onSuccess { f ->
                    FavoriteWatch.requested(this@AppContext.app, f.id)
                    toast.value = if (f.missingAtStart.isNotEmpty() || f.released < f.total)
                        "Album « ${f.album} » en téléchargement. Attention : pas complet chez Apple (${f.released} titres sur ${f.total}" +
                            (if (f.missingAtStart.isNotEmpty()) ", manquants : ${trackList(f.missingAtStart)})." else ").")
                    else "Album « ${f.album} » en téléchargement (${f.total} titres, numérotation complète). Une notification te préviendra à la fin."
                }
                .onFailure {
                    favorites.value = favorites.value - t.id
                    toast.value = "Impossible : ${it.message}"
                }
        }
    }

    fun toggleFavorite(id: String) {
        val on = id !in favorites.value
        favorites.value = if (on) favorites.value + id else favorites.value - id
        scope.launch {
            runCatching { api.star(id, on) }
                .onSuccess {
                    toast.value = if (on) "Ajouté aux Favoris" else "Retiré des Favoris"
                    // Favoris kept on the phone: the new favourite is downloaded at once
                    if (on && Offline.isFollowed(FAVORITES_ID)) Offline.syncFollowed()
                }
                .onFailure {
                    favorites.value = if (on) favorites.value - id else favorites.value + id
                    toast.value = "Favori impossible : ${it.message}"
                }
        }
    }

    /** From the player: the album or the artist of the song playing (library or Apple Music). */
    fun showAlbumOf(t: QueueTrack) {
        if (t.albumId.isEmpty()) return
        showPlayer.value = false
        if (t.isCatalog) openCatalogAlbum(t.albumId) else openAlbum(t.albumId)
    }

    fun showArtistOf(t: QueueTrack) {
        if (t.isCatalog) { // Apple Music songs: the Apple Music artist page
            if (t.artistId.isNotEmpty()) { showPlayer.value = false; openCatalogArtist(t.artistId) } else showAlbumOf(t)
            return
        }
        scope.launch {
            val id = t.artistId.ifEmpty { runCatching { api.song(t.id).artistId }.getOrDefault("") }
            if (id.isEmpty()) { toast.value = "Artiste introuvable sur le serveur"; return@launch }
            showPlayer.value = false
            openArtist(id)
        }
    }

    fun openAlbum(id: String) = nav.navigate("album/$id")
    fun openArtist(id: String) = nav.navigate("artist/$id")
    fun openPlaylist(id: String) = nav.navigate("playlist/$id")
    /**
     * Like Netflix: when the app opens and nothing plays, where the music stopped on another device (the PC) is
     * taken over, ready to play from the same moment.
     */
    fun checkResume() {
        scope.launch {
            if (player.state.value.isPlaying) return@launch
            val q = runCatching { api.playQueue() }.getOrNull() ?: return@launch
            if (q.entry.isEmpty() || q.changedBy == QUEUE_BY_PHONE) return@launch
            val at = runCatching { java.time.Instant.parse(q.changed).toEpochMilli() }.getOrDefault(0L)
            if (at <= app.settings.queueSavedAt) return@launch
            val tracks = q.entry.map { it.toQueueTrack() }
            val idx = tracks.indexOfFirst { it.id == q.current }.coerceAtLeast(0)
            repeat(40) { // the player may still be connecting when the app opens
                if (player.state.value.isPlaying) return@launch
                if (player.load(tracks, idx, q.position)) {
                    app.settings.queueSavedAt = at
                    toast.value = "Reprise depuis ${queueDeviceLabel(q.changedBy)} : « ${tracks[idx].title} » à " +
                        formatDuration((q.position / 1000).toInt())
                    return@launch
                }
                kotlinx.coroutines.delay(250)
            }
        }
    }

    init { player.toast = { toast.value = it } }

    private var playAsked = 0

    /** The play button on a cover: everything from the first song, without opening the page. The last one asked wins. */
    private fun playAll(mixable: Boolean, songs: suspend () -> List<QueueTrack>) {
        val asked = ++playAsked
        scope.launch {
            runCatching { songs() }
                .onSuccess { if (asked == playAsked) { if (it.isEmpty()) toast.value = "Aucun titre à lire" else play(it, mixable = mixable) } }
                .onFailure { toast.value = "Lecture impossible : ${it.message}" }
        }
    }

    fun playAlbum(id: String) = playAll(false) { api.album(id).song.map { it.toQueueTrack() } }
    fun playPlaylist(id: String) = playAll(true) { api.playlist(id).entry.map { it.toQueueTrack() } }

    fun playCatalogAlbum(a: CatalogAlbum) {
        if (a.inLibrary && a.libraryId != null) { playAlbum(a.libraryId); return }
        playCatalogAll { api.catalogAlbum(a.id)?.songs.orEmpty() }
    }

    fun playCatalogPlaylist(id: String) = playCatalogAll { api.catalogPlaylist(id)?.tracks.orEmpty() }

    private fun playCatalogAll(songs: suspend () -> List<CatalogSong>) {
        val asked = ++playAsked
        scope.launch {
            runCatching { songs() }
                .onSuccess { if (asked == playAsked) { if (it.isEmpty()) toast.value = "Aucun titre à lire" else playCatalog(it, 0) } }
                .onFailure { toast.value = "Apple Music : ${it.message}" }
        }
    }

    fun openCatalogAlbum(id: String) = nav.navigate("catalog-album/$id")
    fun openCatalogArtist(id: String) = nav.navigate("catalog-artist/$id")
    fun openCatalogPlaylist(id: String) = nav.navigate("catalog-playlist/$id")

    fun queueTrackOf(s: CatalogSong): QueueTrack =
        if (s.inLibrary && s.libraryId != null) s.toQueueTrack().copy(id = s.libraryId, albumId = "", artwork = null) else s.toQueueTrack()

    /** Plays Apple Music songs right away: the server starts fetching the first one while the player opens. */
    fun playCatalog(songs: List<CatalogSong>, start: Int) {
        val first = songs.getOrNull(start) ?: return
        // A song already on the server plays from it: its cover then comes from the server by the song's id
        // (Apple's album number means nothing to the server)
        val tracks = songs.map(::queueTrackOf)
        scope.launch {
            if (!(first.inLibrary && first.libraryId != null)) {
                runCatching { api.catalogPlay(first) }.onFailure { toast.value = "Apple Music : ${it.message}" }
            }
        }
        player.play(tracks, start)
        showPlayer.value = true
    }

    /**
     * [mixable]: played from a playlist or all songs, so the DJ mix may join the songs (never for albums).
     * Shuffle reorders the list here, so the DJ mix knows the real next song.
     */
    fun play(tracks: List<QueueTrack>, start: Int = 0, shuffle: Boolean = false, mixable: Boolean = false) {
        if (tracks.isEmpty()) return
        var list = tracks.map { it.copy(mixable = mixable) }
        var first = start
        if (shuffle) { list = list.shuffled(); first = 0 }
        player.play(list, first, false)
    }

    fun queueTrackOf(it: RecentItem): QueueTrack =
        if (it.kind == "catalog") QueueTrack(CATALOG_PREFIX + it.id, it.title, it.artist, it.album, it.albumId ?: "",
            appleArtwork(it.artwork), it.duration.toInt())
        else QueueTrack(it.id, it.title, it.artist, it.album, it.albumId ?: "", null, it.duration.toInt(), it.quality ?: "")

    fun playRecent(items: List<RecentItem>, index: Int) {
        val tracks = items.map { queueTrackOf(it) }
        player.play(tracks.map { it.copy(mixable = !it.isCatalog) }, index)
    }

    fun download(type: String, id: String, albumId: String? = null, onDone: (Boolean) -> Unit = {}) {
        scope.launch {
            runCatching { api.download(type, id, albumId) }
                .onSuccess { toast.value = "Téléchargement lancé : il arrivera dans ta bibliothèque"; onDone(true) }
                .onFailure { toast.value = "Téléchargement impossible : ${it.message}"; onDone(false) }
        }
    }
}

val LocalApp = staticCompositionLocalOf<AppContext> { error("no app context") }

/** Shows the copy kept on the phone at once, then the fresh answer from the server. */
@Composable
fun <T> cached(key: String, serializer: KSerializer<T>, load: suspend () -> T): MutableState<T?> {
    val ctx = LocalApp.current
    val state = kept<T>(key)
    LaunchedEffect(key) {
        ctx.app.cache.read(key, serializer)?.let { if (state.value == null) state.value = it }
        runCatching { load() }.onSuccess {
            state.value = it
            ctx.app.cache.write(key, serializer, it)
        }.onFailure { if (state.value == null) ctx.toast.value = "Serveur injoignable : ${it.message}" }
    }
    return state
}

/** What a page has loaded, kept as long as the page is in the history: going back finds it full, at the same place. */
class PageMemory : androidx.lifecycle.ViewModel() {
    val states = HashMap<String, MutableState<*>>()
}

@Composable
fun <T> kept(key: String): MutableState<T?> {
    val memory = androidx.lifecycle.viewmodel.compose.viewModel { PageMemory() }
    @Suppress("UNCHECKED_CAST")
    return remember(key, memory) { memory.states.getOrPut(key) { mutableStateOf<T?>(null) } as MutableState<T?> }
}
