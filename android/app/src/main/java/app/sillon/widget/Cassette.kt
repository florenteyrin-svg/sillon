package app.sillon.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import app.sillon.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The cassette of Sillon, the same in the "objet" player and in the widget: a red shell, the album typed on top
 * with the album cover stuck on like a sticker, a white strip with the song written by hand, a wide window
 * where two big grey reels turn and the tape goes from the left one to the right one.
 *
 * Drawn in a 320 x 210 space. [body] draws everything but the reels (they turn: the player draws them each
 * frame with [reel], the widget turns two pictures of them over the body).
 */
object Cassette {
    const val W = 320f
    const val H = 210f
    const val LEFT_X = 86f
    const val RIGHT_X = 234f
    const val REEL_Y = 97f
    const val REEL_R = 40f
    private const val PACK_EMPTY = 42f
    private const val PACK_FULL = 64f

    class Info(val title: String, val artist: String, val album: String, val time: String)

    private var typed: Typeface? = null
    private var hand: Typeface? = null
    private fun fonts(context: Context) {
        if (typed == null) typed = runCatching { ResourcesCompat.getFont(context, R.font.sillon_specialelite) }.getOrNull() ?: Typeface.MONOSPACE
        if (hand == null) hand = runCatching { ResourcesCompat.getFont(context, R.font.sillon_permanentmarker) }.getOrNull() ?: Typeface.DEFAULT
    }

