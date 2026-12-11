package app.sillon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sillon.data.AlacarteJob
import app.sillon.data.AlacarteQueue
import app.sillon.data.AlacarteSettings
import app.sillon.data.AppleLogin
import app.sillon.data.Backfill
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

private val loose = Json { ignoreUnknownKeys = true; coerceInputValues = true }

/**
 * À la carte, managed from Sillon (so its own web page is never needed): the download queue, the Apple
 * account and download settings, and the maintenance jobs. Refreshed every 2 seconds while open.
 */
@Composable
fun AlacarteScreen() {
    val ctx = LocalApp.current
    var queue by remember { mutableStateOf<AlacarteQueue?>(null) }
    var settings by remember { mutableStateOf<AlacarteSettings?>(null) }
    var login by remember { mutableStateOf(AppleLogin()) }
    val backfills = remember { mutableStateOf(mapOf<String, Backfill>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    fun act(method: String, path: String, body: kotlinx.serialization.json.JsonObject? = null, done: String? = null) {
        ctx.scope.launch {
            runCatching { ctx.api.alacarte(method, path, body) }
                .onSuccess { if (done != null) ctx.toast.value = done; tick++ }
                .onFailure { ctx.toast.value = it.message }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            runCatching {
                queue = loose.decodeFromJsonElement(ctx.api.alacarte("GET", "queue"))
                login = loose.decodeFromJsonElement(ctx.api.alacarte("GET", "settings/apple-credentials/login-status"))
                if (settings == null || tick % 5 == 0) settings = loose.decodeFromJsonElement(ctx.api.alacarte("GET", "settings"))
                backfills.value = MAINTENANCE.associate { (key, _) -> key to loose.decodeFromJsonElement<Backfill>(ctx.api.alacarte("GET", "settings/$key")) }
                error = null
            }.onFailure { error = it.message }
            tick++
            delay(2000)
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { BackBar(); ScreenTitle("Apple Music", "Téléchargements, compte Apple, maintenance") }
        if (error != null) item { Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp)) }

        // ---- downloads ----
        val q = queue
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box1 { SectionTitle("Téléchargements") }
                if (q != null) TextButton(onClick = { act("POST", if (q.paused) "queue/resume" else "queue/pause") },
                    modifier = Modifier.padding(end = 12.dp)) { Text(if (q.paused) "Reprendre" else "Mettre en pause") }
            }
        }
        val active = q?.jobs.orEmpty().filter { it.status == "running" || it.status == "queued" }
        val failed = q?.jobs.orEmpty().filter { it.status == "failed" }
        val done = q?.jobs.orEmpty().filter { it.status == "done" }.take(10)
        if (q != null && active.isEmpty() && failed.isEmpty()) item { Message(if (q.paused) "File en pause" else "Rien en cours") }
        items(active + failed, key = { it.id }) { j -> JobRow(j, onCancel = { act("DELETE", "download/${j.id}", done = "Annulé") },
            onRetry = { retry(ctx, j) }) }
        if (done.isNotEmpty()) {
            item { Text("Terminés récemment", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
            items(done, key = { "d" + it.id }) { j -> JobRow(j, null, null) }
        }

        // ---- Apple account ----
        val s = settings
        item { Spacer(Modifier.height(12.dp)); SectionTitle("Compte Apple") }
        item { AppleAccount(s, login, ::act) }

        // ---- download settings ----
        if (s != null) {
            item { Spacer(Modifier.height(12.dp)); SectionTitle("Réglages des téléchargements") }
            item {
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Qualité", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("flac" to "FLAC", "alac" to "ALAC", "aac" to "AAC").forEach { (v, label) ->
                            FilterChip(selected = s.quality == v, onClick = { act("PUT", "settings", buildJsonObject { put("quality", v) }) }, label = { Text(label) })
                        }
                    }
                    Text("Titres explicites", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("explicit" to "Explicites", "clean" to "Censurés", "both" to "Les deux").forEach { (v, label) ->
                            FilterChip(selected = s.explicitFilter == v, onClick = { act("PUT", "settings", buildJsonObject { put("explicitFilter", v) }) }, label = { Text(label) })
                        }
                    }
                    SwitchRow("Télécharger les paroles", s.downloadLyrics) { act("PUT", "settings", buildJsonObject { put("downloadLyrics", it) }) }
                    SwitchRow("Nouveautés des artistes suivis automatiquement", s.autoDownloadsEnabled) {
                        act("PUT", "settings", buildJsonObject { put("autoDownloadsEnabled", it) })
                    }
                }
            }
        }

        // ---- maintenance ----
        item { Spacer(Modifier.height(12.dp)); SectionTitle("Maintenance") }
        items(MAINTENANCE, key = { it.first }) { (key, label) ->
            val b = backfills.value[key]
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp)).padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, fontWeight = FontWeight.SemiBold)
                        Text(backfillLine(b), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (b?.running == true) OutlinedButton(onClick = { act("POST", "settings/$key/stop") }) { Text("Arrêter") }
                    else Button(onClick = { act("POST", "settings/$key", done = "$label : lancé") }) { Text("Lancer") }
                }
                if (b?.running == true && (b.total ?: 0) > 0) {
                    LinearProgressIndicator(progress = { (b.scanned ?: 0).toFloat() / b.total!! }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
    }
}

