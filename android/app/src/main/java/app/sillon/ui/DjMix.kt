package app.sillon.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import app.sillon.player.MixProgress
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The switch of the DJ mix: in the settings. The playback service follows the setting. */
object DjMix {
    private val state = mutableStateOf<Boolean?>(null)

    fun on(ctx: AppContext): Boolean = state.value ?: ctx.app.settings.djMix.also { state.value = it }

    fun toggle(ctx: AppContext) {
        val v = !on(ctx)
        ctx.app.settings.djMix = v
        state.value = v
        ctx.toast.value = when {
            !v -> "Mix DJ désactivé"
            MaState.activePlayer != null -> "Mix DJ activé (sur le téléphone seulement, pas sur l'enceinte)"
            else -> "Mix DJ activé : les titres s'enchaînent en rythme, les albums restent intacts"
        }
    }
}

/** Under the switch, in the settings: the next changes of song and how far their mixes are. */
@Composable
internal fun MixSteps() {
    val steps by MixProgress.steps.collectAsState()
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    val main = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(start = 58.dp, end = 20.dp, top = 4.dp, bottom = 14.dp)) {
        if (steps.isEmpty()) Text(
            if (MaState.activePlayer != null) "Pas de mix sur l'enceinte, seulement sur le téléphone"
            else "Lance une playlist pour voir ici les prochains mix se préparer", color = soft, fontSize = 13.sp)
        steps.forEachIndexed { i, s ->
            if (i > 0) Spacer(Modifier.height(12.dp))
            Text("${s.from}  →  ${s.to}", fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            s.percent?.let {
                val p by animateFloatAsState(it / 100f, tween(700), label = "ready")
                Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(soft.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxWidth(p).height(4.dp).background(main, CircleShape))
                }
            }
            Text(if (s.ready) "✓ ${s.label}" else s.label, Modifier.padding(top = 3.dp), color = if (s.ready) main else soft, fontSize = 12.sp)
        }
    }
}

/**
 * Shown only while a song melts into the next one: two turning records, the first one fading as the second one
 * comes up, the fader sliding from one to the other. [progress]: how far the mix is, 0 to 1.
 */
@Composable
internal fun MixBadge(progress: Float, playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val p by animateFloatAsState(progress, tween(600, easing = LinearEasing), label = "mix")
    // Paused: the records stand still
    val turn = if (playing) rememberInfiniteTransition(label = "records").animateFloat(0f, 360f,
        infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "turn") else null
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(28.dp, 16.dp)) {
            val r = 5.5.dp.toPx()
            val y = r + 0.5.dp.toPx()
            val a = turn?.value ?: 0f
            record(Offset(r, y), r, a, color.copy(alpha = 1f - 0.65f * p))
            record(Offset(size.width - r, y), r, a, color.copy(alpha = 0.35f + 0.65f * p))
            val line = size.height - 1.5.dp.toPx()
            drawRoundRect(color.copy(alpha = 0.35f), Offset(0f, line - 0.5.dp.toPx()), Size(size.width, 1.dp.toPx()), CornerRadius(1.dp.toPx()))
            val knob = Size(6.dp.toPx(), 3.dp.toPx())
            drawRoundRect(color, Offset((size.width - knob.width) * p, line - knob.height / 2), knob, CornerRadius(1.5.dp.toPx()))
        }
        Spacer(Modifier.width(7.dp))
        Text("Mixage", color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun DrawScope.record(c: Offset, r: Float, angle: Float, color: Color) {
    drawCircle(color, r, c)
    drawCircle(Color.Black.copy(alpha = 0.55f), r * 0.68f, c)
    drawCircle(color, r * 0.3f, c)
    // A light on the groove shows that it turns
    rotate(angle, c) { drawLine(color, Offset(c.x, c.y - r * 0.4f), Offset(c.x, c.y - r * 0.9f), 1.5.dp.toPx()) }
}
