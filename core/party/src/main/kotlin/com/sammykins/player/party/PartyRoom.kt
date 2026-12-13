package com.sammykins.player.party

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.GeneralSecurityException
import kotlin.math.abs

internal fun now() = System.nanoTime() / 1_000_000

enum class Participation { Matching, Missing, Different, Buffering, Ready }

sealed interface Connection {
    data object Connecting : Connection

    data object Reconnecting : Connection

    data class Ended(
        val code: Int,
    ) : Connection

    data class Joined(
        val invite: String,
        val state: Timeline,
        val offset: Long,
    ) : Connection {
        val connectedCount get() = state.present
        val elapsed get() = state.start?.let { now() + offset - it }
        val playing get() = (elapsed ?: -1) >= 0
        val target get() = state.position + (elapsed ?: 0).coerceAtLeast(0)
    }
}

/** The host's clock and room. Readiness is counted, never listed per seat. */
@Serializable
data class Timeline(
    val sequence: Int,
    val index: Int,
    val item: PartyItem?,
    val position: Long,
    val start: Long?,
    val requested: Boolean,
    val ready: Int,
    val seats: Int,
    val playAnyway: Boolean = false,
    val present: Int = seats,
    /** Host only: the generated names of connected guests. */
    val guests: List<String> = emptyList(),
    /** Host only: the guest waiting for an answer to a pause request. */
    val asking: String? = null,
    /** Host only: the guest whose accepted request paused everyone. */
    val pausedFor: String? = null,
    /** Guest only: this seat's generated name and pause request. */
    val you: String? = null,
    val request: PauseRequest = PauseRequest.None,
)

sealed interface PartySession : AutoCloseable {
    val connection: StateFlow<Connection>
    val host: Boolean

    /** A digest of a Plex GUID that only this room's members can compute or link to another room. */
    fun identity(guid: String): String

    fun load(
        sequence: Int,
        item: PartyItem,
        autoplay: Boolean,
        playAnyway: Boolean = false,
    )

    fun status(
        sequence: Int,
        status: Participation,
    )

    fun play(
        sequence: Int,
        anyway: Boolean = false,
    )

    fun pause(sequence: Int)

    fun seek(
        sequence: Int,
        ms: Long,
    )

    /** Guest only. The host decides, and only the host can resume. */
    fun requestPause()

    /** Host only. Accepting pauses everyone. */
    fun answerPause(accept: Boolean)
}

/**
 * A room on a relay. The invite never leaves the room's devices: the relay gets only a one-way locator and routes
 * sealed boxes between the host and numbered seats, so it can't read titles, playback, names or pause requests.
 * A fresh client deliberately has none of Plex's interceptors, credentials or redirects.
 */