private val MAINTENANCE = listOf(
    "animated-backfill" to "Pochettes animées manquantes",
    "lyrics-backfill" to "Paroles manquantes",
    "tag-backfill" to "Étiquettes des fichiers",
    "artist-backfill" to "Artistes des titres",
)

private fun backfillLine(b: Backfill?): String = when {
    b == null -> "…"
    b.error != null -> "Erreur : ${b.error}"
    b.running -> listOfNotNull(
        if ((b.total ?: 0) > 0) "${b.scanned ?: 0} / ${b.total}" else "En cours",
        (b.current as? JsonPrimitive)?.content,
    ).joinToString(" · ")
    b.finishedAt != null -> "Dernier passage : ${b.scanned ?: 0} vérifiés" +
        listOfNotNull((b.added ?: b.updated)?.let { " · $it ajoutés" }, b.failed?.takeIf { it > 0 }?.let { " · $it erreurs" }).joinToString("")
    else -> "Jamais lancé"
}

@Composable
private fun Box1(content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(0.6f)) { content() }

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun JobRow(j: AlacarteJob, onCancel: (() -> Unit)?, onRetry: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Artwork(j.artworkUrl, Modifier.size(48.dp), corner = if (LocalStyle.current.isClassic) 6.dp else null)
        Column(Modifier.weight(1f)) {
            Text(j.albumTitle, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (j.status) {
                "queued" -> "${j.artist} · en attente"
                "running" -> listOfNotNull(j.artist, j.currentTrack).joinToString(" · ")
                "failed" -> "Échec : ${j.error ?: j.message ?: "inconnu"}"
                else -> j.artist
            }, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (j.status == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (j.status == "running") LinearProgressIndicator(progress = { (j.progress / 100).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        if (onRetry != null && j.status == "failed") IconButton(onClick = onRetry) { Icon(Icons.Filled.Refresh, "Réessayer") }
        if (onCancel != null) IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, "Annuler") }
    }
}

private fun retry(ctx: AppContext, j: AlacarteJob) {
    when {
        j.kind == "playlist" && !j.playlistId.isNullOrEmpty() -> ctx.download("playlist", j.playlistId)
        !j.albumId.isNullOrEmpty() -> ctx.download("album", j.albumId)
        else -> ctx.toast.value = "Relance impossible pour ce téléchargement"
    }
}

@Composable
private fun AppleAccount(s: AlacarteSettings?, login: AppleLogin,
                         act: (String, String, kotlinx.serialization.json.JsonObject?, String?) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var change by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf("") }
    val phase = login.status?.phase
    Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s == null) { Text("…"); return@Column }
        Text(if (s.hasAppleCreds) "Compte : ${s.appleEmailMasked ?: "enregistré"}" else "Aucun compte Apple enregistré", fontWeight = FontWeight.SemiBold)
        if (s.hardBlockReason != null) Text("Bloqué : ${s.hardBlockReason}", color = MaterialTheme.colorScheme.error)
        if (login.inProgress) Text(when (phase) {
            "preparing", "checking-network" -> "Préparation de la connexion…"
            "signing-in" -> "Connexion à Apple…"
            "2fa-required" -> "Apple a envoyé un code sur tes appareils : saisis-le"
            "verifying-2fa" -> "Vérification du code…"
            "ready" -> "Connecté"
            "failed" -> "Échec : ${login.status?.error ?: ""}"
            else -> phase ?: ""
        }, color = if (phase == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (phase == "2fa-required") {
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("Code à 6 chiffres") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = code.length == 6, onClick = { act("POST", "settings/apple-credentials/2fa", buildJsonObject { put("code", code) }, null); code = "" }) { Text("Valider") }
                TextButton(onClick = { act("POST", "settings/apple-credentials/cancel-login", null, "Connexion annulée") }) { Text("Annuler") }
            }
        } else if (!login.inProgress || phase == "ready" || phase == "failed") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.hasAppleCreds) Button(onClick = { act("POST", "settings/apple-credentials/login", null, "Reconnexion lancée") }) { Text("Reconnecter") }
                OutlinedButton(onClick = { change = !change }) { Text(if (s.hasAppleCreds) "Changer de compte" else "Ajouter un compte") }
            }
        }
        if (change) {
            OutlinedTextField(email, { email = it.trim() }, label = { Text("Identifiant Apple (e-mail)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Mot de passe Apple") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Button(enabled = email.contains("@") && password.isNotEmpty(), onClick = {
                act("POST", "settings/apple-credentials", buildJsonObject { put("email", email); put("password", password) }, "Connexion lancée")
                password = ""; change = false
            }) { Text("Enregistrer et se connecter") }
        }
        Spacer(Modifier.height(4.dp))
        Text(if (s.hasMediaUserToken) "Jeton des paroles : enregistré" else "Jeton des paroles : absent (paroles non téléchargées)",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(token, { token = it.trim() }, label = { Text("Nouveau jeton (media-user-token)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            TextButton(enabled = token.length > 20, onClick = {
                act("POST", "settings/media-user-token", buildJsonObject { put("token", token) }, "Jeton enregistré"); token = ""
            }) { Text("OK") }
        }
    }
}
