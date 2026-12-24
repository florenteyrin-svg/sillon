package app.sillon.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class MaPlayer(val id: String, val name: String, val available: Boolean)
data class MaNowPlaying(
    val songIds: List<String>, // every id Music Assistant knows the song by (Sillon's "tr-…" among them)
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Double,
    val positionSec: Double, // at the moment of the answer
    val playing: Boolean,
    val state: String = "", // playing | paused | idle
    val shuffle: Boolean = false,
    val repeat: String = "off", // off | one | all
    val index: Int = 0, // place in the speaker's queue
    val count: Int = 0, // songs in it
    val locked: Int = 0, // up to this place the songs are played, playing or already given to the speaker
) {
    val songId: String? get() = songIds.firstOrNull { it.startsWith("tr-") } ?: songIds.firstOrNull()
}

/** A song in the speaker's queue. [index]: its place in it. */
data class MaQueueItem(
    val itemId: String, val index: Int, val songIds: List<String>,
    val title: String, val artist: String, val album: String, val durationSec: Double,
) {
    val songId: String get() = songIds.firstOrNull { it.startsWith("tr-") } ?: songIds.firstOrNull().orEmpty()
}

/**
 * Sends the music to Music Assistant players (Apple TV, speakers... and so Home Assistant). Music Assistant
 * reads the songs from Sillon through its Open Subsonic provider, with the same song ids.
 */
class MusicAssistant(private val settings: Settings, private val http: OkHttpClient) {

    private class Connection(http: OkHttpClient, val url: String) : WebSocketListener() {
        val ready = CompletableDeferred<Unit>()
        private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement?>>()
        private val ids = AtomicInteger(1)
        val socket: WebSocket = http.newWebSocket(Request.Builder().url(url).build(), this)

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            val id = msg["message_id"]?.jsonPrimitive?.content
            if (id == null) { ready.complete(Unit); return } // first message: server info
            val p = pending.remove(id) ?: return
            if (msg.containsKey("error_code")) {
                p.completeExceptionally(ApiException((msg["details"] ?: msg["message"] ?: msg["error_code"]).toString().trim('"')))
            } else p.complete(msg["result"])
        }

        @Volatile var alive = true

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            alive = false
            ready.completeExceptionally(t)
            pending.values.forEach { it.completeExceptionally(t) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            alive = false
            pending.values.forEach { it.completeExceptionally(java.io.IOException("connection closed")) }
        }

