package app.sillon.data

import android.content.Context
import android.content.SharedPreferences

/** Server address and API key, read synchronously so the player service can start without waiting. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("sillon", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("server", "") ?: ""
        set(v) = prefs.edit().putString("server", v.trimEnd('/')).apply()

    var userName: String
        get() = prefs.getString("user", "") ?: ""
        set(v) = prefs.edit().putString("user", v).apply()

    var apiKey: String
        get() = prefs.getString("apiKey", "") ?: ""
        set(v) = prefs.edit().putString("apiKey", v).apply()


    /** Music Assistant (send the music to the house's players). */
    /** This phone in "Appareils" (made once). */
    val deviceId: String
        get() = prefs.getString("deviceId", null) ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("deviceId", it).apply() }

    var maUrl: String
        get() = prefs.getString("maUrl", "http://10.0.0.2:8095") ?: ""
        set(v) = prefs.edit().putString("maUrl", v.trim()).apply()

    var maToken: String
        get() = prefs.getString("maToken", "") ?: ""
        set(v) = prefs.edit().putString("maToken", v.trim()).apply()

    /** When this phone last saved where it is to the server (ms): a newer save from another device is offered. */
    var queueSavedAt: Long
        get() = prefs.getLong("queueSavedAt", 0)
        set(v) = prefs.edit().putLong("queueSavedAt", v).apply()

    /** Phone turned sideways: "vinyl" (covers in perspective) or "crate" (record crate). */
    var landscapeStyle: String
        get() = prefs.getString("landscapeStyle", "vinyl") ?: "vinyl"
        set(v) = prefs.edit().putString("landscapeStyle", v).apply()

    /** The songs flow into one another as a DJ would mix them. */
    var djMix: Boolean
        get() = prefs.getBoolean("djMix", false)
        set(v) = prefs.edit().putBoolean("djMix", v).apply()

    /** Look of the app: an id from Themes ("classic" by default). */
    var appTheme: String
        get() = prefs.getString("appTheme", "classic") ?: "classic"
        set(v) = prefs.edit().putString("appTheme", v).apply()

    /** Full-screen player: "original", "devices" (a machine per format) or "hifi" (the stack). */
    var playerSkin: String
        get() = prefs.getString("playerSkin", "objet") ?: "objet"
        set(v) = prefs.edit().putString("playerSkin", v).apply()

    /** Small preferences of the look (animated covers and their effects). */
    fun get(key: String, default: String): String = prefs.getString(key, default) ?: default
    fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()

    val isSignedIn: Boolean get() = serverUrl.isNotEmpty() && apiKey.isNotEmpty()

    fun signOut() = prefs.edit().remove("apiKey").apply()
}
