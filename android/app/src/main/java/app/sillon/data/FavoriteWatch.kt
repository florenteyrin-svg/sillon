package app.sillon.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.sillon.R
import app.sillon.SillonApp
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Follows the hearts put on Apple Music songs from this phone: when the album is on the server, a notification
 * says whether it is complete (every song out and downloaded) or how many songs it has so far.
 */
object FavoriteWatch {
    private const val PREFS = "favorite-watch"

    fun requested(context: Context, id: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putStringSet("waiting", (p.getStringSet("waiting", emptySet()).orEmpty() + id)).apply()
        start(context, 0)
    }

    fun start(context: Context, delayMinutes: Long) {
        val waiting = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("waiting", emptySet()).orEmpty()
        if (waiting.isEmpty()) return
        WorkManager.getInstance(context).enqueueUniqueWork("favorite-watch", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<Worker>().setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                .build())
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext as SillonApp
            val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            repeat(16) { // about 8 minutes, then again a minute later if albums are still coming
                val waiting = prefs.getStringSet("waiting", emptySet()).orEmpty()
                if (waiting.isEmpty()) return Result.success()
                val list = runCatching { app.api.catalogFavorites() }.getOrNull()
                if (list != null) {
                    val over = list.filter { it.id in waiting && it.state != "downloading" }
                    over.forEach { notify(it) }
                    val gone = waiting.filter { id -> list.none { it.id == id } }
                    if (over.isNotEmpty() || gone.isNotEmpty()) {
                        prefs.edit().putStringSet("waiting", waiting - over.map { it.id }.toSet() - gone.toSet()).apply()
                        if (over.any { it.favorited }) Offline.syncFollowed() // Favoris kept on the phone
                    }
                }
                delay(30_000)
            }
            start(applicationContext, 1)
            return Result.success()
        }

        private fun notify(f: PendingFavorite) {
            val nm = applicationContext.getSystemService(NotificationManager::class.java)
            val channel = "favorites"
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(NotificationChannel(channel, "Favoris Apple Music", NotificationManager.IMPORTANCE_DEFAULT))
            }
            val (title, text) = when {
                f.state == "failed" -> "Échec : « ${f.album} »" to (f.message?.takeIf { it.isNotBlank() } ?: "Le téléchargement de l'album n'a pas abouti.")
                f.complete -> "Album complet : « ${f.album} »" to
                    "${f.total} titres sur ${f.total}, numérotation sans trou." + (if (f.favorited) " « ${f.title} » est dans tes Favoris." else "")
                else -> "Album incomplet : « ${f.album} »" to
                    ("${f.imported} titres sur ${f.total} téléchargés." +
                        (if (f.missing.isNotEmpty()) " Manquants : ${trackList(f.missing)}." else "") +
                        (if (f.released < f.total) " Pas encore sortis chez Apple : remets un cœur à la sortie complète." else " Certains n'ont pas pu être téléchargés.") +
                        (if (f.favorited) " « ${f.title} » est dans tes Favoris." else ""))
            }
            val n = NotificationCompat.Builder(applicationContext, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            runCatching { NotificationManagerCompat.from(applicationContext).notify(f.id.hashCode(), n) }
        }
    }
}
