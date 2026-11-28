package app.sillon.data

import app.sillon.player.QueueTrack
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** What a Sillon app plays now, as it tells the server ("Appareils"). */
@Serializable
data class DeviceState(
    val track: QueueTrack? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val queue: List<QueueTrack> = emptyList(),
    val index: Int = 0,
    val at: Long = 0, // when the state was taken (ms), so the position can run on
)

@Serializable
data class DeviceInfo(val id: String, val name: String = "", val kind: String = "", val state: DeviceState? = null)

/** A command from another device: play, pause, next, previous, seek (positionMs), load (queue, index, positionMs). */
@Serializable
data class DeviceCommand(
    val action: String = "",
    val positionMs: Long = 0,
    val queue: List<QueueTrack> = emptyList(),
    val index: Int = 0,
)

object Devices {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonType = "application/json".toMediaType()

    private fun req(api: SillonApi, path: String) =
        Request.Builder().url(api.serverUrl(path)) // the key is in the address

    fun list(api: SillonApi): List<DeviceInfo> =
        api.http.newCall(req(api, "/api/devices").build()).execute().use { r ->
            if (!r.isSuccessful) error("serveur ${r.code}")
            val o = json.parseToJsonElement(r.body!!.string()).jsonObject
            o["devices"]?.let { json.decodeFromJsonElement<List<DeviceInfo>>(it) } ?: emptyList()
        }

    fun send(api: SillonApi, deviceId: String, cmd: DeviceCommand) {
        api.http.newCall(req(api, "/api/devices/$deviceId/command")
            .post(json.encodeToString(DeviceCommand.serializer(), cmd).toRequestBody(jsonType)).build()).execute().use { r ->
            if (!r.isSuccessful) error(if (r.code == 404) "appareil hors ligne" else "serveur ${r.code}")
        }
    }

    fun report(api: SillonApi, id: String, name: String, state: DeviceState) {
        val body = """{"name":${json.encodeToString(kotlinx.serialization.serializer<String>(), name)},"kind":"android","state":""" +
            json.encodeToString(DeviceState.serializer(), state) + "}"
        api.http.newCall(req(api, "/api/devices/$id/state").post(body.toRequestBody(jsonType)).build()).execute().close()
    }

    /** Waits (up to 25 s) for commands sent to this device. */
    fun poll(api: SillonApi, id: String, name: String): List<DeviceCommand> {
        val url = "/api/devices/$id/commands?kind=android&name=" + java.net.URLEncoder.encode(name, "UTF-8")
        return api.http.newBuilder().readTimeout(40, TimeUnit.SECONDS).build().newCall(req(api, url).build()).execute().use { r ->
            if (!r.isSuccessful) error("serveur ${r.code}")
            val o: JsonObject = json.parseToJsonElement(r.body!!.string()).jsonObject
            o["commands"]?.let { json.decodeFromJsonElement<List<DeviceCommand>>(it) } ?: emptyList()
        }
    }
}