        suspend fun call(command: String, args: JsonObject? = null): JsonElement? {
            val id = ids.getAndIncrement().toString()
            val d = CompletableDeferred<JsonElement?>()
            pending[id] = d
            socket.send(buildJsonObject {
                put("message_id", id); put("command", command); if (args != null) put("args", args)
            }.toString())
            return withTimeout(20_000) { d.await() }
        }
    }

    val configured: Boolean get() = settings.maUrl.isNotBlank()

    // One connection kept open and used for everything (opening one per action made every button slow);
    // pinged every 20 s so a dead one is noticed, and opened again when needed.
    private val wsHttp: OkHttpClient by lazy { http.newBuilder().pingInterval(20, java.util.concurrent.TimeUnit.SECONDS).build() }
    private var conn: Connection? = null
    private val connLock = kotlinx.coroutines.sync.Mutex()
    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private fun wsUrl(): String {
        val base = settings.maUrl.trimEnd('/')
        return base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/ws"
    }

    private suspend fun open(): Connection = connLock.withLockCompat {
        val url = wsUrl()
        conn?.takeIf { it.alive && it.url == url }?.let { return@withLockCompat it }
        conn?.socket?.cancel()
        val c = Connection(wsHttp, url)
        try {
            withTimeout(10_000) { c.ready.await() }
            if (settings.maToken.isNotBlank()) c.call("auth", buildJsonObject { put("token", settings.maToken) })
        } catch (e: Exception) {
            c.socket.cancel()
            throw e
        }
        conn = c
        c
    }

    private suspend fun <T> kotlinx.coroutines.sync.Mutex.withLockCompat(block: suspend () -> T): T {
        lock()
        try { return block() } finally { unlock() }
    }

    private suspend fun <T> session(block: suspend (Connection) -> T): T {
        val c = open()
        return try {
            block(c)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw e // Music Assistant answered with an error: the connection itself is fine
        } catch (e: Exception) {
            // The connection had died (phone asleep, Wi-Fi changed): once more on a new one
            c.alive = false
            block(open())
        }
    }

    suspend fun players(): List<MaPlayer> = session { c ->
        (c.call("players/all") as? JsonArray ?: JsonArray(emptyList())).mapNotNull { e ->
            val p = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (p[k] as? JsonPrimitive)?.content
            if (s("enabled") == "false" || s("hidden") == "true" || s("hide_in_ui") == "true") return@mapNotNull null
            MaPlayer(s("player_id") ?: return@mapNotNull null, s("display_name") ?: s("name") ?: "?", s("available") != "false")
        }.sortedBy { it.name.lowercase() }
    }

    private fun uri(id: String) = JsonPrimitive("opensubsonic://track/$id")

    /**
     * Replaces the player's queue with these Sillon songs (in order) and starts at [positionSec] of the first.
     * Only the first song is sent before answering, so it starts at once; the rest of the queue follows in the
     * background (Music Assistant reads every song it is given before playing, which took long for a big queue).
     */
    suspend fun play(playerId: String, songIds: List<String>, positionSec: Long) {
        val first = songIds.firstOrNull() ?: return
        session { c ->
            c.call("player_queues/play_media", buildJsonObject {
                put("queue_id", playerId); put("media", JsonArray(listOf(uri(first)))); put("option", "replace")
            })
        }
        val rest = songIds.drop(1).take(299)
        if (rest.isNotEmpty()) background.launch {
            for (chunk in rest.chunked(50)) runCatching {
                session { c ->
                    c.call("player_queues/play_media", buildJsonObject {
                        put("queue_id", playerId); put("media", JsonArray(chunk.map { uri(it) })); put("option", "add")
                    })
                }
            }
        }
        if (positionSec > 3) background.launch {
            // A start position is refused with play_media: the song is moved there as soon as it plays
            repeat(30) {
                if (runCatching { nowPlaying(playerId)?.playing }.getOrNull() == true) {
                    runCatching { seek(playerId, positionSec) }
                    return@launch
                }
                kotlinx.coroutines.delay(250)
            }
        }
    }

    /** One song right after the one playing, or at the end of the speaker's queue. */
    suspend fun enqueue(playerId: String, songId: String, next: Boolean) = session { c ->
        c.call("player_queues/play_media", buildJsonObject {
            put("queue_id", playerId); put("media", JsonArray(listOf(uri(songId)))); put("option", if (next) "next" else "add")
        })
    }

    suspend fun setShuffle(playerId: String, on: Boolean) = session { c ->
        c.call("player_queues/shuffle", buildJsonObject { put("queue_id", playerId); put("shuffle_enabled", on) })
    }

    /** [mode]: off | one | all */
    suspend fun setRepeat(playerId: String, mode: String) = session { c ->
        c.call("player_queues/repeat", buildJsonObject { put("queue_id", playerId); put("repeat_mode", mode) })
    }

    suspend fun command(playerId: String, name: String) = session { c ->
        c.call("players/cmd/$name", buildJsonObject { put("player_id", playerId) })
    }

    suspend fun seek(playerId: String, seconds: Long) = session { c ->
        c.call("players/cmd/seek", buildJsonObject { put("player_id", playerId); put("position", seconds) })
    }

    private fun JsonObject?.str(k: String) = (this?.get(k) as? JsonPrimitive)?.content
    private fun JsonObject?.num(k: String) = (this?.get(k) as? JsonPrimitive)?.content?.toDoubleOrNull()

    /** The song's ids: in its uri, its own id, and the id at each provider (Sillon's id is the provider's one). */
    private fun songIds(media: JsonObject?) = buildList {
        media.str("uri")?.let { u -> if (u.contains("://track/")) add(u.substringAfterLast("/")) }
        media.str("item_id")?.let { add(it) }
        (media?.get("provider_mappings") as? JsonArray)?.forEach { m -> (m as? JsonObject).str("item_id")?.let { add(it) } }
    }.distinct()

    /** A stretch of the speaker's own queue. */
    suspend fun queue(playerId: String, offset: Int, limit: Int): List<MaQueueItem> = session { c ->
        val list = c.call("player_queues/items", buildJsonObject { put("queue_id", playerId); put("limit", limit); put("offset", offset) }) as? JsonArray
        list.orEmpty().mapIndexedNotNull { i, e ->
            val item = e as? JsonObject ?: return@mapIndexedNotNull null
            val media = item["media_item"] as? JsonObject
            MaQueueItem(
                item.str("queue_item_id") ?: return@mapIndexedNotNull null, offset + i, songIds(media),
                media.str("name") ?: item.str("name").orEmpty(),
                ((media?.get("artists") as? JsonArray)?.firstOrNull() as? JsonObject).str("name").orEmpty(),
                (media?.get("album") as? JsonObject).str("name").orEmpty(),
                item.num("duration") ?: media.num("duration") ?: 0.0,
            )
        }
    }

    /** [shift]: how many places down (up when negative). */
    suspend fun moveItem(playerId: String, itemId: String, shift: Int) = session { c ->
        c.call("player_queues/move_item", buildJsonObject { put("queue_id", playerId); put("queue_item_id", itemId); put("pos_shift", shift) })
    }

    suspend fun deleteItem(playerId: String, itemId: String) = session { c ->
        c.call("player_queues/delete_item", buildJsonObject { put("queue_id", playerId); put("item_id_or_index", itemId) })
    }

    suspend fun playItem(playerId: String, itemId: String) = session { c ->
        c.call("player_queues/play_index", buildJsonObject { put("queue_id", playerId); put("index", itemId) })
    }

    suspend fun nowPlaying(playerId: String): MaNowPlaying? = session { c ->
        val q = c.call("player_queues/get", buildJsonObject { put("queue_id", playerId) }) as? JsonObject ?: return@session null
        val item = q["current_item"] as? JsonObject
        val media = item?.get("media_item") as? JsonObject
        val ids = songIds(media)
        val index = q.num("current_index")?.toInt() ?: 0
        val artists = media?.get("artists") as? kotlinx.serialization.json.JsonArray
        val playing = q.str("state") == "playing"
        // elapsed_time is the position when Music Assistant last updated it: the time since is added
        var pos = q.num("elapsed_time") ?: 0.0
        val updated = q.num("elapsed_time_last_updated") ?: 0.0
        if (playing && updated > 0) pos += (System.currentTimeMillis() / 1000.0 - updated).coerceIn(0.0, 3600.0)
        MaNowPlaying(
            songIds = ids,
            title = media.str("name") ?: item.str("name").orEmpty(),
            artist = (artists?.firstOrNull() as? JsonObject).str("name").orEmpty(),
            album = ((media?.get("album")) as? JsonObject).str("name").orEmpty(),
            durationSec = item.num("duration") ?: media.num("duration") ?: 0.0,
            positionSec = pos,
            playing = playing,
            state = q.str("state").orEmpty(),
            shuffle = q.str("shuffle_enabled") == "true",
            repeat = q.str("repeat_mode") ?: "off",
            index = index,
            count = q.num("items")?.toInt() ?: 0,
            locked = maxOf(index, (q.num("last_locked_index") ?: q.num("index_in_buffer"))?.toInt() ?: index),
        )
    }
}
