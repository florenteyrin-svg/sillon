package app.sillon.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.sillon.data.SpectrumInfo
import app.sillon.player.QueueTrack
import coil3.compose.AsyncImage
import java.util.Locale

/** The song's spectrogram, over the player: what the file really holds, with the server's opinion. */
@Composable
fun SpectrumDialog(t: QueueTrack, onClose: () -> Unit) {
    val ctx = LocalApp.current
    var info by remember(t.id) { mutableStateOf<SpectrumInfo?>(null) }
    var error by remember(t.id) { mutableStateOf<String?>(null) }
    var attempt by remember(t.id) { mutableIntStateOf(0) }
    LaunchedEffect(t.id, attempt) {
        error = null
        try {
            info = ctx.api.spectrum(t.id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Serveur injoignable"
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF101014)).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.artist, color = Soft, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fermer", tint = Color.White) }
            }
            val i = info
            when {
                i != null -> Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Spectrogram(i, ctx.api.spectrumImageUrl(t.id, i.version))
                    Verdict(i)
                }
                error != null -> Waiting {
                    Text("Spectre indisponible : $error", color = Color.White, textAlign = TextAlign.Center)
                    TextButton(onClick = { attempt++ }) { Text("Réessayer") }
                }
                else -> Waiting {
                    CircularProgressIndicator()
                    Text("Le serveur analyse le titre en entier…", color = Soft, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

private val Soft = Color(0xFFA6A6B0)

@Composable
private fun Waiting(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { content() }
}

/** The picture between its scales: frequencies on the left, time below, a dashed line where the music stops. */
@Composable
private fun Spectrogram(i: SpectrumInfo, url: String) {
    val measurer = rememberTextMeasurer()
    val label = TextStyle(color = Soft, fontSize = 11.sp)
    val left = 46.dp
    val bottom = 24.dp
    Box(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 16.dp).height(340.dp)) {
        AsyncImage(url, "Spectre", Modifier.fillMaxSize().padding(start = left, bottom = bottom).background(Color.Black), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) {
            val x0 = left.toPx()
            val h = size.height - bottom.toPx()
            val w = size.width - x0
            if (i.maxHz > 0) {
                val step = when { i.maxHz <= 24_000 -> 5_000; i.maxHz <= 48_000 -> 10_000; else -> 20_000 }
                for (f in 0..i.maxHz step step) {
                    val y = h * (1f - f / i.maxHz.toFloat())
                    val m = measurer.measure(if (f == 0) "0" else "${f / 1000} kHz", label)
                    drawText(m, topLeft = Offset(x0 - m.size.width - 6.dp.toPx(), (y - m.size.height / 2f).coerceIn(0f, h - m.size.height)))
                    if (f > 0) drawLine(Color.White.copy(alpha = 0.14f), Offset(x0, y), Offset(size.width, y))
                }
                if (i.cutoffHz in 1 until i.maxHz - 1000) {
                    val y = h * (1f - i.cutoffHz / i.maxHz.toFloat())
                    drawLine(Color.White, Offset(x0, y), Offset(size.width, y), 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx())))
                    val m = measurer.measure(khz(i.cutoffHz), label.copy(color = Color.White, fontWeight = FontWeight.SemiBold))
                    val above = y - m.size.height - 3.dp.toPx()
                    drawText(m, topLeft = Offset(size.width - m.size.width - 6.dp.toPx(), if (above >= 0) above else y + 3.dp.toPx()))
                }
            }
            for (k in 0..4) {
                val s = (i.duration * k / 4).toInt()
                val m = measurer.measure("%d:%02d".format(s / 60, s % 60), label)
                drawText(m, topLeft = Offset((x0 + w * k / 4 - m.size.width / 2f).coerceIn(x0, size.width - m.size.width), h + 5.dp.toPx()))
            }
        }
    }
}

@Composable
private fun Verdict(i: SpectrumInfo) {
    val color = when (i.level) { "good" -> Color(0xFF4CC38A); "doubt" -> Color(0xFFF0A93B); "bad" -> Color(0xFFF2555A); else -> Color(0xFF8AB4F8) }
    Column(Modifier.fillMaxWidth().padding(16.dp).background(Color(0xFF1C1C22), RoundedCornerShape(14.dp)).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(10.dp).background(color, CircleShape))
            Text(i.verdict, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Text(i.detail, color = Color(0xFFDCDCE2), fontSize = 15.sp, lineHeight = 21.sp)
        Text(listOfNotNull(i.codec.ifEmpty { null }, i.bitDepth.takeIf { it > 0 && i.lossless }?.let { "$it bits" }, khz(i.sampleRate),
            i.bitrate.takeIf { it > 0 }?.let { "$it kb/s" }).joinToString(" · "), color = Soft, fontSize = 13.sp)
        Text("Avis automatique, d'après l'image : il aide à repérer un faux, il ne le prouve pas.", color = Soft, fontSize = 12.sp)
    }
}

private fun khz(hz: Int): String = String.format(Locale.FRENCH, "%.1f kHz", hz / 1000.0).replace(",0 kHz", " kHz")
