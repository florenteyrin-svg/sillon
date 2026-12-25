package app.sillon.ui

import app.sillon.data.FavoriteWatch
import app.sillon.data.Offline
import app.sillon.CrashReport
import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import app.sillon.lock.LockArt
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.sillon.SillonApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var connection: PlayerConnection? = null

    override fun onDestroy() {
        super.onDestroy()
        connection?.close()
        connection = null
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        playFromSearch(intent)
    }

    /**
     * "Play music on Sillon" (Samsung Routines, an assistant): the player resumes, or plays what was asked for,
     * and the app goes back behind what the person was doing.
     */
    private fun playFromSearch(intent: android.content.Intent?): Boolean {
        if (intent?.action != android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return false
        val query = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty().trim()
        runCatching {
            startForegroundService(android.content.Intent(this, app.sillon.player.PlaybackService::class.java)
                .setAction(app.sillon.player.Widget.ACTION).putExtra("a", if (query.isEmpty()) "play" else "search").putExtra("q", query))
        }.onFailure { android.util.Log.e("Sillon", "play from search failed", it) }
        moveTaskToBack(true)
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) playFromSearch(intent)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
                .launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO))
        }
        val app = application as SillonApp
        Themes.load(app.settings)
        CoverFx.load(app.settings)
        LockArt.Still.repair(this)
        setContent {
            SillonTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    var signedIn by remember { mutableStateOf(app.settings.isSignedIn) }
                    if (!signedIn) {
                        LoginScreen(app) { signedIn = true }
                    } else {
                        val player = remember { connection ?: PlayerConnection(this, app.api, app.musicAssistant).also { connection = it } }
                        MainScaffold(app, player)
                    }
                }
            }
        }
    }
}

