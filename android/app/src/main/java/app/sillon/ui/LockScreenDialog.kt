package app.sillon.ui

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.sillon.lock.LockArt
import app.sillon.lock.LockWallpaper
import kotlinx.coroutines.launch

/** Réglages › Pochette sur l'écran verrouillé. */
@Composable
fun LockScreenDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf(LockArt.photoFile(context).isFile) }
    var note by remember { mutableStateOf<String?>(null) }
    var still by remember { mutableStateOf(LockArt.Still.isOn(context)) }
    var use by remember { mutableStateOf(LockWallpaper.inUse(context)) }
    LifecycleResumeEffect(Unit) { // back from the phone's own wallpaper screen
        use = LockWallpaper.inUse(context)
        if (use.first && still) { still = false; LockArt.Still.turn(context, false) }
        onPauseOrDispose {}
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val ok = LockArt.setPhoto(context, uri)
            photo = photo || ok
            note = if (ok) null else "Cette photo n'a pas pu être lue."
        }
    }
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("OK") } },
        title = { Text("Pochette sur l'écran verrouillé") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("1. Ta photo", fontWeight = FontWeight.SemiBold)
                Text(if (photo) "Choisie : elle revient quand la musique est arrêtée." else "Celle à remettre quand la musique est arrêtée. Sans photo, le fond est sombre.", fontSize = 13.sp, color = grey)
                OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text(if (photo) "Changer la photo" else "Choisir la photo")
                }
                Text("2. Pochette animée", fontWeight = FontWeight.SemiBold)
                Text(when {
                    use.first -> "Active sur l'écran verrouillé."
                    use.second -> "Active sur l'écran d'accueil seulement : ton téléphone ne l'a pas mise sur l'écran verrouillé. Essaie la pochette fixe."
                    else -> "Ton téléphone montre un aperçu : valide, puis choisis l'écran verrouillé (ou les deux)."
                }, fontSize = 13.sp, color = grey)
                Button(onClick = {
                    note = null
                    val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                        .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(context, LockWallpaper::class.java))
                    if (runCatching { context.startActivity(direct) }.isFailure &&
                        runCatching { context.startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }.isFailure)
                        note = "Ce téléphone n'ouvre pas les fonds animés. Essaie la pochette fixe."
                }) { Text(if (use.first) "Choisir à nouveau" else "Activer") }
                Text("Si ton téléphone la refuse", fontWeight = FontWeight.SemiBold)
                val turn = { on: Boolean -> still = on; LockArt.Still.turn(context, on) }
                Row(Modifier.fillMaxWidth().clickable { turn(!still) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Pochette fixe")
                        Text("Remplace le fond de l'écran verrouillé à chaque album. Garde d'abord ton fond actuel dans ta galerie.", fontSize = 13.sp, color = grey)
                    }
                    Switch(still, turn)
                }
                note?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            }
        },
    )
}
