package com.sammykins.player.plex

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

sealed interface TogetherState {
    data object Connecting : TogetherState

    data object Disconnected : TogetherState

    class Playback internal constructor(
        val paused: Boolean,
        private val position: Long,
    ) : TogetherState {
        private val received = System.nanoTime()
        val positionMs get() = if (paused) position else position + (System.nanoTime() - received) / 1_000_000
    }
}

/** Each device joins independently. The socket carries only room state, never a Plex credential. */
class TogetherSession internal constructor(
    device: PlexDevice,
    room: TogetherRoom,
    member: Long,
) : AutoCloseable {
    private val current = MutableStateFlow<TogetherState>(TogetherState.Connecting)
    val state = current.asStateFlow()
    private val participants = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val readiness = participants.asStateFlow()
    private val username =
        buildJsonObject {
            put("deviceIdentifier", device.identifier)
            put("deviceName", "Shelfskip")
            put("userID", member.toString())
        }.toString()
    private val address =
        HttpUrl
            .Builder()
            .scheme("https")
            .host(room.host)
            .port(room.port)
            .addPathSegment("ws")
            .build()
    private var lastPing = JsonObject(emptyMap())
    private var clientChange = 0
    private var serverChange = 0
    private var ready = false

    /** The viewer asked to seek while this device was loading. Everyone else hears once it's ready. */
    private var held = false
    private var announced = false
    private val socket: WebSocket

    init {
        require(address.host.endsWith(".plex.services") || address.host.endsWith(".plex.tv"))
        socket =
            device.http.newWebSocket(
                Request.Builder().url(address).build(),
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        webSocket.send(
                            buildJsonObject {
                                putJsonObject("Hello") {
                                    putJsonObject("room") { put("name", room.id) }
                                    put("username", username)
                                    put("version", "1.6.9")
                                }
                            }.toString(),
                        )
                    }

                    override fun onMessage(
                        webSocket: WebSocket,
                        text: String,
                    ) {
                        try {
                            val message = json.parseToJsonElement(text).jsonObject
                            when {
                                "Error" in message -> {
                                    close()
                                }

                                "Hello" in message || ("Set" in message && announced) -> {
                                    webSocket.send("""{"List":{}}""")
                                }

                                "List" in message -> {
                                    val devices = message.getValue("List").jsonObject[room.id] as? JsonObject
                                    participants.value = room.readiness(devices ?: return)
                                }

                                "State" in message -> {
                                    receive(message.getValue("State").jsonObject, room.source)
                                }
                            }
                        } catch (_: IllegalArgumentException) {
                            close()
                        }
                    }

                    override fun onClosing(
                        webSocket: WebSocket,
                        code: Int,
                        reason: String,
                    ) = close()

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        synchronized(this@TogetherSession) { current.value = TogetherState.Disconnected }
                    }
                },
            )
    }

    private fun TogetherRoom.readiness(devices: JsonObject): Map<Long, Boolean> =
        buildMap {
            for ((name, status) in devices) {
                val id =
                    try {
                        json
                            .parseToJsonElement(name)
                            .jsonObject
                            .text("userID")
                            ?.toLongOrNull()
                    } catch (_: IllegalArgumentException) {
                        null
                    } ?: continue
                if (users.any { it.id == id }) put(id, get(id) == true || status.jsonObject.text("isReady") == "true")
            }
        }

    @Synchronized
    private fun receive(
        frame: JsonObject,
        source: String,
    ) {
        if (current.value == TogetherState.Disconnected) return
        val changes = frame["ignoringOnTheFly"] as? JsonObject
        serverChange = changes?.text("server")?.toIntOrNull() ?: 0
        val ack = changes?.text("client")?.toIntOrNull() ?: 0
        if (serverChange > 0 || ack == clientChange) clientChange = 0
        lastPing = frame["ping"] as? JsonObject ?: JsonObject(emptyMap())
        val play = frame["playstate"] as? JsonObject ?: return
        val paused = play.text("paused")?.toBooleanStrictOrNull() ?: return
        val seconds = play.text("position")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return
        val playback = current.value as? TogetherState.Playback
        if (held && playback != null) {
            current.value = TogetherState.Playback(paused, playback.positionMs)
        } else if (clientChange == 0) {
            val delay = if (paused) 0.0 else roundTrip() / 2
            current.value = TogetherState.Playback(paused, ((seconds + delay) * 1000).toLong())
        }
        if (!announced) {
            announced = true
            val file =
                buildJsonObject {
                    put("uri", source)
                    putJsonObject("ads") { put("playing", false) }
                }
            socket.send(
                buildJsonObject {
                    putJsonObject("Set") { putJsonObject("file") { put("name", file.toString()) } }
                }.toString(),
            )
            announceReady()
        }
        sendState(false)
    }

    private fun now() = System.nanoTime() / 1e9

    private fun roundTrip() =
        lastPing.text("clientLatencyCalculation")?.toDoubleOrNull()?.let { (now() - it).coerceIn(0.0, 2.0) } ?: 0.0

    @Synchronized
    fun ready(value: Boolean) {
        if (ready == value) return
        ready = value
        if (announced) announceReady()
        val playback = current.value as? TogetherState.Playback ?: return
        if (value && held) {
            held = false
            control(playback.paused, playback.positionMs)
        }
    }

    private fun announceReady() {
        socket.send("""{"Set":{"ready":{"isReady":$ready}}}""")
    }

    @Synchronized
    fun control(
        paused: Boolean,
        seekMs: Long? = null,
    ) {
        val playback = current.value as? TogetherState.Playback ?: return
        if (!ready) {
            if (seekMs != null) {
                held = true
                current.value = TogetherState.Playback(playback.paused, seekMs.coerceAtLeast(0))
            }
            return
        }
        clientChange++
        current.value = TogetherState.Playback(paused, seekMs?.coerceAtLeast(0) ?: playback.positionMs)
        sendState(seekMs != null)
    }

    private fun sendState(seek: Boolean) {
        val playback = current.value as? TogetherState.Playback ?: return
        socket.send(
            buildJsonObject {
                putJsonObject("State") {
                    putJsonObject("ping") {
                        put("clientLatencyCalculation", now())
                        put("clientRtt", roundTrip())
                        put("serverRtt", lastPing.text("serverRtt")?.toDoubleOrNull() ?: 0.0)
                        put("latencyCalculation", lastPing.text("latencyCalculation")?.toDoubleOrNull() ?: 0.0)
                    }
                    putJsonObject("playstate") {
                        put("doSeek", seek)
                        put("paused", playback.paused)
                        put("position", playback.positionMs / 1000.0)
                    }
                    putJsonObject("ignoringOnTheFly") {
                        put("client", clientChange)
                        put("server", serverChange)
                    }
                }
            }.toString(),
        )
    }

    @Synchronized
    override fun close() {
        current.value = TogetherState.Disconnected
        socket.close(1000, null)
    }
}
