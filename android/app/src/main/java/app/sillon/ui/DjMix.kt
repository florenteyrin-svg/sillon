package app.sillon.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color

/** The switch of the DJ mix: in the queue and in the settings. The playback service follows the setting. */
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

@Composable
internal fun DjButton(ctx: AppContext) {
    val on = DjMix.on(ctx)
    IconButton(onClick = { DjMix.toggle(ctx) }) {
        Icon(Icons.Filled.Album, if (on) "Mix DJ activé" else "Mix DJ désactivé",
            tint = if (on) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f))
    }
}
