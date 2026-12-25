package app.sillon.lock

import android.app.KeyguardManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.Surface
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.sillon.SillonApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Sillon – pochette": the wallpaper that shows the album being played on the lock screen, its animated cover
 * moving, and the photo chosen in the settings the rest of the time and on the home screen.
 * Nothing is drawn and no video is read while the screen is off or something covers the wallpaper.
 */
class LockWallpaper : WallpaperService() {
    override fun onCreateEngine(): Engine = CoverEngine()

    @OptIn(UnstableApi::class)
    inner class CoverEngine : Engine() {
        private val main = Handler(Looper.getMainLooper())
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val changed: () -> Unit = { photoStamp = -1L; refresh() }
        private var renderer: LockRenderer? = null
        private var width = 0
        private var height = 0
        private var shown: Any? = Unit // the cover, or "photo"
        private var photoStamp = -1L
        private var loading: Job? = null
        private var colors: WallpaperColors? = null

        private var exo: ExoPlayer? = null
        private var playing: String? = null
        private var none: String? = null // the last one the server did not have: not asked for again

        private val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action == Intent.ACTION_USER_PRESENT) awakeAt = 0
                refresh()
            }
        }

        // The phone's announcements (screen off, unlocked) may come seconds late, even in the wrong order: they only
        // make us look again, and what counts is the state of the screen at that moment.
        private var asleep = false
        private var awakeAt = 0L
        private val look = object : Runnable {
            override fun run() { refresh() }
        }

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            setTouchEventsEnabled(false)
            LockArt.listen(changed)
            ContextCompat.registerReceiver(this@LockWallpaper, screen, IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            val again = w != width || h != height
            width = w
            height = h
            val r = renderer ?: LockRenderer(holder.surface, { s -> main.post { surfaceReady(s) } }).also { renderer = it }
            r.resize(w, h)
            r.run(isVisible)
            if (again) shown = Unit
            refresh()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            stopVideo()
            renderer?.release()
            renderer = null
            videoSurface = null
            shown = Unit
            width = 0
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            renderer?.run(visible)
            main.removeCallbacks(sleep)
            if (visible) {
                refresh()
                exo?.playWhenReady = true
            } else {
                exo?.playWhenReady = false
                refresh() // screen off: the cover is made ready
                main.postDelayed(sleep, 20_000) // lets the video decoder go
            }
        }

        private val sleep = Runnable { stopVideo() }

        override fun onDestroy() {
            main.removeCallbacksAndMessages(null)
            LockArt.forget(changed)
            runCatching { unregisterReceiver(screen) }
            stopVideo()
            scope.cancel()
            super.onDestroy()
        }

        override fun onComputeColors(): WallpaperColors? = colors

        /** The cover belongs on the lock screen; the same wallpaper may also be the home screen's. */
        private fun onLockScreen(): Boolean {
            if (isPreview) return true
            if (Build.VERSION.SDK_INT >= 34 && wallpaperFlags == WallpaperManager.FLAG_LOCK) return true
            val now = SystemClock.uptimeMillis()
            if (!(getSystemService(POWER_SERVICE) as PowerManager).isInteractive) { // the lock screen is what comes next
                asleep = true
                return true
            }
            if (asleep) { asleep = false; awakeAt = now }
            if ((getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked) return true
            // It says it is locked only a moment after the screen comes on
            return awakeAt != 0L && now - awakeAt < 1500
        }

        private fun refresh() {
            val r = renderer ?: return
            if (width == 0) return
            LockArt.check(this@LockWallpaper)
            val c = LockArt.cover.takeIf { onLockScreen() }
            main.removeCallbacks(look)
            if (c != null && isVisible && !isPreview) main.postDelayed(look, 400) // unlocked meanwhile?
            val stamp = LockArt.photoFile(this@LockWallpaper).lastModified()
            val want: Any = c?.art ?: "photo"
            if (want != shown || (c == null && stamp != photoStamp)) {
                shown = want
                photoStamp = stamp
                stopVideo()
                loading?.cancel()
                val w = width
                val h = height
                loading = scope.launch {
                    val art = c?.let { LockArt.artwork(this@LockWallpaper, it) }
                    val back = withContext(Dispatchers.Default) {
                        if (art != null) LockArt.backdrop(art, w, h) else photo(w, h, stamp)
                    }
                    r.show(back, art)
                    tell(art ?: back)
                    if (art == null && c != null) shown = Unit // no network: tried again when the screen comes back on
                    video()
                }
            } else video()
        }

        // Kept ready, so that it is back as soon as the phone is unlocked
        private var photo: Bitmap? = null
        private var photoOf = -1L

        private fun photo(w: Int, h: Int, stamp: Long): Bitmap {
            photo?.let { if (photoOf == stamp && it.width == w && it.height == h) return it }
            return LockArt.photo(this@LockWallpaper, w, h).also { photo = it; photoOf = stamp }
        }

        /** Lets the system choose a clock that can be read over the picture. */
        private fun tell(b: Bitmap) {
            if (Build.VERSION.SDK_INT < 27) return
            colors = runCatching { WallpaperColors.fromBitmap(b) }.getOrNull()
            notifyColorsChanged()
        }

        // ---- the animated cover

        private var videoSurface: Surface? = null

        private fun surfaceReady(s: Surface) {
            videoSurface = s
            exo?.setVideoSurface(s)
            video()
        }

        private fun video() {
            if (loading?.isActive == true && exo == null && shown == Unit) return
            val url = LockArt.cover?.takeIf { it.art == shown }?.video
            val s = videoSurface
            if (url == null || s == null || !isVisible) { if (url == null) stopVideo(); return }
            if (playing == url || url == none) return
            stopVideo()
            playing = url
            val app = application as SillonApp
            exo = ExoPlayer.Builder(this@LockWallpaper)
                .setMediaSourceFactory(DefaultMediaSourceFactory(CacheDataSource.Factory()
                    .setCache(cache(this@LockWallpaper))
                    .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(app.api.http))
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)))
                .build().apply {
                    volume = 0f
                    // Pictures only: it must not touch the sound of the music
                    trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
                    repeatMode = Player.REPEAT_MODE_ONE
                    addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() { renderer?.video(true) }
                        // Most albums have none: the still cover stays
                        override fun onPlayerError(error: PlaybackException) {
                            if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) none = url
                            renderer?.video(false)
                        }
                    })
                    setVideoSurface(s)
                    setMediaItem(MediaItem.fromUri(Uri.parse(url)))
                    prepare()
                    playWhenReady = true
                }
        }

        private fun stopVideo() {
            exo?.release()
            exo = null
            playing = null
            renderer?.video(false)
        }
    }

    @UnstableApi
    companion object {
        private var videos: SimpleCache? = null

        /** The videos turn in a loop: read once from the server, then from the phone (300 MB, the oldest leaves first). */
        @Synchronized
        private fun cache(c: Context): SimpleCache = videos ?: SimpleCache(File(c.applicationContext.cacheDir, "lock_videos"),
            LeastRecentlyUsedCacheEvictor(300L * 1024 * 1024), StandaloneDatabaseProvider(c.applicationContext)).also { videos = it }

        /** Where our wallpaper is in use: on the lock screen, on the home screen. */
        fun inUse(c: Context): Pair<Boolean, Boolean> {
            val wm = WallpaperManager.getInstance(c)
            fun ours(which: Int) = runCatching {
                (if (Build.VERSION.SDK_INT >= 34) wm.getWallpaperInfo(which) else wm.wallpaperInfo)?.packageName == c.packageName
            }.getOrDefault(false)
            val home = ours(WallpaperManager.FLAG_SYSTEM)
            val lock = if (Build.VERSION.SDK_INT >= 34) ours(WallpaperManager.FLAG_LOCK)
                else home && runCatching { wm.getWallpaperId(WallpaperManager.FLAG_LOCK) < 0 }.getOrDefault(true)
            // One wallpaper for both screens: some versions only give it as the home screen's
            val both = home && runCatching { wm.getWallpaperId(WallpaperManager.FLAG_LOCK) < 0 }.getOrDefault(false)
            return Pair(lock || both, home)
        }
    }
}