    private fun paint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.color = color }

    /** The cassette without its reels, [pxPerUnit] pixels for each unit of the 320 x 210 drawing. */
    fun body(context: Context, info: Info, art: Bitmap?, progress: Float, pxPerUnit: Float): Bitmap {
        val out = Bitmap.createBitmap((W * pxPerUnit).toInt().coerceAtLeast(1), (H * pxPerUnit).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(pxPerUnit, pxPerUnit)
        drawBody(c, context, info, art, progress)
        return out
    }

    fun drawBody(c: Canvas, context: Context, info: Info, art: Bitmap?, progress: Float) {
        fonts(context)
        val p = progress.coerceIn(0f, 1f)
        val shell = RectF(1f, 1f, W - 1f, H - 1f)
        val shellPath = Path().apply { addRoundRect(shell, 11f, 11f, Path.Direction.CW) }
        // Red plastic, lit from above
        c.drawPath(shellPath, paint(Color.BLACK).apply {
            shader = LinearGradient(0f, 0f, 0f, H, intArrayOf(0xFFB0302F.toInt(), 0xFF9A2627.toInt(), 0xFF821E21.toInt()), null, Shader.TileMode.CLAMP)
        })
        c.save()
        c.clipPath(shellPath)
        // Fine grain of the moulded plastic
        val grain = paint(0x0FFFFFFF)
        var y = 2f
        var row = 0
        while (y < H) {
            var x = if (row % 2 == 0) 2f else 4f
            while (x < W) { c.drawRect(x, y, x + 0.8f, y + 0.8f, grain); x += 4f }
            y += 2f; row++
        }
        c.restore()
        c.drawPath(shellPath, paint(0x55000000).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f })
        c.drawRoundRect(RectF(3f, 3f, W - 3f, H - 3f), 9f, 9f, paint(0x30FFFFFF).apply { style = Paint.Style.STROKE; strokeWidth = 1f })

        // The window: light grey, the tape wound on each side
        val window = RectF(10f, 52f, W - 10f, 142f)
        val windowPath = Path().apply { addRoundRect(window, 3f, 3f, Path.Direction.CW) }
        c.save()
        c.clipPath(windowPath)
        c.drawRect(window, paint(Color.BLACK).apply {
            shader = LinearGradient(0f, window.top, 0f, window.bottom, 0xFFD9DCDE.toInt(), 0xFFB7BCC0.toInt(), Shader.TileMode.CLAMP)
        })
        val tape = paint(0xFF3C3A3A.toInt())
        val left = PACK_FULL - (PACK_FULL - PACK_EMPTY) * p
        val right = PACK_EMPTY + (PACK_FULL - PACK_EMPTY) * p
        c.drawCircle(LEFT_X, REEL_Y, left, tape)
        c.drawCircle(RIGHT_X, REEL_Y, right, tape)
        // the wound tape shows faint rings
        val ring = paint(0x18FFFFFF).apply { style = Paint.Style.STROKE; strokeWidth = 0.6f }
        var r = REEL_R + 4f
        while (r < left) { c.drawCircle(LEFT_X, REEL_Y, r, ring); r += 5f }
        r = REEL_R + 4f
        while (r < right) { c.drawCircle(RIGHT_X, REEL_Y, r, ring); r += 5f }
        // the tape running down to the head, on both sides
        val line = paint(0xFF2E2C2C.toInt()).apply { strokeWidth = 1f }
        c.drawLine(LEFT_X - left, REEL_Y, 18f, window.bottom, line)
        c.drawLine(RIGHT_X + right, REEL_Y, W - 18f, window.bottom, line)
        // guides of the window
        val guide = paint(0x22000000).apply { strokeWidth = 0.8f }
        for (x in listOf(150f, 156f, 164f, 170f)) c.drawLine(x, window.top, x, window.bottom, guide)
        // the glass
        c.drawRect(window.left, window.top, window.right, window.top + 30f, paint(Color.BLACK).apply {
            shader = LinearGradient(0f, window.top, 0f, window.top + 30f, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
        c.restore()
        c.drawPath(windowPath, paint(0x66000000).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f })

        // Typed on top: the album, the time; TYPE I NORMAL
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5E6DD.toInt(); typeface = typed; textSize = 13f }
        // The album shortened if needed, never the time
        val time = if (info.time.isNotBlank()) " ...${info.time}" else ""
        val album = TextUtils.ellipsize(info.album.ifBlank { info.title }, ink, 186f - ink.measureText(time), TextUtils.TruncateAt.END).toString()
        c.drawText(album + time, 78f, 21f, ink)
        val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5E6DD.toInt(); typeface = typed; textSize = 6.2f }
        c.drawText("TYPE I", 272f, 14f, small)
        c.drawText("NORMAL", 272f, 21f, small)

        // The white strip: side A and the song, written by hand
        val strip = RectF(14f, 27f, W - 14f, 46f)
        c.drawRect(strip, paint(0xFFF7F1EA.toInt()))
        c.drawRect(strip.left, strip.bottom - 1f, strip.right, strip.bottom, paint(0x22000000))
        val side = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB0302F.toInt(); typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); textSize = 13f }
        c.drawText("A", strip.left + 8f, strip.bottom - 5f, side)
        val pen = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B3F8F.toInt(); typeface = hand; textSize = 11f; textAlign = Paint.Align.CENTER }
        val song = listOf(info.title, info.artist).filter { it.isNotBlank() }.joinToString(" – ").ifEmpty { "Sillon" }
        c.drawText(TextUtils.ellipsize(song, pen, 196f, TextUtils.TruncateAt.END).toString(), W / 2f - 6f, strip.bottom - 5f, pen)
        c.drawLine(strip.right - 46f, strip.bottom - 5f, strip.right - 8f, strip.bottom - 5f, paint(0x55000000).apply { strokeWidth = 0.6f })

        // The album cover, stuck on like a sticker, a little crooked
        c.save()
        c.rotate(-8f, 48f, 18f)
        val sticker = RectF(32f, 2f, 64f, 34f)
        c.drawRect(RectF(sticker.left + 1.5f, sticker.top + 2.5f, sticker.right + 1.5f, sticker.bottom + 2.5f), paint(0x55000000))
        c.drawRect(sticker, paint(0xFFFAF8F4.toInt()))
        val photo = RectF(sticker.left + 2f, sticker.top + 2f, sticker.right - 2f, sticker.bottom - 2f)
        if (art != null) {
            val side0 = min(art.width, art.height)
            c.drawBitmap(art, android.graphics.Rect((art.width - side0) / 2, (art.height - side0) / 2, (art.width + side0) / 2, (art.height + side0) / 2), photo, paint(Color.WHITE))
        } else {
            c.drawRect(photo, paint(0xFF2B3F8F.toInt()))
        }
        c.restore()

        // The lower part: fine grid, the holes for the head and the capstan
        val lower = Path().apply { moveTo(54f, H - 1f); lineTo(70f, 150f); lineTo(W - 70f, 150f); lineTo(W - 54f, H - 1f); close() }
        c.drawPath(lower, paint(0x22000000))
        c.save()
        c.clipPath(lower)
        val grid = paint(0x14FFFFFF).apply { strokeWidth = 0.5f }
        var g = 52f
        while (g < W - 50f) { c.drawLine(g, 150f, g, H, grid); g += 3f }
        g = 151f
        while (g < H) { c.drawLine(50f, g, W - 50f, g, grid); g += 3f }
        c.restore()
        c.drawPath(lower, paint(0x33000000).apply { style = Paint.Style.STROKE; strokeWidth = 1f })
        val hole = paint(0xFF1A0E0E.toInt())
        c.drawCircle(108f, 190f, 6f, hole); c.drawCircle(W - 108f, 190f, 6f, hole)
        c.drawRect(136f, 184f, 147f, 195f, hole); c.drawRect(W - 147f, 184f, W - 136f, 195f, hole)
        // embossed A
        val emboss = paint(0x30000000).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
        c.drawRect(16f, 162f, 40f, 186f, emboss)
        c.drawText("A", 22f, 182f, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30000000; textSize = 20f; typeface = Typeface.SERIF })

        // Screws
        for ((x, yy) in listOf(14f to 14f, W - 14f to 14f, 14f to H - 14f, W - 14f to H - 14f, W / 2f to 165f)) {
            c.drawCircle(x, yy, 5.5f, paint(0xFF2A1414.toInt()))
            c.drawCircle(x, yy, 4.2f, paint(0xFF4A2A2A.toInt()))
            c.drawLine(x - 2.6f, yy, x + 2.6f, yy, paint(0xFF1A0A0A.toInt()).apply { strokeWidth = 1.1f })
            c.drawLine(x, yy - 2.6f, x, yy + 2.6f, paint(0xFF1A0A0A.toInt()).apply { strokeWidth = 1.1f })
        }
    }

    /** One reel, turned by [angle] degrees: grey disc with a ring of holes, black hub with its teeth. */
    fun reel(c: Canvas, cx: Float, cy: Float, angle: Float) {
        c.save()
        c.rotate(angle, cx, cy)
        c.drawCircle(cx, cy, REEL_R, paint(0xFFA3A8AC.toInt()))
        c.drawCircle(cx, cy, REEL_R, paint(0xFF6E7377.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f })
        c.drawCircle(cx, cy, REEL_R - 4f, paint(0x33FFFFFF).apply { style = Paint.Style.STROKE; strokeWidth = 1f })
        val hole = paint(0xFF6A6F73.toInt())
        for (k in 0 until 12) {
            val a = Math.toRadians(k * 30.0)
            c.drawCircle(cx + 30f * cos(a).toFloat(), cy + 30f * sin(a).toFloat(), 4.4f, hole)
        }
        c.drawCircle(cx, cy, 22f, paint(0xFFB8BCC0.toInt()))
        c.drawCircle(cx, cy, 15f, paint(0xFF1B1B1C.toInt()))
        val tooth = paint(0xFFE8E8E6.toInt())
        for (k in 0 until 6) {
            c.save()
            c.rotate(k * 60f, cx, cy)
            c.drawRect(cx - 1.4f, cy - 12.5f, cx + 1.4f, cy - 7f, tooth)
            c.restore()
        }
        c.drawCircle(cx, cy, 3.6f, paint(0xFFF2F2F0.toInt()))
        c.restore()
    }
}
