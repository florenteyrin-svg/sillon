package app.sillon.player

import app.sillon.data.FavoriteStore
import app.sillon.lock.LockArt
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import app.sillon.R
import app.sillon.SillonApp
import app.sillon.data.SillonApi
import app.sillon.data.appleArtwork
import app.sillon.ui.MaState
import app.sillon.ui.MainActivity
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Plays in the background, keeps the queue on the phone (restored before anything else, so pressing play in
 * the car starts at once), and serves the Android Auto browsing tree.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private lateinit var api: SillonApi
    private lateinit var store: QueueStore
    private lateinit var dj: DjMixer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    /** Tracks seen while browsing (Android Auto sends back only ids): id -> track, and the list it came from. */
    private val known = HashMap<String, QueueTrack>()
    private val lists = HashMap<String, List<QueueTrack>>()

    override fun onCreate() {
        super.onCreate()
        val app = application as SillonApp
        api = app.api
        store = QueueStore(this)

        val renderers = CutRenderers(this)
            // FFmpeg decoders for ALAC, APE, WavPack... when the phone has none
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // A longer reserve than the player's default (about 50 s): two minutes ahead, within 64 MB of memory
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000)
            .setTargetBufferBytes(64 * 1024 * 1024)
            .build()
        player = ExoPlayer.Builder(this, renderers)
            .setLoadControl(loadControl)
            // DefaultDataSource: the server through OkHttp (library songs kept in the 2 GB cache), and the files kept on the phone
            .setMediaSourceFactory(CutFactory(DefaultMediaSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(this, StreamCache.httpFactory(this, api.http)))))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        restoreQueue()
        dj = DjMixer(player, api, scope) { app.settings.djMix && MaState.activePlayer == null && !offline() }
        handler.post(djTick)
        trial()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                reportDevice()
                saveQueue()
                prefetchNextCatalog()
                prefetchAhead()
                refreshFavorite()
                scheduleScrobble(mediaItem)
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && !dj.changing) handler.post { runCatching { dj.moved() } }
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { saveQueue(); prefetchAhead() }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                reportDevice()
                saveQueue()
                if (!isPlaying) saveQueueToServer() else prefetchAhead()
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // The song playing opens the shuffled order: placed in its middle, the songs before it would never play
                val cur = player.currentMediaItemIndex
                if (shuffleModeEnabled && player.mediaItemCount > 1) player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
                    intArrayOf(cur) + (0 until player.mediaItemCount).filter { it != cur }.shuffled(), System.nanoTime()))
                saveQueue()
                refreshButtons()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) = recoverFromError()
            override fun onRepeatModeChanged(repeatMode: Int) { saveQueue(); refreshButtons() }
        })
        handler.post(periodicSave)

        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(openApp)
            .setMediaButtonPreferences(mediaButtons())
            .build()
        // Known to the service from the start, so its notification can show even when no screen is connected
        // (the app closed and play pressed on the widget)
        addSession(session)
        Widget.attach(this, player, api, scope)
        LockArt.attach(this, player, api)
        scope.launch { androidx.compose.runtime.snapshotFlow { FavoriteStore.ids.value }.collect { refreshButtons() } }
        watchNetwork()
        linkDevice()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_notification)
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Widget.ACTION) {
            // Started from the widget as a foreground service: Android wants a notification at once
            runCatching { placeholderForeground() }.onFailure { android.util.Log.e("Widget", "foreground failed", it) }
            lastSearch = intent.getStringExtra("q")
            runCatching { widgetButton(intent.getStringExtra("a")) }.onFailure { android.util.Log.e("Widget", "button failed", it) }
            // Then the player's own notification takes over while playing; otherwise the service leaves the foreground
            handler.postDelayed({
                runCatching {
                    if (player.playWhenReady && player.mediaItemCount > 0) {
                        onUpdateNotification(session, true)
                        getSystemService(android.app.NotificationManager::class.java)?.cancel(PLACEHOLDER_ID)
                    } else {
                        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
                    }
                }.onFailure { android.util.Log.e("Widget", "notification failed", it) }
            }, 1500)
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private var lastSearch: String? = null

    /** A short notification while the player gets ready (a foreground service must show one right away). */
    private fun placeholderForeground() {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        if (nm.getNotificationChannel(PLACEHOLDER_CHANNEL) == null) {
            nm.createNotificationChannel(android.app.NotificationChannel(PLACEHOLDER_CHANNEL, "Démarrage de la lecture", android.app.NotificationManager.IMPORTANCE_MIN))
        }
        val n = androidx.core.app.NotificationCompat.Builder(this, PLACEHOLDER_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle("Sillon").setSilent(true).build()
        androidx.core.app.ServiceCompat.startForeground(this, PLACEHOLDER_ID, n,
            if (Build.VERSION.SDK_INT >= 29) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
    }

    /** A widget button: on the speaker when Music Assistant was chosen, else on the phone's player. */
    private fun widgetButton(a: String?) {
        val maId = getSharedPreferences("sillon", MODE_PRIVATE).getString("maPlayerId", null)
        if (maId != null && a in setOf("toggle", "prev", "next")) {
            val cmd = when (a) { "toggle" -> "play_pause"; "prev" -> "previous"; else -> "next" }
            scope.launch(Dispatchers.IO) { runCatching { (application as SillonApp).musicAssistant.command(maId, cmd) } }
            return
        }
        when (a) {
            "toggle" -> if (player.isPlaying) player.pause() else {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            "play" -> scope.launch {
                takeOverFromServer()
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            "search" -> scope.launch {
                val query = lastSearch ?: return@launch
                val found = runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { api.search(query).songs } }.getOrDefault(emptyList())
                if (found.isEmpty()) { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play(); return@launch }
                player.setMediaItems(found.map { it.toQueueTrack().toMediaItem(api) })
                player.prepare(); player.play()
            }
            "prev" -> player.seekToPrevious()
            "next" -> player.seekToNextMediaItem()
            "album", "artist" -> scope.launch { runCatching { queueAfterCurrent(a) } }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveQueue()
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        saveQueue()
        Widget.detach(this)
        LockArt.detach(this)
        handler.removeCallbacksAndMessages(null)
        session.release()
        player.release()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * A song played from Apple Music arrives while it downloads; if the stream breaks (network, file
     * finished being written...), ask for it again and carry on from the same place, up to 3 times per song.
     */
    private var retries = 0
    private var retriedId: String? = null

    private fun recoverFromError() {
        val item = player.currentMediaItem ?: return
        val id = item.mediaId
        // Without network, a song that is not on the phone is skipped: on to the next one that is
        if (offline() && !app.sillon.data.Offline.has(id)) {
            val next = (player.currentMediaItemIndex + 1 until player.mediaItemCount)
                .firstOrNull { app.sillon.data.Offline.has(player.getMediaItemAt(it).mediaId) }
            if (next != null) {
                player.seekTo(next, 0)
                player.prepare()
                player.play()
            }
            return
        }
        // A mixed file that cannot be had: the plain song right away, the music never stops for the mix
        if (dj.recover()) return
        if (id != retriedId) { retriedId = id; retries = 0 }
        if (retries >= 3) return
        retries++
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        handler.postDelayed({
            if (player.currentMediaItem?.mediaId != id) return@postDelayed
            player.seekTo(index, position)
            player.prepare()
            player.play()
        }, 1500L * retries)
    }

    // ---- queue kept on the phone ----

    /**
     * When the phone is not playing and another device (the PC) saved where it is since the phone last did, its
     * queue is taken over, at the same moment: plugging in Android Auto or pressing play then goes on with the PC's music.
     * True when it was taken over.
     */
    private suspend fun takeOverFromServer(): Boolean {
        if (!::player.isInitialized || player.isPlaying) return false
        val sa = application as SillonApp
        val q = runCatching { kotlinx.coroutines.withTimeout(4000) { kotlinx.coroutines.withContext(Dispatchers.IO) { api.playQueue() } } }
            .getOrNull() ?: return false
        if (q.entry.isEmpty() || q.changedBy == app.sillon.data.QUEUE_BY_PHONE) return false
        val at = runCatching { java.time.Instant.parse(q.changed).toEpochMilli() }.getOrDefault(0L)
        if (at <= sa.settings.queueSavedAt) return false
        val tracks = q.entry.map { it.toQueueTrack() }
        val idx = tracks.indexOfFirst { it.id == q.current }.coerceAtLeast(0)
        return kotlinx.coroutines.withContext(Dispatchers.Main) {
            if (player.isPlaying) return@withContext false
            sa.settings.queueSavedAt = at
            player.setMediaItems(tracks.map { it.toMediaItem(api) }, idx, q.position)
            player.prepare()
            saveQueue()
            true
        }
    }

    private fun restoreQueue() {
        val saved = store.load() ?: return
        if (saved.tracks.isEmpty()) return
        val items = saved.tracks.map { it.toMediaItem(api) }
        player.setMediaItems(items, saved.index.coerceIn(0, items.size - 1), saved.positionMs)
        player.shuffleModeEnabled = saved.shuffle
        player.repeatMode = saved.repeatMode
        player.prepare() // ready to play the moment play is pressed
    }

    private fun saveQueue() {
        if (!::player.isInitialized) return
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        val cur = player.currentMediaItemIndex
        val index = items.take(cur.coerceAtLeast(0)).count { !it.isTransition }
        val onTransition = items.getOrNull(cur)?.isTransition == true
        val tracks = items.filter { !it.isTransition }.map { it.toQueueTrack() }
        store.save(SavedQueue(tracks, index, if (onTransition) 0 else songPosition(), player.shuffleModeEnabled, player.repeatMode))
    }

    /** Where it is in the song itself: a file of the DJ mix starts with a transition. */
    private fun songPosition(): Long = (player.currentPosition + (player.currentMediaItem?.djShift ?: 0L)).coerceAtLeast(0)

    private fun L(m: String) = android.util.Log.i("DJT", m)
    private fun desc(): String { val t = player.currentTimeline; var i = t.getFirstWindowIndex(player.shuffleModeEnabled); val o = ArrayList<String>()
        while (i != C.INDEX_UNSET && o.size < 20) { val m = player.getMediaItemAt(i); o += (if (i == player.currentMediaItemIndex) "*" else "") + m.mediaMetadata.title.toString().removePrefix("Rythme ") + (if (m.djPrev.isNotEmpty()) "<" else "") + (if (m.djNext.isNotEmpty()) ">" else ""); i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled) }
        return "pos ${player.currentPosition} chanson ${songPosition()} / ${player.duration} joue ${player.isPlaying} | " + o.joinToString(" ") }
    private fun trial() {
        androidx.core.content.ContextCompat.registerReceiver(this, object : android.content.BroadcastReceiver() {
            override fun onReceive(x: android.content.Context, i: Intent) { val v = i.getLongExtra("v", 0)
                val s = (application as SillonApp).settings
                when (i.getStringExtra("c")) {
                    "play" -> scope.launch { val l = api.search("Rythme").songs.filter { it.title.removePrefix("Rythme ") in (i.getStringExtra("o") ?: "un,deux,trois,quatre,cinq,six").split(",") }.sortedBy { (i.getStringExtra("o") ?: "un,deux,trois,quatre,cinq,six").split(",").indexOf(it.title.removePrefix("Rythme ")) }
                        player.setMediaItems(l.map { it.toQueueTrack(i.getStringExtra("m") != "0").toMediaItem(api) }); player.prepare(); player.play() }
                    "seek" -> player.seekTo(v); "end" -> player.seekTo(player.duration - v); "next" -> player.seekToNextMediaItem(); "prev" -> player.seekToPrevious()
                    "removenext" -> player.removeMediaItem(player.nextMediaItemIndex)
                    "shuffle" -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                    "pause" -> player.pause(); "resume" -> player.play(); "off" -> s.djMix = false; "on" -> s.djMix = true
                }
                L("STATE " + desc()) }
        }, android.content.IntentFilter("sillon.djt"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        var before = ""
        handler.post(object : Runnable { override fun run() {
            L("p ${android.os.SystemClock.elapsedRealtime()} ${player.currentPosition} ${System.identityHashCode(player.currentMediaItem?.localConfiguration)} ${if (player.isPlaying) 1 else 0}")
            val d = desc().substringAfter("|"); if (d != before) { before = d; L("QUEUE " + desc()) }
            handler.postDelayed(this, 100) } })
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioUnderrun(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, b: Int, ms: Long, since: Long) = L("UNDERRUN").let { }
            override fun onAudioTrackInitialized(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, c: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) { L("NEW AUDIOTRACK ${c.sampleRate} ${c.encoding}") }
            override fun onPlaybackStateChanged(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, s: Int) { L("ETAT $s pos ${player.currentPosition}") }
            override fun onPlayerError(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, x: androidx.media3.common.PlaybackException) { L("ERREUR ${x.errorCodeName} ${x.cause}") }
            override fun onMediaItemTransition(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, m: MediaItem?, r: Int) { L("CHANGE $r " + desc()) }
        })
    }

    private val djTick = object : Runnable {
        override fun run() {
            runCatching { dj.tick() }.onFailure { android.util.Log.w("Sillon", "DJ mix", it) }
            handler.postDelayed(this, 500)
        }
    }

    private var ticks = 0
    private val periodicSave = object : Runnable {
        override fun run() {
            if (player.isPlaying) {
                saveQueue()
                // Where it is, on the server too every 20 s: another device picks it up from there
                if (++ticks % 2 == 0) saveQueueToServer()
            }
            handler.postDelayed(this, 10_000)
        }
    }

    /** The server keeps it too, to resume on another device. */
    private fun saveQueueToServer() {
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            .filter { !it.startsWith(CATALOG_PREFIX) && !it.startsWith(MIX_PREFIX) }
        val current = player.currentMediaItem?.mediaId ?: return
        if (current.startsWith(CATALOG_PREFIX) || current.startsWith(MIX_PREFIX) || ids.isEmpty()) return
        val pos = songPosition()
        val at = System.currentTimeMillis()
        // Counted as saved only once the server has it: a failed save must not hide another device's later music
        scope.launch(Dispatchers.IO) {
            runCatching { api.savePlayQueue(ids, current, pos) }
                .onSuccess { (application as SillonApp).settings.queueSavedAt = at }
                .onFailure { android.util.Log.w("Sillon", "savePlayQueue failed: ${it.message}") }
        }
    }

    /**
     * The next song comes from Apple Music: ask the server to fetch it now, so it starts at once when its
     * turn comes (opening its stream address starts the download on the server).
     */
    private fun prefetchNextCatalog() {
        val next = player.nextMediaItemIndex.takeIf { it >= 0 } ?: return
        val item = player.getMediaItemAt(next)
        if (!item.mediaId.startsWith(CATALOG_PREFIX)) return
        val uri = item.localConfiguration?.uri?.toString() ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                api.http.newCall(okhttp3.Request.Builder().url(uri).header("Range", "bytes=0-0").build()).execute().close()
            }
        }
    }

    /**
     * The buttons beside play/pause in Android Auto, the notification and the lock screen: shuffle and repeat
     * (their icon shows their state), then album and artist "à la suite".
     */
    private fun mediaButtons(): List<androidx.media3.session.CommandButton> {
        val shuffleOn = ::player.isInitialized && player.shuffleModeEnabled
        val repeat = if (::player.isInitialized) player.repeatMode else Player.REPEAT_MODE_OFF
        return listOf(
            androidx.media3.session.CommandButton.Builder(
                if (shuffleOn) androidx.media3.session.CommandButton.ICON_SHUFFLE_ON else androidx.media3.session.CommandButton.ICON_SHUFFLE_OFF)
                .setDisplayName(if (shuffleOn) "Aléatoire activé" else "Aléatoire").setSessionCommand(CMD_SHUFFLE).build(),
            androidx.media3.session.CommandButton.Builder(when (repeat) {
                Player.REPEAT_MODE_ONE -> androidx.media3.session.CommandButton.ICON_REPEAT_ONE
                Player.REPEAT_MODE_ALL -> androidx.media3.session.CommandButton.ICON_REPEAT_ALL
                else -> androidx.media3.session.CommandButton.ICON_REPEAT_OFF
            }).setDisplayName(when (repeat) {
                Player.REPEAT_MODE_ONE -> "Répéter ce titre"
                Player.REPEAT_MODE_ALL -> "Tout répéter"
                else -> "Répéter"
            }).setSessionCommand(CMD_REPEAT).build(),
            androidx.media3.session.CommandButton.Builder(
                if (currentFavorite) androidx.media3.session.CommandButton.ICON_HEART_FILLED else androidx.media3.session.CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (currentFavorite) "Dans les Favoris" else "Ajouter aux Favoris").setSessionCommand(CMD_FAVORITE).build(),
            androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_ALBUM)
                .setDisplayName("Album à la suite").setSessionCommand(CMD_ALBUM).build(),
            androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_ARTIST)
                .setDisplayName("Artiste à la suite").setSessionCommand(CMD_ARTIST).build(),
        )
    }

    // ---- the heart (car, notification, lock screen) ----

    /** The playing song's heart, from the favourites shared with the phone's screens. */
    private val currentFavorite: Boolean
        get() = ::player.isInitialized && player.currentMediaItem?.mediaId?.let { it in FavoriteStore.ids.value } == true

    /** A new song: its heart is checked with the server (a heart put on the PC shows here too). */
    private fun refreshFavorite() {
        refreshButtons()
        val id = player.currentMediaItem?.mediaId ?: return
        if (id.startsWith(CATALOG_PREFIX)) return
        scope.launch {
            if (!FavoriteStore.loaded) runCatching {
                kotlinx.coroutines.withContext(Dispatchers.IO) { api.starred() }
            }.onSuccess { list -> FavoriteStore.set(list.map { it.id }.toSet()) }
            val fav = runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { api.song(id).starred != null } }.getOrNull() ?: return@launch
            FavoriteStore.put(id, fav)
        }
    }

    /** Heart pressed: a library song goes in or out of Favoris; an Apple Music song gets its album downloaded. */
    private suspend fun toggleFavorite(): Boolean {
        val item = player.currentMediaItem ?: return false
        val t = item.toQueueTrack()
        if (t.isCatalog) {
            if (currentFavorite || t.albumId.isEmpty()) return true
            val f = runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { api.catalogFavorite(t) } }.getOrNull() ?: return false
            app.sillon.data.FavoriteWatch.requested(this, f.id)
            FavoriteStore.put(t.id, true)
        } else {
            val on = !currentFavorite
            FavoriteStore.put(t.id, on)
            runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { api.star(t.id, on) } }.getOrElse {
                FavoriteStore.put(t.id, !on)
                return false
            }
        }
        return true
    }

    private fun refreshButtons() {
        if (::session.isInitialized) session.setMediaButtonPreferences(mediaButtons())
    }

    private var prefetchJob: kotlinx.coroutines.Job? = null

    /**
     * The next 3 songs of the queue (in the playing order) are downloaded whole into the cache, one after the
     * other, while the network is there: a dead zone then does not cut the music. The song playing is left to
     * the player itself. Songs kept on the phone and Apple Music songs are skipped.
     */
    private fun prefetchAhead() {
        prefetchJob?.cancel()
        if (app.sillon.ui.MaState.activePlayer != null) return // the speaker plays: nothing to get ready here
        // Never allowed to stop the music: a queue being changed can give a position that is not valid yet
        val uris = runCatching {
            val timeline = player.currentTimeline
            val list = mutableListOf<android.net.Uri>()
            var i = player.currentMediaItemIndex
            if (timeline.isEmpty || i < 0 || i >= timeline.windowCount) return@runCatching list
            for (k in 0 until 3) {
                i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
                if (i == C.INDEX_UNSET || i < 0 || i >= player.mediaItemCount) break
                player.getMediaItemAt(i).localConfiguration?.uri?.takeIf { StreamCache.isLibraryStream(it) }?.let { list.add(it) }
            }
            list
        }.getOrElse { emptyList() }
        if (uris.isEmpty()) return
        prefetchJob = scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(2_000) // not while the person is skipping through songs
            for (uri in uris) {
                if (offline()) return@launch
                runCatching {
                    val writer = androidx.media3.datasource.cache.CacheWriter(
                        StreamCache.writer(this@PlaybackService, api.http), androidx.media3.datasource.DataSpec(uri), null, null)
                    val stop = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.invokeOnCompletion { writer.cancel() }
                    try { writer.cache() } finally { stop.dispose() }
                }
            }
        }
    }

    /** A library song counts as played once it has played 30 seconds. */
    private fun scheduleScrobble(item: MediaItem?) {
        val id = item?.mediaId ?: return
        if (id.startsWith(CATALOG_PREFIX) || id.startsWith(MIX_PREFIX)) return
        handler.postDelayed({
            if (player.currentMediaItem?.mediaId == id && player.currentPosition >= 25_000) {
                scope.launch(Dispatchers.IO) { runCatching { api.scrobble(id) } }
            }
        }, 30_000)
    }

    // ---- Android Auto and other controllers ----

    private fun browsable(id: String, title: String, subtitle: String? = null, art: String? = null,
                          mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, group: String? = null) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtist(subtitle)
                .setArtworkUri(art?.let { android.net.Uri.parse(it) })
                .setIsBrowsable(true).setIsPlayable(false).setMediaType(mediaType)
                // Android Auto shows items with the same group under one heading
                .setExtras(group?.let { Bundle().apply { putString(androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) } })
                .build()
        ).build()

    /** [numbers]: track numbers shown before the titles in the car (an album's list), as in Apple Music. */
    private fun playable(parent: String, tracks: List<QueueTrack>, numbers: List<Int>? = null): List<MediaItem> {
        lists[parent] = tracks
        tracks.forEach { known[it.id] = it }
        return tracks.mapIndexed { i, t ->
            val item = t.toMediaItem(api)
            val n = numbers?.getOrNull(i)?.takeIf { it > 0 } ?: return@mapIndexed item
            item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setTitle("$n. ${t.title}").setTrackNumber(n).build()).build()
        }
    }

    // ---- "Appareils": this phone seen and driven from the other Sillon apps (PC...) ----

    private val deviceName: String by lazy {
        android.provider.Settings.Global.getString(contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }

    private fun deviceState(): app.sillon.data.DeviceState {
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).toQueueTrack() }
        val cur = player.currentMediaItemIndex.coerceAtLeast(0)
        // At most 300 songs around the current one: enough to take the music over on another device
        val from = (cur - 50).coerceAtLeast(0)
        return app.sillon.data.DeviceState(
            track = player.currentMediaItem?.toQueueTrack(), isPlaying = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0), durationMs = player.duration.coerceAtLeast(0),
            queue = items.subList(from, minOf(items.size, from + 300)), index = cur - from, at = System.currentTimeMillis(),
        )
    }

    private fun reportDevice() {
        if (!(application as SillonApp).settings.isSignedIn) return
        val st = deviceState()
        val id = (application as SillonApp).settings.deviceId
        scope.launch(Dispatchers.IO) { runCatching { app.sillon.data.Devices.report(api, id, deviceName, st) } }
    }

    private fun linkDevice() {
        val settings = (application as SillonApp).settings
        // What this phone plays, every 5 s while it plays (20 s otherwise)
        scope.launch {
            while (true) {
                reportDevice()
                kotlinx.coroutines.delay(if (player.isPlaying) 5_000 else 20_000)
            }
        }
        // Commands from the other devices
        scope.launch(Dispatchers.IO) {
            while (true) {
                if (!settings.isSignedIn) { kotlinx.coroutines.delay(10_000); continue }
                runCatching { app.sillon.data.Devices.poll(api, settings.deviceId, deviceName) }
                    .onSuccess { cmds -> if (cmds.isNotEmpty()) kotlinx.coroutines.withContext(Dispatchers.Main) { cmds.forEach(::applyCommand); reportDevice() } }
                    .onFailure { kotlinx.coroutines.delay(if (offline()) 30_000 else 5_000) }
            }
        }
    }

    private fun applyCommand(c: app.sillon.data.DeviceCommand) {
        when (c.action) {
            "play" -> { if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
            "pause" -> player.pause()
            "next" -> player.seekToNextMediaItem()
            "previous" -> player.seekToPrevious()
            "seek" -> player.seekTo(c.positionMs)
            "load" -> if (c.queue.isNotEmpty()) {
                player.setMediaItems(c.queue.map { it.toMediaItem(api) }, c.index.coerceIn(0, c.queue.size - 1), c.positionMs)
                player.prepare()
                player.play()
            }
        }
    }

    // ---- without network: what is on the phone ----

    /** Network lost or back: Android Auto reloads its tabs, so it shows everything again, or only the phone's songs. */
    private fun watchNetwork() {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        var wasOffline = offline()
        val refresh = Runnable {
            val now = offline()
            if (now != wasOffline) {
                wasOffline = now
                if (!now) serverDownAt = 0L
                listOf(RECENT, PLAYLISTS, ALBUMS, ARTISTS).forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
            }
        }
        cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) { handler.post(refresh) }
            override fun onLost(network: android.net.Network) { handler.postDelayed(refresh, 500) }
        })
    }

    private val cache get() = (application as SillonApp).cache
    private var serverDownAt = 0L

    /** No network, or the server failed less than a minute ago: answer at once from the phone. */
    private fun offline(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val connected = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        return !connected || System.currentTimeMillis() - serverDownAt < 60_000
    }

    private suspend fun children(parentId: String): List<MediaItem> {
        if (!offline()) {
            runCatching { return onlineChildren(parentId) }
            if (parentId != ROOT) serverDownAt = System.currentTimeMillis()
        }
        return offlineChildren(parentId)
    }

    private fun phoneSongs(): List<QueueTrack> = app.sillon.data.Offline.tracks.values.toList()


    /**
     * Without network, Android Auto shows only what is on the phone, in the usual tabs (no special entry):
     * Récents = the songs on the phone, playlists seen before with their songs on the phone, their albums and artists.
     */
    private suspend fun offlineChildren(parentId: String): List<MediaItem> {
        val songs = phoneSongs()
        return when {
            parentId == ROOT -> onlineChildren(ROOT)
            parentId == RECENT || parentId == ON_PHONE -> playable(parentId, songs.reversed())
            parentId == PLAYLISTS ->
                cache.read("home-playlists", kotlinx.serialization.builtins.ListSerializer(app.sillon.data.Playlist.serializer())).orEmpty()
                    .mapNotNull { pl ->
                        val n = cache.read("playlist-${pl.id}", app.sillon.data.Playlist.serializer())?.entry
                            ?.count { app.sillon.data.Offline.has(it.id) } ?: 0
                        if (n == 0) null else browsable("pl:${pl.id}", pl.name, "$n titres", api.coverUrl(pl.id, 300), MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    }
            parentId == ALBUMS -> songs.groupBy { it.albumId }.filterKeys { it.isNotEmpty() }.map { (id, list) ->
                browsable("al:$id", list.first().album, list.first().artist, api.coverUrl(id, 300), MediaMetadata.MEDIA_TYPE_ALBUM)
            }
            parentId == ARTISTS -> songs.map { it.artist }.distinct().sorted().map {
                browsable("oar:$it", it, null, null, MediaMetadata.MEDIA_TYPE_ARTIST)
            }
            parentId.startsWith("pl:") -> playable(parentId,
                cache.read("playlist-${parentId.removePrefix("pl:")}", app.sillon.data.Playlist.serializer())?.entry.orEmpty()
                    .filter { app.sillon.data.Offline.has(it.id) }.map { it.toQueueTrack(true) })
            parentId.startsWith("al:") -> playable(parentId, songs.filter { it.albumId == parentId.removePrefix("al:") })
            parentId.startsWith("oar:") || parentId.startsWith("ar:") -> {
                val name = parentId.removePrefix("oar:")
                playable(parentId, songs.filter { it.artist == name })
            }
            else -> emptyList()
        }
    }

    private fun phoneSearch(query: String): List<QueueTrack> {
        val q = query.lowercase()
        return phoneSongs().filter { q in it.title.lowercase() || q in it.artist.lowercase() || q in it.album.lowercase() }
    }

    private suspend fun onlineChildren(parentId: String): List<MediaItem> = when {
        parentId == ROOT -> listOf(
            browsable(RECENT, "Récents", mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            browsable(PLAYLISTS, "Playlists", mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
            browsable(ALBUMS, "Albums", mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
            browsable(ARTISTS, "Artistes", mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
        )
        parentId == RECENT -> playable(RECENT, api.recent(40).map {
            if (it.kind == "catalog") QueueTrack(CATALOG_PREFIX + it.id, it.title, it.artist, it.album, it.albumId ?: "",
                appleArtwork(it.artwork), it.duration.toInt())
            else QueueTrack(it.id, it.title, it.artist, it.album, it.albumId ?: "", null, it.duration.toInt(), it.quality ?: "")
        })
        parentId == PLAYLISTS -> api.playlists().also {
            cache.write("home-playlists", kotlinx.serialization.builtins.ListSerializer(app.sillon.data.Playlist.serializer()), it)
        }.map {
            browsable("pl:${it.id}", it.name, "${it.songCount} titres", api.coverUrl(it.id, 300), MediaMetadata.MEDIA_TYPE_PLAYLIST)
        }
        parentId == ON_PHONE -> playable(parentId, phoneSongs().reversed())
        // Favourite albums first (no searching while driving), then the newest ones
        parentId == ALBUMS -> {
            val favs = runCatching { api.starredAlbums() }.getOrDefault(emptyList())
            val ids = favs.map { it.id }.toSet()
            favs.map {
                browsable("al:${it.id}", it.name, listOfNotNull(it.artist, qualityLabel(it.quality)).joinToString(" · "),
                    api.coverUrl(it.id, 300), MediaMetadata.MEDIA_TYPE_ALBUM, group = "Albums préférés")
            } + api.albumList("newest", 100).filter { it.id !in ids }.map {
                browsable("al:${it.id}", it.name, listOfNotNull(it.artist, qualityLabel(it.quality)).joinToString(" · "),
                    api.coverUrl(it.id, 300), MediaMetadata.MEDIA_TYPE_ALBUM, group = if (favs.isEmpty()) null else "Ajoutés récemment")
            }
        }
        parentId == ARTISTS -> api.artists().map {
            browsable("ar:${it.id}", it.name, null, api.coverUrl(it.id, 300), MediaMetadata.MEDIA_TYPE_ARTIST)
        }
        // Kept for the car without network (same key as the app's screens)
        parentId.startsWith("pl:") -> playable(parentId, api.playlist(parentId.removePrefix("pl:")).also {
            cache.write("playlist-${it.id}", app.sillon.data.Playlist.serializer(), it)
        }.entry.map { it.toQueueTrack(true) })
        parentId.startsWith("al:") -> api.album(parentId.removePrefix("al:")).song.let { songs ->
            playable(parentId, songs.map { it.toQueueTrack() }, songs.map { it.track })
        }
        parentId.startsWith("ar:") -> api.artist(parentId.removePrefix("ar:")).album.map {
            browsable("al:${it.id}", it.name, it.year.takeIf { y -> y > 0 }?.toString(), api.coverUrl(it.id, 300), MediaMetadata.MEDIA_TYPE_ALBUM)
        }
        else -> emptyList()
    }

    /** Rebuilds playable items (the stream address is not passed between app parts). */
    private suspend fun resolve(item: MediaItem): MediaItem {
        val seen = known[item.mediaId] ?: app.sillon.data.Offline.tracks[item.mediaId]
        // The song as the app sent it (its quality and technical line), completed with what is known of it
        if (item.mediaMetadata.title != null) {
            val t = item.toQueueTrack()
            return (if (seen != null && t.quality.isEmpty()) t.copy(quality = seen.quality, spec = t.spec.ifEmpty { seen.spec }) else t).toMediaItem(api)
        }
        seen?.let { return it.toMediaItem(api) }
        if (item.mediaId.startsWith(CATALOG_PREFIX)) return item
        app.sillon.data.Offline.tracks[item.mediaId]?.let { return it.toMediaItem(api) }
        return api.song(item.mediaId).toQueueTrack().also { known[it.id] = it }.toMediaItem(api)
    }

    /**
     * Album button: the playing song's album, in order, right after it. Artist button: all the artist's songs,
     * shuffled, right after it. Library songs only (not Apple Music ones).
     */
    private suspend fun queueAfterCurrent(kind: String): Boolean {
        val cur = player.currentMediaItem ?: return false
        if (cur.mediaId.startsWith(CATALOG_PREFIX)) return false
        val e = cur.mediaMetadata.extras
        val songs = kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (kind == "album") {
                val albumId = e?.getString(Extras.ALBUM_ID).orEmpty()
                if (albumId.isEmpty()) emptyList() else api.album(albumId).song
            } else {
                val artistId = e?.getString(Extras.ARTIST_ID).orEmpty()
                val name = cur.mediaMetadata.artist?.toString().orEmpty()
                val byId = runCatching { api.artist(artistId).album.flatMap { api.album(it.id).song } }.getOrDefault(emptyList())
                (byId.ifEmpty { api.search(name).songs.filter { it.artist.equals(name, true) } }).shuffled()
            }
        }.filter { it.id != cur.mediaId }
        if (songs.isEmpty()) return false
        player.addMediaItems(player.currentMediaItemIndex + 1, songs.map { it.toQueueTrack().toMediaItem(api) })
        return true
    }

    /**
     * One song put right after the one playing, or at the very end. With shuffle on too: the player alone would
     * slip it in at random, so its playing order is written again with the song at the place asked for.
     */
    private fun queueOne(track: QueueTrack, next: Boolean) {
        val count = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        val ended = player.playbackState == Player.STATE_ENDED
        // Mixed only when it was picked in a playlist
        val item = track.copy(mixable = track.mixable && !track.isCatalog).toMediaItem(api)
        known[track.id] = track
        if (count == 0) {
            player.setMediaItem(item)
            player.prepare()
            player.play()
            return
        }
        val timeline = player.currentTimeline
        val order = ArrayList<Int>(count + 1)
        var i = timeline.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET && order.size < count) { order += i; i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        val at = if (next) cur + 1 else count
        player.addMediaItem(at, item)
        if (order.size == count) {
            for (k in order.indices) if (order[k] >= at) order[k]++
            order.add(if (next) order.indexOf(cur) + 1 else count, at)
            player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order.toIntArray(), System.nanoTime()))
        }
        // The music had come to its end: it goes on with this song
        if (ended) { player.seekTo(at, 0); player.play() }
        prefetchNextCatalog()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            // Android Auto (or a car) connecting while the phone is idle: the PC's music, if it played since
            if (controller.packageName != packageName) scope.launch { takeOverFromServer() }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(CMD_ALBUM).add(CMD_ARTIST).add(CMD_SHUFFLE).add(CMD_REPEAT).add(CMD_FAVORITE).add(CMD_QUEUE).add(CMD_ORDER).build()
                ).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                     customCommand: androidx.media3.session.SessionCommand, args: Bundle):
            ListenableFuture<androidx.media3.session.SessionResult> = scope.future {
            when (customCommand.customAction) {
                CMD_FAVORITE.customAction -> {
                    val ok = toggleFavorite()
                    return@future androidx.media3.session.SessionResult(
                        if (ok) androidx.media3.session.SessionResult.RESULT_SUCCESS else androidx.media3.session.SessionError.ERROR_UNKNOWN)
                }
                CMD_QUEUE.customAction -> {
                    val ok = runCatching {
                        queueOne(kotlinx.serialization.json.Json.decodeFromString<QueueTrack>(args.getString("track")!!), args.getBoolean("next"))
                    }.onFailure { android.util.Log.w("Sillon", "queue", it) }.isSuccess
                    return@future androidx.media3.session.SessionResult(
                        if (ok) androidx.media3.session.SessionResult.RESULT_SUCCESS else androidx.media3.session.SessionError.ERROR_BAD_VALUE)
                }
                CMD_ORDER.customAction -> {
                    // Shuffle is on and a song was moved in the queue: the playing order as the person wants it
                    val order = args.getIntArray("order") ?: IntArray(0)
                    val ok = order.size == player.mediaItemCount && order.sorted() == order.indices.toList()
                    if (ok) player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
                    return@future androidx.media3.session.SessionResult(
                        if (ok) androidx.media3.session.SessionResult.RESULT_SUCCESS else androidx.media3.session.SessionError.ERROR_BAD_VALUE)
                }
                CMD_SHUFFLE.customAction -> {
                    player.shuffleModeEnabled = !player.shuffleModeEnabled
                    return@future androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
                }
                CMD_REPEAT.customAction -> {
                    player.repeatMode = when (player.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    return@future androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)
                }
            }
            val kind = if (customCommand.customAction == CMD_ALBUM.customAction) "album" else "artist"
            val ok = runCatching { queueAfterCurrent(kind) }.getOrDefault(false)
            androidx.media3.session.SessionResult(
                if (ok) androidx.media3.session.SessionResult.RESULT_SUCCESS else androidx.media3.session.SessionError.ERROR_BAD_VALUE)
        }

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?):
            ListenableFuture<LibraryResult<MediaItem>> =
            com.google.common.util.concurrent.Futures.immediateFuture(LibraryResult.ofItem(browsable(ROOT, "Sillon"), params))

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                                   page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            scope.future {
                runCatching { children(parentId) }.fold(
                    { all ->
                        val from = (page * pageSize).coerceAtMost(all.size)
                        val to = (from + pageSize).coerceAtMost(all.size)
                        LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
                    },
                    { LibraryResult.ofError(LibraryResult.RESULT_ERROR_IO) },
                )
            }

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String):
            ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            runCatching { LibraryResult.ofItem(resolve(MediaItem.Builder().setMediaId(mediaId).build()), null) }
                .getOrElse { LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) }
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?):
            ListenableFuture<LibraryResult<Void>> = scope.future {
            val count = runCatching { api.search(query).songs.size }.getOrElse { phoneSearch(query).size }
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                                       page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            scope.future {
                // Without network, the songs on the phone
                val items = runCatching { playable("search:$query", api.search(query).songs.map { it.toQueueTrack() }) }
                    .getOrElse { playable("search:$query", phoneSearch(query)) }
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }

        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>):
            ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.map { runCatching { resolve(it) }.getOrDefault(it) }.toMutableList()
        }

        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
                                     startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // Voice: "play <something> on Sillon"
            val query = mediaItems.singleOrNull()?.requestMetadata?.searchQuery
            if (query != null) {
                val found = runCatching { api.search(query).songs.map { it.toQueueTrack() } }.getOrDefault(emptyList())
                return@future MediaSession.MediaItemsWithStartPosition(found.map { it.toMediaItem(api) }, 0, C.TIME_UNSET)
            }
            // One song picked in the car from an album or playlist: play that list from the song
            val single = mediaItems.singleOrNull()
            if (single != null && single.mediaMetadata.title == null) {
                val list = lists.values.firstOrNull { l -> l.any { it.id == single.mediaId } }
                if (list != null) {
                    val idx = list.indexOfFirst { it.id == single.mediaId }
                    return@future MediaSession.MediaItemsWithStartPosition(list.map { it.toMediaItem(api) }, idx, C.TIME_UNSET)
                }
            }
            val resolved = mediaItems.map { runCatching { resolve(it) }.getOrDefault(it) }
            MediaSession.MediaItemsWithStartPosition(resolved, startIndex, startPositionMs)
        }

        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo):
            ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // The PC played since? Its queue is now the phone's (saved by takeOverFromServer)
            takeOverFromServer()
            val saved = store.load() ?: SavedQueue()
            MediaSession.MediaItemsWithStartPosition(saved.tracks.map { it.toMediaItem(api) },
                saved.index.coerceAtLeast(0), saved.positionMs)
        }
    }

    companion object {
        private const val PLACEHOLDER_ID = 4021
        private const val PLACEHOLDER_CHANNEL = "sillon_start"
        val CMD_ALBUM = androidx.media3.session.SessionCommand("sillon.album", Bundle.EMPTY)
        val CMD_ARTIST = androidx.media3.session.SessionCommand("sillon.artist", Bundle.EMPTY)
        val CMD_QUEUE = androidx.media3.session.SessionCommand("sillon.queue", Bundle.EMPTY)
        val CMD_ORDER = androidx.media3.session.SessionCommand("sillon.order", Bundle.EMPTY)
        val CMD_SHUFFLE = androidx.media3.session.SessionCommand("sillon.shuffle", Bundle.EMPTY)
        val CMD_FAVORITE = androidx.media3.session.SessionCommand("sillon.favorite", Bundle.EMPTY)
        val CMD_REPEAT = androidx.media3.session.SessionCommand("sillon.repeat", Bundle.EMPTY)
        const val ROOT = "root"
        const val RECENT = "recent"
        const val PLAYLISTS = "playlists"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        const val ON_PHONE = "on-phone"
    }
}
