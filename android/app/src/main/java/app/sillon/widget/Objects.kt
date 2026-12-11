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
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import app.sillon.R

/*
 * The CD and the cassette of the home screen widget, drawn like the ones of the "objet" player:
 * the record stays for Hi-Res, a CD with the album cover printed on it for CD quality, a cassette for the rest.
 */

private fun paint(color: Int = Color.BLACK) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.color = color }

/** The face of the CD, [sizePx] wide: the cover printed on a silver disc, or a plain silver disc without one. */
internal fun cdFace(art: Bitmap?, sizePx: Int): Bitmap {
    val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val r = sizePx / 2f
    c.drawCircle(r, r, r, paint().apply {
        shader = SweepGradient(r, r, intArrayOf(
            0xFFE9ECEF.toInt(), 0xFFFBE6F3.toInt(), 0xFFDFF3FF.toInt(), 0xFFF2F9E3.toInt(), 0xFFE9ECEF.toInt(), 0xFFCFD3D8.toInt(),
            0xFFF6E1F6.toInt(), 0xFFD9F1FF.toInt(), 0xFFEEF8D8.toInt(), 0xFFE9ECEF.toInt(), 0xFFD7DADF.toInt(), 0xFFE9ECEF.toInt()), null)
    })
    if (art != null) {
        val scaled = Bitmap.createScaledBitmap(art, sizePx, sizePx, true)
        c.drawCircle(r, r, r * 0.985f, paint().apply { shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) })
    } else {
        // Plain disc: a printed name, so the turn shows
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF55595F.toInt(); textSize = r * 0.16f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.06f
        }
        c.drawText("SILLON", r * 0.34f, r * 0.62f, text)
        text.apply { textSize = r * 0.065f; color = 0xFF6A6E74.toInt(); typeface = Typeface.DEFAULT; letterSpacing = 0.12f }
        c.drawText("COMPACT DISC · DIGITAL AUDIO", r * 0.34f, r * 0.74f, text)
    }
    c.drawCircle(r, r, r - 0.5f, paint(0x40000000).apply { style = Paint.Style.STROKE; strokeWidth = 1f })
    return out
}

/** The light over the CD, which does not turn with it: rainbow sheen, clear plastic ring, the hub and its hole. */
internal fun cdOverlay(printed: Boolean, sizePx: Int): Bitmap {
    val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val r = sizePx / 2f
    if (printed) {
        c.drawCircle(r, r, r, paint().apply {
            shader = SweepGradient(r, r, intArrayOf(0x00FFFFFF, 0x40F5C8E8, 0x40C6E9FF, 0x00FFFFFF, 0x00FFFFFF, 0x38E8F7C3, 0x40F0D2F6, 0x00FFFFFF), null)
        })
        c.drawCircle(r, r, r * 0.3f, paint(0xD9CFD3D8.toInt()))
        c.drawCircle(r, r, r * 0.3f, paint(0x66FFFFFF).apply { style = Paint.Style.STROKE; strokeWidth = r * 0.012f })
        c.drawCircle(r, r, r * (1 - 0.015f), paint(0xFFB9BDC2.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = r * 0.03f })
    }
    c.drawCircle(r, r, r, paint().apply {
        shader = LinearGradient(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), intArrayOf(0x30FFFFFF, 0x00FFFFFF, 0x14000000, 0x00000000),
            floatArrayOf(0f, 0.45f, 0.75f, 1f), Shader.TileMode.CLAMP)
    })
    c.drawCircle(r, r, r * 0.16f, paint(0xFFD9DCE0.toInt()))
    c.drawCircle(r, r, r * 0.115f, paint(0xFF9BA0A6.toInt()))
    c.drawCircle(r, r, r * 0.075f, paint(0xFF0F0F10.toInt()))
    return out
}

/**
 * The cassette, 136 x 88 dp drawn at [scale] pixels per dp: amber body, a hand-written label with the song,
 * and the tape wound from the left reel to the right one as the song goes ([progress] 0..1).
 * The reel hubs are separate views over it (they turn), at (34, 39) and (102, 39) dp.
 */
internal fun tapeBody(context: Context, title: String, artist: String, progress: Float, scale: Float): Bitmap {
    val w = 136f; val h = 88f
    val out = Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.scale(scale, scale)
    val body = RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f)
    c.drawRoundRect(body, 6f, 6f, paint().apply {
        shader = LinearGradient(0f, 0f, w, h, 0xF5E08A3C.toInt(), 0xF5B4561A.toInt(), Shader.TileMode.CLAMP)
    })
    c.save()
    c.clipPath(Path().apply { addRoundRect(body, 6f, 6f, Path.Direction.CW) })
    val rib = paint(0x10FFFFFF)
    var x = 0f; while (x < w) { c.drawRect(x, 0f, x + 0.4f, h, rib); x += 3f }
    c.restore()
    c.drawRoundRect(body, 6f, 6f, paint(0x80FFAA5A.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = 1f })

    // The label, written by hand
    val label = RectF(6f, 5f, w - 6f, 19f)
    c.drawRoundRect(label, 1.5f, 1.5f, paint(0xFFF6F1E7.toInt()))
    c.drawRect(6f, 16.5f, w - 6f, 17.3f, paint(0xFFE5484D.toInt()))
    val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1D3C8F.toInt(); textSize = 7.5f
        typeface = runCatching { ResourcesCompat.getFont(context, R.font.sillon_permanentmarker) }.getOrNull() ?: Typeface.DEFAULT_BOLD
    }
    val line = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" – ").ifEmpty { "Sillon" }
    val shown = TextUtils.ellipsize(line, ink, label.width() - 8f, TextUtils.TruncateAt.END).toString()
    c.drawText(shown, label.left + 4f, label.top + 9.6f, ink)

    // The window, with the tape left on each reel
    val window = RectF(19f, 25f, w - 19f, 53f)
    val windowPath = Path().apply { addRoundRect(window, 14f, 14f, Path.Direction.CW) }
    c.save()
    c.clipPath(windowPath)
    c.drawRect(window, paint(0xE61E0F05.toInt()))
    val big = 17f; val small = 10f; val p = progress.coerceIn(0f, 1f)
    val tape = paint(0xFF3A2312.toInt())
    c.drawCircle(34f, 39f, big - (big - small) * p, tape)
    c.drawCircle(w - 34f, 39f, small + (big - small) * p, tape)
    c.restore()
    c.drawPath(windowPath, paint(0x66FFBE78).apply { style = Paint.Style.STROKE; strokeWidth = 0.8f })

    // Bottom part with the tape holes, and the screws
    c.drawRoundRect(RectF(26f, h - 14f, w - 26f, h), 3.5f, 3.5f, paint(0x99A0460A.toInt()))
    val dark = paint(0xFF1A0D05.toInt())
    c.drawCircle(37f, h - 6f, 2.1f, dark); c.drawCircle(w - 37f, h - 6f, 2.1f, dark)
    val screw = paint(0xFFD7CBB8.toInt())
    c.drawCircle(5f, h - 5f, 1.6f, screw); c.drawCircle(w - 5f, h - 5f, 1.6f, screw)
    c.drawCircle(w / 2f, 63f, 1.6f, screw)
    return out
}
