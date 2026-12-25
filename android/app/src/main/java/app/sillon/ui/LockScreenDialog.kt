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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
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
    var stamp by remember { mutableStateOf(0) }
    var asked by remember { mutableStateOf(false) } // gone to the phone's own wallpaper screen
    var turnOn by remember { mutableStateOf(false) } // switched on: the photo to put back is asked for first
    var use by remember { mutableStateOf(LockWallpaper.inUse(context)) }
    LifecycleResumeEffect(Unit) { // back from the phone's own wallpaper screen
        use = LockWallpaper.inUse(context)
        if (asked && use.first) { still = false; LockArt.Still.giveWay(context) }
        asked = false
        onPauseOrDispose {}
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val on = turnOn
        turnOn = false
        if (uri != null) scope.launch {
            val ok = LockArt.setPhoto(context, uri)
            photo = photo || ok
            stamp++
            note = if (ok) null else "Cette photo n'a pas pu être lue."
            if (ok && on) { still = true; LockArt.Still.turn(context, true) }
        } else if (on) note = "Choisis d'abord ta photo : sans elle, ton fond actuel serait perdu."
    }
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("OK") } },
        title = { Text("Pochette sur l'écran verrouillé") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val images = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                val turn = { on: Boolean ->
                    note = null
                    if (on && !photo) { turnOn = true; pick.launch(images) } else { still = on; LockArt.Still.turn(context, on) }
                }
                Row(Modifier.fillMaxWidth().clickable { turn(!still) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Afficher la pochette quand j'écoute", fontWeight = FontWeight.SemiBold)
                        Text(when {
                            still && LockArt.Still.refused -> "Ton téléphone a refusé de changer le fond de l'écran verrouillé."
                            still -> "Activé : la pochette change toute seule à chaque album. Ta photo revient dès que la musique est arrêtée."
                            else -> "La pochette se met toute seule sur l'écran verrouillé et change à chaque album."
                        }, fontSize = 13.sp, color = if (still && LockArt.Still.refused) MaterialTheme.colorScheme.error else grey)
                    }
                    Switch(still, turn)
                }
                Text("Ta photo", fontWeight = FontWeight.SemiBold)
                Text(if (photo) "Choisie : elle revient quand la musique est arrêtée." else "Celle à remettre quand la musique est arrêtée. Prends ton fond actuel.", fontSize = 13.sp, color = grey)
                val mine by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, photo, stamp) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { if (photo) LockArt.photo(context, 180, 390) else null }
                }
                mine?.let { androidx.compose.foundation.Image(it.asImageBitmap(), "Ta photo", Modifier.size(72.dp, 156.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))) }
                OutlinedButton(onClick = { pick.launch(images) }) { Text(if (photo) "Changer la photo" else "Choisir la photo") }
                Text("Pochette animée", fontWeight = FontWeight.SemiBold)
                Text(when {
                    use.first && !still -> "Active sur l'écran verrouillé."
                    use.second -> "Active sur l'écran d'accueil seulement : ton téléphone ne l'a pas mise sur l'écran verrouillé."
                    else -> "À la place de la pochette fixe, pour les albums qui en ont une. L'aperçu montre l'album en cours : valide une seule fois, choisis l'écran verrouillé, et elle suivra ta musique."
                }, fontSize = 13.sp, color = grey)
                OutlinedButton(onClick = {
                    note = null
                    if (!photo) { note = "Choisis d'abord ta photo, juste au-dessus : c'est elle qui revient sans musique."; return@OutlinedButton }
                    asked = true
                    val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                        .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(context, LockWallpaper::class.java))
                    if (runCatching { context.startActivity(direct) }.isFailure &&
                        runCatching { context.startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }.isFailure)
                        note = "Ce téléphone n'ouvre pas les fonds animés."
                }) { Text(if (use.first && !still) "Choisir à nouveau" else "Essayer la pochette animée") }
                note?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            }
        },
    )
}
