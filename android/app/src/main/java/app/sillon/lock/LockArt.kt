package app.sillon.lock

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import app.sillon.SillonApp
import app.sillon.data.SillonApi
import app.sillon.player.isTransition
import app.sillon.player.toQueueTrack
import app.sillon.ui.CoverFx
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The album being played, for the lock screen. Two ways to show it:
 *  - the live wallpaper (LockWallpaper): the animated covers move. Android only lets the user choose it, once;
 *  - a still picture set as the lock screen's wallpaper at each album, for phones that refuse the first one.
 * When the music has stopped, the photo chosen in the settings comes back.
 */
object LockArt {
    /** [art]: addresses to try, the best first. [video]: the animated cover, if there may be one. */
    data class Cover(val art: List<String>, val video: String?)

    private const val TAG = "SillonLock"
    private const val AFTER_PAUSE_MS = 10_000L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listeners = LinkedHashSet<() -> Unit>()

    /** What to show now, or null for the photo. */
    var cover: Cover? = null
        private set

    fun listen(l: () -> Unit) { listeners += l }
    fun forget(l: () -> Unit) { listeners -= l }

    private fun show(context: Context, c: Cover?) {
        if (c == cover) return
        cover = c
        listeners.toList().forEach { it() }
        Still.changed(context)
    }

    // ---- following the music

    private var player: Player? = null
    private var follower: Player.Listener? = null
    private var album: String? = null
    private var finding: Job? = null
    private var pausedAt = 0L // on the clock that goes on while the phone sleeps; 0 while the music plays

    /** The delay after a pause does not run while the phone sleeps: looked at again when the screen comes on. */
    fun check(context: Context) {
        if (pausedAt != 0L && cover != null && android.os.SystemClock.elapsedRealtime() - pausedAt >= AFTER_PAUSE_MS) stop(context.applicationContext)
    }

