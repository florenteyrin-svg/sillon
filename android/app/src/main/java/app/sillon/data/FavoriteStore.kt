package app.sillon.data

import androidx.compose.runtime.mutableStateOf

/**
 * The favourites, one list for the whole app: the phone's screens, Android Auto, the notification and the lock
 * screen all read and change this one, so a heart put anywhere shows everywhere at once.
 * Song ids (and "apple:…" ids of Apple Music songs whose album is being downloaded for a heart).
 */
object FavoriteStore {
    val ids = mutableStateOf<Set<String>>(emptySet())
    @Volatile var loaded = false

    fun set(all: Set<String>) {
        // Hearts on Apple Music songs stay (they are not on the server yet)
        ids.value = all + ids.value.filter { it.startsWith("apple:") }
        loaded = true
    }

    fun put(id: String, on: Boolean) {
        ids.value = if (on) ids.value + id else ids.value - id
    }
}
