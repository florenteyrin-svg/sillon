package app.sillon

import android.content.Context
import android.os.Build
import java.io.File

/**
 * When Sillon crashes, the cause is written on the phone, then sent to the server the next time the app
 * opens: it shows in the server's logs ("app crash"), so the problem can be found without a cable.
 */
object CrashReport {
    private fun file(context: Context) = File(context.filesDir, "crash.txt")

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
                file(context).writeText("Sillon $version, Android ${Build.VERSION.RELEASE} (${Build.MODEL}), thread ${thread.name}\n" +
                    android.util.Log.getStackTraceString(e).take(12000))
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** Sends the last crash, if any, then forgets it. */
    suspend fun sendPending(context: Context, api: app.sillon.data.SillonApi) {
        val f = file(context)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrNull() ?: return
        if (runCatching { api.reportCrash(text) }.isSuccess) f.delete()
    }
}