    private val wake = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) = check(c)
    }

    fun attach(context: Context, p: Player, api: SillonApi) {
        val app = context.applicationContext
        CoverFx.load((app as SillonApp).settings)
        val l = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                // The wallpaper must never take the music down with it
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED))
                    runCatching { follow(app, player, api) }.onFailure { Log.w(TAG, "follow", it) }
            }
        }
        p.addListener(l)
        player = p
        follower = l
        androidx.core.content.ContextCompat.registerReceiver(app, wake, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_ON); addAction(android.content.Intent.ACTION_USER_PRESENT)
        }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun detach(context: Context) {
        follower?.let { player?.removeListener(it) }
        runCatching { context.applicationContext.unregisterReceiver(wake) }
        player = null
        follower = null
        stop(context.applicationContext)
    }

    private fun stop(app: Context) {
        main.removeCallbacksAndMessages(null)
        finding?.cancel()
        album = null
        pausedAt = 0
        show(app, null)
    }

    private fun follow(app: Context, p: Player, api: SillonApi) {
        if (!p.playWhenReady || p.playbackState == Player.STATE_ENDED || p.playbackState == Player.STATE_IDLE) {
            // Paused: the cover stays a moment, the music often goes on
            if (pausedAt == 0L) pausedAt = android.os.SystemClock.elapsedRealtime()
            if (cover != null && !main.hasMessages(0)) main.sendMessageDelayed(android.os.Message.obtain(main) { stop(app) }.apply { what = 0 }, AFTER_PAUSE_MS)
            return
        }
        main.removeCallbacksAndMessages(null)
        pausedAt = 0
        val item = p.currentMediaItem ?: return
        if (item.isTransition) return // a DJ transition: the next song comes in a moment
        val t = item.toQueueTrack()
        val key = t.albumId.ifEmpty { t.id }
        if (key == album && (cover != null || finding?.isActive == true)) return
        album = key
        finding?.cancel()
        val usual = item.mediaMetadata.artworkUri?.toString()
        val large = if (t.isCatalog) usual?.replace("600x600", "1200x1200")
            else api.coverUrl(if (t.albumId.startsWith("al-")) t.albumId else t.id, 1200)
        val art = listOfNotNull(large, usual).distinct()
        if (art.isEmpty()) { show(app, null); return }
        val withVideo = CoverFx.videoAllowed(app)
        finding = scope.launch {
            val video = when {
                !withVideo -> null
                !t.isCatalog -> api.animatedCoverUrl(t.albumId.takeIf { it.startsWith("al-") } ?: t.id)
                t.albumId.isEmpty() -> null
                else -> {
                    show(app, Cover(art, null)) // the still cover while Apple is asked
                    runCatching { api.catalogAlbum(t.albumId)?.animatedVideo }.getOrNull()?.takeIf { it.isNotEmpty() }
                }
            }
            show(app, Cover(art, video))
        }
    }

    // ---- pictures

    suspend fun artwork(context: Context, c: Cover): Bitmap? {
        for (url in c.art) {
            val b = runCatching {
                SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(url).size(1200).allowHardware(false).build()).image?.toBitmap()
            }.getOrNull()
            if (b != null) return b
        }
        return null
    }

    /** The cover's colours, very soft and a little dark, filling a whole screen of this shape. */
    fun backdrop(art: Bitmap, w: Int, h: Int): Bitmap {
        val sw = 60
        val sh = (sw * h.toFloat() / w).roundToInt().coerceIn(20, 200)
        var b = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        // First very small, so that nothing of the drawing is left, only its colours
        val tiny = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(art, 96, 96, true), 24, 24, true)
        fill(Canvas(b), tiny, sw, sh)
        repeat(3) { blur(b, 7) }
        b = Bitmap.createScaledBitmap(b, sw * 5, sh * 5, true).copy(Bitmap.Config.ARGB_8888, true)
        repeat(2) { blur(b, 6) }
        Canvas(b).drawColor(Color.argb(70, 0, 0, 0))
        return b
    }

    /** Draws the picture over the whole canvas, cut on the sides or at the top to keep its shape. */
    fun fill(c: Canvas, b: Bitmap, w: Int, h: Int) {
        val k = max(w.toFloat() / b.width, h.toFloat() / b.height)
        c.drawBitmap(b, Matrix().apply { setScale(k, k); postTranslate((w - b.width * k) / 2, (h - b.height * k) / 2) },
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    }

    /** A box blur in both directions, in place. */
    private fun blur(b: Bitmap, r: Int) {
        val w = b.width; val h = b.height
        val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        val out = IntArray(w * h)
        fun pass(n: Int, lines: Int, step: Int, line: Int, from: IntArray, to: IntArray) {
            val d = 2 * r + 1
            for (l in 0 until lines) {
                val o = l * line
                var red = 0; var green = 0; var blue = 0
                for (i in -r..r) { val p = from[o + i.coerceIn(0, n - 1) * step]; red += p shr 16 and 255; green += p shr 8 and 255; blue += p and 255 }
                for (i in 0 until n) {
                    to[o + i * step] = Color.rgb(red / d, green / d, blue / d)
                    val a = from[o + min(i + r + 1, n - 1) * step]; val z = from[o + max(i - r, 0) * step]
                    red += (a shr 16 and 255) - (z shr 16 and 255); green += (a shr 8 and 255) - (z shr 8 and 255); blue += (a and 255) - (z and 255)
                }
            }
        }
        pass(w, h, 1, w, px, out)
        pass(h, w, w, 1, out, px)
        b.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** How much of the cover melts into the backdrop, at the top and the bottom. */
    const val FADE = 0.16f

    /** The whole picture of the lock screen, for the still wallpaper. */
    private fun compose(art: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        fill(c, backdrop(art, w, h), w, h)
        val side = min(w, h)
        val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        Canvas(square).apply {
            fill(this, art, side, side)
            val s = side.toFloat()
            val stops = floatArrayOf(0f, FADE, 1 - FADE, 1f)
            val shades = intArrayOf(0, Color.BLACK, Color.BLACK, 0)
            val p = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
            p.shader = if (h >= w) LinearGradient(0f, 0f, 0f, s, shades, stops, Shader.TileMode.CLAMP)
                else LinearGradient(0f, 0f, s, 0f, shades, stops, Shader.TileMode.CLAMP)
            drawRect(0f, 0f, s, s, p)
        }
        c.drawBitmap(square, (w - side) / 2f, (h - side) / 2f, null)
        return out
    }

    // ---- the photo shown without music

    fun photoFile(context: Context) = File(context.filesDir, "lock_photo.jpg")

    /** Keeps a copy of the picture chosen, turned the right way and no larger than needed. */
    suspend fun setPhoto(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val b = if (Build.VERSION.SDK_INT >= 28) {
                android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                    d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val k = 3200f / max(info.size.width, info.size.height)
                    if (k < 1) d.setTargetSize((info.size.width * k).roundToInt().coerceAtLeast(1), (info.size.height * k).roundToInt().coerceAtLeast(1))
                }
            } else {
                context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 })!! }
            }
            val tmp = File(context.filesDir, "lock_photo.tmp")
            tmp.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 93, it) }
            check(tmp.renameTo(photoFile(context)))
        }.onFailure { Log.w(TAG, "photo", it) }.isSuccess.also { ok ->
            if (ok) withContext(Dispatchers.Main) { listeners.toList().forEach { it() } }
        }
    }

    /** The photo filling a screen of this size, or plain dark colours when none was chosen. */
    fun photo(context: Context, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val f = photoFile(context)
        val b = if (f.isFile) runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() else null
        if (b != null) fill(c, b, w, h)
        else c.drawRect(Rect(0, 0, w, h), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(0x2A, 0x20, 0x3A), Color.rgb(0x0D, 0x0B, 0x12), Shader.TileMode.CLAMP)
        })
        return out
    }

    // ---- the still wallpaper

    object Still {
        private var job: Job? = null

        fun isOn(context: Context) = settings(context).get("lockStill", "0") == "1"

        fun turn(context: Context, on: Boolean) {
            settings(context).put("lockStill", if (on) "1" else "0")
            changed(context.applicationContext)
        }

        /** The live wallpaper has just taken the lock screen: nothing more is put there, not even the photo. */
        fun giveWay(context: Context) {
            job?.cancel()
            settings(context).put("lockStill", "0")
            settings(context).put("lockShown", "")
        }

        /** The phone did not let the last cover be put there. */
        var refused by androidx.compose.runtime.mutableStateOf(false)
            private set

        private fun settings(context: Context) = (context.applicationContext as SillonApp).settings

        /** The app was closed for good while a cover was on the lock screen: the photo comes back. */
        fun repair(context: Context) { if (cover == null) changed(context.applicationContext) }

        fun changed(context: Context) {
            job?.cancel()
            job = scope.launch {
                delay(1200) // skipping songs quickly: only the last one counts
                val c = cover
                val s = settings(context)
                val shown = s.get("lockShown", "")
                val on = isOn(context)
                val wanted = if (on && c != null) c.art.first() else ""
                if (wanted == shown) return@launch
                val m = context.resources.displayMetrics
                val real = android.graphics.Point()
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getRealSize(real)
                val w = min(real.x, real.y).takeIf { it > 0 } ?: min(m.widthPixels, m.heightPixels)
                val h = max(real.x, real.y).takeIf { it > 0 } ?: max(m.widthPixels, m.heightPixels)
                val art = if (wanted.isEmpty()) null else artwork(context, c!!) ?: return@launch
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val wm = WallpaperManager.getInstance(context)
                        when {
                            art != null -> wm.setBitmap(compose(art, w, h), null, false, WallpaperManager.FLAG_LOCK)
                            photoFile(context).isFile -> wm.setBitmap(photo(context, w, h), null, false, WallpaperManager.FLAG_LOCK)
                            else -> wm.clear(WallpaperManager.FLAG_LOCK)
                        }
                    }.onFailure { Log.w(TAG, "still wallpaper refused", it) }.isSuccess
                }
                refused = !ok
                if (ok) s.put("lockShown", wanted)
            }
        }
    }
}