class PartyRoom(
    scope: CoroutineScope,
    endpoint: String,
    invite: String? = null,
) : WebSocketListener(),
    PartySession {
    private val request =
        Request.Builder().url(endpoint).build().also {
            require(it.url.isHttps || it.url.host == "127.0.0.1")
        }
    private val client = OkHttpClient.Builder().followRedirects(false).build()
    override val host = invite == null
    private val code = invite?.let { requireNotNull(readInvite(it)) } ?: newInvite()
    private val keys = RoomKeys(code.toByteArray())
    private val current = MutableStateFlow<Connection>(Connection.Connecting)
    override val connection = current.asStateFlow()
    private val room = HostRoom(::now)
    private val guest = GuestLink()
    private var sent = 0L
    private var seat: Int? = null
    private var secret: String? = null

    @Volatile
    private var socket: WebSocket? = null
    private var lastReply = now()
    private var lastSnapshot = now()
    private var deadline = now() + 15000
    private val heartbeat =
        scope.launch {
            try {
                while (isActive && current.value !is Connection.Ended) {
                    tick()
                    delay(1000)
                }
            } finally {
                close()
            }
        }

    override fun identity(guid: String) = keys.identity(guid)

    @Synchronized
    private fun tick() {
        if (current.value is Connection.Ended) return
        val open = socket
        when {
            now() > deadline -> {
                current.value = Connection.Ended(0)
            }

            open == null -> {
                lastReply = now()
                socket = client.newWebSocket(request, this)
            }

            now() - lastReply > 5000 -> {
                open.cancel()
                disconnected()
            }

            else -> {
                open.send("""{"op":"ping"}""")
                if (host || seat == null) return
                report()
                // The relay is up but the host has gone quiet, so stop following a stale clock.
                if (current.value is Connection.Joined && now() - lastSnapshot > 4000) {
                    guest.reset()
                    deadline = now() + 60000
                    current.value = Connection.Reconnecting
                }
            }
        }
    }

    @Synchronized
    override fun onOpen(
        webSocket: WebSocket,
        response: Response,
    ) {
        if (socket !== webSocket) return
        webSocket.send(
            buildJsonObject {
                put(
                    "op",
                    if (secret != null) {
                        "resume"
                    } else if (host) {
                        "create"
                    } else {
                        "join"
                    },
                )
                put("room", keys.locator)
                secret?.let { put("secret", it) }
            }.toString(),
        )
    }

    @Synchronized
    override fun onMessage(
        webSocket: WebSocket,
        text: String,
    ) {
        if (socket !== webSocket) return
        lastReply = now()
        try {
            val message = Json.decodeFromString<JsonObject>(text)

            fun field(name: String) = requireNotNull(message[name]).jsonPrimitive
            when {
                "secret" in message -> {
                    seat = field("seat").int
                    secret = field("secret").content
                    if (host) {
                        val reserved = requireNotNull(message["reserved"]).jsonArray.map { it.jsonPrimitive.int }
                        room.guests.filterNot { it in reserved }.forEach(room::remove)
                        deadline = Long.MAX_VALUE
                        publish()
                    } else {
                        lastSnapshot = now()
                        report()
                    }
                }

                !host && "box" in message -> {
                    val box = keys.open(true, seat ?: return, field("box").content)
                    val timeline = guest.receive(Json.decodeFromString<Snapshot>(box)) ?: return
                    lastSnapshot = now()
                    val offset = guest.offset ?: return
                    current.value = Connection.Joined(code, timeline, offset)
                    deadline = Long.MAX_VALUE
                }

                host && "from" in message -> {
                    val from = field("from").int
                    val update = Json.decodeFromString<Report>(keys.open(false, from, field("box").content))
                    val before = room.state
                    if (!room.report(from, update)) return
                    deliver(from, update.sent)
                    if (room.state != before) publish(skip = from)
                }

                host && "online" in message -> {
                    room.online(field("seat").int, field("online").boolean)
                    publish()
                }

                host && "gone" in message -> {
                    room.remove(field("seat").int)
                    publish()
                }
            }
        } catch (_: IllegalArgumentException) {
            // Drop anything malformed. Only this room's key can seal a box the room accepts.
        } catch (_: GeneralSecurityException) {
            // A relay can inject or redirect frames, but not forge or move a sealed box.
        }
    }

    /** Host only. Shows the room locally, then sends each seat its own view. */
    private fun publish(skip: Int? = null) {
        if (seat == null || current.value is Connection.Ended) return
        current.value = Connection.Joined(code, room.state, 0)
        for (id in room.guests) if (id != skip) deliver(id, null)
    }

    private fun deliver(
        to: Int,
        echo: Long?,
    ) {
        val view = room.view(to) ?: return
        val box = keys.seal(true, to, Json.encodeToString(Snapshot(now(), view, ++sent, echo)))
        socket?.send(
            buildJsonObject {
                put("to", to)
                put("box", box)
            }.toString(),
        )
    }

    private fun report() {
        val box = keys.seal(false, seat ?: return, Json.encodeToString(guest.report()))
        socket?.send(buildJsonObject { put("box", box) }.toString())
    }

    private fun disconnected() {
        socket = null
        seat = null
        guest.reset()
        if (host) room.hostReady(room.state.sequence, false)
        if (current.value is Connection.Joined) {
            deadline = now() + 60000
            current.value = Connection.Reconnecting
        }
    }

    @Synchronized
    override fun onFailure(
        webSocket: WebSocket,
        t: Throwable,
        response: Response?,
    ) {
        if (socket === webSocket) disconnected()
    }

    @Synchronized
    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        webSocket.close(1000, null)
        if (socket !== webSocket) return
        disconnected()
        if (code in 4000..4999) current.value = Connection.Ended(code)
    }

    @Synchronized
    private fun command(
        sequence: Int,
        change: HostRoom.() -> Unit,
    ) {
        if (!host || (current.value as? Connection.Joined)?.state?.sequence != sequence) return
        room.change()
        publish()
    }

    override fun load(
        sequence: Int,
        item: PartyItem,
        autoplay: Boolean,
        playAnyway: Boolean,
    ) = command(sequence) { load(sequence, item, autoplay, playAnyway) }

    override fun status(
        sequence: Int,
        status: Participation,
    ) {
        if (host) {
            command(sequence) { hostReady(sequence, status == Participation.Ready) }
        } else {
            synchronized(this) { if (guest.status(sequence, status == Participation.Ready)) report() }
        }
    }

    override fun play(
        sequence: Int,
        anyway: Boolean,
    ) = command(sequence) { play(sequence, anyway) }

    override fun pause(sequence: Int) = command(sequence) { pause(sequence) }

    override fun seek(
        sequence: Int,
        ms: Long,
    ) = command(sequence) { seek(sequence, ms) }

    @Synchronized
    override fun requestPause() {
        if (host) return
        guest.ask()
        report()
    }

    @Synchronized
    override fun answerPause(accept: Boolean) {
        if (!host || current.value !is Connection.Joined) return
        room.answer(accept)
        publish()
    }

    @Synchronized
    override fun close() {
        if (current.value !is Connection.Ended) current.value = Connection.Ended(4000)
        socket?.send("""{"op":"leave"}""")
        socket?.close(1000, null)
        socket = null
        heartbeat.cancel()
    }
}

/** Poll on the playback thread. Ignore a single jitter sample, but seek immediately on a host seek. */
class Alignment {
    private var sequence = -1
    private var driftSince: Long? = null

    fun seekTarget(
        room: Connection.Joined,
        position: Long,
    ): Long? {
        val target = room.target
        val changed = room.state.sequence != sequence
        sequence = room.state.sequence
        val difference = abs(target - position)
        if (changed || difference > 250) {
            val since = driftSince ?: now().also { driftSince = it }
            if (!changed && room.playing && now() - since < 500) return null
            driftSince = null
            return target.takeIf { difference > 30 }
        }
        driftSince = null
        return null
    }
}
