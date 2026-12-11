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
 * the record stays for Hi-Res, a CD with the album cover printed on it for CD quality (the cassette is in Cassette).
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