@Composable
private fun MainScaffold(app: SillonApp, player: PlayerConnection) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    val showPlayer = remember { mutableStateOf(false) }
    val toast = remember { mutableStateOf<String?>(null) }
    val ctx = remember { AppContext(app, player, nav, scope, showPlayer, toast) }
    LaunchedEffect(Unit) { ctx.loadFavorites() }
    LaunchedEffect(Unit) { CrashReport.sendPending(ctx.app, ctx.api) }
    // The followed playlists (e.g. Favoris on the phone) get the songs added elsewhere (PC, server)
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(3_000); Offline.syncFollowed() }
    LaunchedEffect(Unit) { FavoriteWatch.start(ctx.app, 0) }
    // Each time the app comes back to the screen: take over where another device stopped
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_START) {
            ctx.checkResume()
            scope.launch { Offline.refreshSometimes() } // songs replaced on the server by a better file
        } }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(toast.value) {
        toast.value?.let { snackbar.showSnackbar(it); toast.value = null }
    }
    // Follow the download arrows: once à la carte has finished, the song is in the library
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            if (Downloads.states.values.none { it == DownloadState.Pending }) continue
            runCatching { app.api.jobs() }.onSuccess { jobs ->
                for (j in jobs) {
                    val key = j.songId ?: j.albumId ?: continue
                    if (Downloads.states[key] != DownloadState.Pending) continue
                    when (j.status) {
                        "done" -> Downloads.states[key] = DownloadState.InLibrary
                        "failed", "cancelled" -> { Downloads.states.remove(key); toast.value = "Échec du téléchargement : ${j.albumTitle ?: ""}" }
                    }
                }
            }
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalApp provides ctx) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    Column {
                        MiniPlayer()
                        val current by nav.currentBackStackEntryAsState()
                        val route = current?.destination?.route ?: "home"
                        val tab = when {
                            route == "search" || route.startsWith("catalog") -> "search"
                            route == "home" -> "home"
                            route == "clips" -> "clips"
                            else -> "library"
                        }
                        val st = LocalStyle.current
                        val navMod = st.navTop?.let { c -> Modifier.drawBehind { drawRect(c, size = androidx.compose.ui.geometry.Size(size.width, st.navTopWidth.toPx())) } } ?: Modifier
                        NavigationBar(modifier = navMod, containerColor = st.nav ?: MaterialTheme.colorScheme.surface,
                            contentColor = st.navContent ?: MaterialTheme.colorScheme.onSurfaceVariant) {
                            listOf(
                                Triple("home", "Écouter", Icons.Filled.PlayCircle),
                                Triple("library", "Bibliothèque", Icons.Filled.LibraryMusic),
                                Triple("clips", "Clips", Icons.Filled.Movie),
                                Triple("search", "Recherche", Icons.Filled.Search),
                            ).forEach { (r, label, icon) ->
                                NavigationBarItem(
                                    selected = tab == r,
                                    onClick = { nav.navigate(r) { popUpTo("home"); launchSingleTop = true } },
                                    icon = { Icon(icon, null) },
                                    label = { Text(if (st.navUpper) label.uppercase(java.util.Locale.FRENCH) else label,
                                        style = MaterialTheme.typography.labelMedium.merge(st.navLabel)) },
                                    colors = if (st.isClassic) NavigationBarItemDefaults.colors(selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary, indicatorColor = MaterialTheme.colorScheme.surface)
                                    else NavigationBarItemDefaults.colors(selectedIconColor = st.navSelected ?: MaterialTheme.colorScheme.primary,
                                        selectedTextColor = st.navSelected ?: MaterialTheme.colorScheme.primary,
                                        indicatorColor = st.nav ?: MaterialTheme.colorScheme.surface,
                                        unselectedIconColor = st.navContent ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = st.navContent ?: MaterialTheme.colorScheme.onSurfaceVariant),
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                // Only the bottom bars: each screen handles the status bar itself, so photos can run up under it
                NavHost(nav, startDestination = "home", modifier = Modifier.padding(bottom = padding.calculateBottomPadding())) {
                    composable("home") { HomeScreen() }
                    composable("library") { LibraryScreen() }
                    composable("search") { SearchScreen() }
                    composable("albums") { AlbumsScreen() }
                    composable("artists") { ArtistsScreen() }
                    composable("playlists") { PlaylistsScreen() }
                    composable("songs") { SongsScreen() }
                    composable("starred") { StarredScreen() }
                    composable("favorite-albums") { FavoriteAlbumsScreen() }
                    composable("offline") { OfflineScreen() }
                    composable("alacarte") { AlacarteScreen() }
                    composable("clips") { ClipsScreen() }
                    composable("settings") { SettingsScreen() }
                    composable("album/{id}") { AlbumScreen(it.arguments?.getString("id") ?: "") }
                    composable("artist/{id}") { ArtistScreen(it.arguments?.getString("id") ?: "") }
                    composable("playlist/{id}") { PlaylistScreen(it.arguments?.getString("id") ?: "") }
                    composable("catalog-album/{id}") { CatalogAlbumScreen(it.arguments?.getString("id") ?: "") }
                    composable("catalog-artist/{id}") { CatalogArtistScreen(it.arguments?.getString("id") ?: "") }
                    composable("catalog-playlist/{id}") { CatalogPlaylistScreen(it.arguments?.getString("id") ?: "") }
                }
            }
            // Phone turned sideways: the albums go by like records (the portrait screens stay underneath)
            val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            // Charging sideways while music plays: the bedside screen. A tap goes back to the albums, and it stays
            // away (turning the phone included) until the phone is unplugged and plugged in again.
            val charging = rememberCharging()
            var dockLeft by remember { mutableStateOf(false) }
            LaunchedEffect(charging) { if (!charging) dockLeft = false }
            val playing = player.state.collectAsState().value.isPlaying
            if (landscape) {
                val dock = CoverFx.dock.value && charging && !dockLeft && playing
                SillonTheme(classic = true) { if (dock) DockScreen { dockLeft = true } else LandscapeBrowser() }
            }
            // Sideways it is always the albums: the open player waits underneath and comes back upright
            AnimatedVisibility(showPlayer.value && !landscape, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
                // Here and not above: the last handler set comes first, so Back closes the player instead of changing
                // the page behind it
                BackHandler(enabled = showPlayer.value) { showPlayer.value = false }
                // The full-screen player keeps its own look whatever the theme
                SillonTheme(classic = true) { NowPlayingScreen { showPlayer.value = false } }
            }
            // Status and navigation bar icons readable on the theme's colours
            val st = LocalStyle.current
            val sysDark = androidx.compose.foundation.isSystemInDarkTheme()
            val view = androidx.compose.ui.platform.LocalView.current
            val lightTop = if (showPlayer.value || landscape) false else st.lightTop(sysDark)
            val lightBottom = if (showPlayer.value || landscape) false else st.lightBottom(sysDark)
            androidx.compose.runtime.SideEffect {
                (view.context as? android.app.Activity)?.window?.let { w ->
                    androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                        isAppearanceLightStatusBars = lightTop
                        isAppearanceLightNavigationBars = lightBottom
                    }
                }
            }
        }
    }
}

@Composable
private fun LoginScreen(app: SillonApp, onDone: () -> Unit) {
    var server by remember { mutableStateOf(app.settings.serverUrl.ifEmpty { "https://" }) }
    var user by remember { mutableStateOf(app.settings.userName.ifEmpty { "admin" }) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize().statusBarsPadding().imePadding().padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(40.dp))
        Text("Sillon", style = MaterialTheme.typography.displaySmall)
        Text("Connecte-toi à ton serveur", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(server, { server = it.trim() }, label = { Text("Adresse du serveur") }, singleLine = true,
            supportingText = { Text("Ton domaine, ou http://IP-DU-SERVEUR:4747 à la maison") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(user, { user = it.trim() }, label = { Text("Utilisateur") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(password, { password = it }, label = { Text("Mot de passe") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
        Button(
            onClick = {
                busy = true; error = null
                scope.launch {
                    runCatching { app.api.signIn(server, user, password) }
                        .onSuccess { onDone() }.onFailure { error = it.message ?: "Connexion impossible" }
                    busy = false
                }
            },
            enabled = !busy && server.length > 8 && user.isNotEmpty() && password.isNotEmpty(),
            shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(50.dp),
        ) { Text(if (busy) "Connexion…" else "Se connecter") }
    }
}
