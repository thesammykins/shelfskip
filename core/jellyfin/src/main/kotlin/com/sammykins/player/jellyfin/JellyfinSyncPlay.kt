package com.sammykins.player.jellyfin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

data class SyncPlayGroup(
    val id: String,
    val name: String,
    val participants: List<String>,
)

data class SyncPlayItem(
    val itemId: String,
    val entryId: String,
)

/** A server timeline starts at [positionMs] on the device's monotonic clock. */
data class SyncPlayTimeline(
    val positionMs: Long,
    val atNanos: Long,
    val playing: Boolean,
) {
    fun positionAt(nowNanos: Long): Long =
        positionMs + if (playing) TimeUnit.NANOSECONDS.toMillis((nowNanos - atNanos).coerceAtLeast(0)) else 0
}

sealed interface SyncPlayState {
    data object Disconnected : SyncPlayState

    data class Waiting(
        val groupId: String,
    ) : SyncPlayState

    data class InGroup(
        val group: SyncPlayGroup,
        val queue: List<SyncPlayItem> = emptyList(),
        val item: SyncPlayItem? = null,
        val timeline: SyncPlayTimeline? = null,
        /** Increments even when Jellyfin asks for the same item and position again. */
        val prepare: Long = 0,
    ) : SyncPlayState

    data class Rejected(
        val reason: Reason,
    ) : SyncPlayState {
        enum class Reason { MissingGroup, NoLibraryAccess, NotInGroup }
    }
}

/** One group per signed-in device. The caller owns this session and closes it on account switch. */
class JellyfinSyncPlay internal constructor(
    private val server: Jellyfin,
    private val device: SessionDevice,
) {
    private val serial = Mutex()
    private val current = MutableStateFlow<SyncPlayState>(SyncPlayState.Disconnected)
    val state = current.asStateFlow()

    private var groupId: String? = null
    private var connection: Connection? = null
    private var clock: Pair<Instant, Long>? = null
    private var lastCommand: Instant? = null
    private var lastQueue: Instant? = null
    private var prepare = 0L

    suspend fun groups(): List<SyncPlayGroup> =
        withContext(Dispatchers.IO) {
            server.list("SyncPlay/List").mapNotNull { it.group() }
        }

    suspend fun create(
        scope: CoroutineScope,
        name: String,
    ) = start(scope, null, name.trim())

    suspend fun join(
        scope: CoroutineScope,
        id: String,
    ) = start(scope, checkNotNull(syncId(id)), null)

    private suspend fun start(
        scope: CoroutineScope,
        id: String?,
        name: String?,
    ) = withContext(Dispatchers.IO) {
        serial.withLock {
            check(connection == null)
            val opened = Connection()
            try {
                opened.attach()
                val target =
                    id ?: server
                        .post(
                            "SyncPlay/New",
                            buildJsonObject {
                                require(!name.isNullOrBlank())
                                put("GroupName", name)
                            },
                        ).group()
                        ?.id ?: throw IOException("Jellyfin did not return a SyncPlay group")
                if (id != null) rejoin(id)
                groupId = target
                connection = opened
                current.value = SyncPlayState.Waiting(target)
                scope.launch(Dispatchers.IO) { follow(opened) }
                Unit
            } catch (e: Exception) {
                opened.close()
                throw e
            }
        }
    }

    suspend fun leave() =
        withContext(Dispatchers.IO) {
            serial.withLock {
                if (groupId == null) return@withLock
                try {
                    server.post("SyncPlay/Leave", empty)
                } finally {
                    clear(SyncPlayState.Disconnected)
                }
                Unit
            }
        }

    suspend fun setQueue(
        ids: List<String>,
        index: Int,
        positionMs: Long,
    ) = send(
        "SetNewQueue",
        buildJsonObject {
            require(index in ids.indices)
            put("PlayingQueue", JsonArray(ids.map { JsonPrimitive(checkNotNull(syncId(it))) }))
            put("PlayingItemPosition", index)
            put("StartPositionTicks", ticks(positionMs))
        },
    )

    suspend fun pause() = send("Pause")

    suspend fun play() = send("Unpause")

    suspend fun stop() = send("Stop")

    suspend fun seek(positionMs: Long) = send("Seek", buildJsonObject { put("PositionTicks", ticks(positionMs)) })

    suspend fun next(item: SyncPlayItem) = send("NextItem", buildJsonObject { put("PlaylistItemId", item.entryId) })

    suspend fun select(item: SyncPlayItem) =
        send(
            "SetPlaylistItem",
            buildJsonObject {
                put("PlaylistItemId", item.entryId)
            },
        )

    suspend fun ready(
        item: SyncPlayItem,
        positionMs: Long,
        playing: Boolean,
        buffering: Boolean,
    ) = withContext(Dispatchers.IO) {
        serial.withLock {
            val active = current.value as? SyncPlayState.InGroup ?: return@withLock
            if (item != active.item) return@withLock
            val (serverTime, localTime) = clock ?: return@withLock
            val whenUtc = serverTime.plusNanos(System.nanoTime() - localTime)
            server.post(
                "SyncPlay/${if (buffering) "Buffering" else "Ready"}",
                buildJsonObject {
                    put("When", whenUtc.toString())
                    put("PositionTicks", ticks(positionMs))
                    put("IsPlaying", playing)
                    put("PlaylistItemId", item.entryId)
                },
            )
            Unit
        }
    }

    private suspend fun send(
        action: String,
        body: JsonObject = empty,
    ) = withContext(Dispatchers.IO) {
        serial.withLock {
            check(current.value is SyncPlayState.InGroup)
            server.post("SyncPlay/$action", body)
            Unit
        }
    }

    private suspend fun follow(first: Connection) {
        var socket = first
        val initial = first
        try {
            while (currentCoroutineContext().isActive) {
                try {
                    while (true) {
                        val message = withTimeout(70_000) { socket.inbox.receive() }
                        val active =
                            serial.withLock {
                                if (connection !== socket) return@withLock false
                                receive(message)
                                connection === socket
                            }
                        if (!active) return
                    }
                } catch (_: IOException) {
                    // The queue is authoritative. Get a fresh copy rather than replaying requests.
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    // A proxy can drop inbound frames while leaving the TCP connection open.
                }
                while (currentCoroutineContext().isActive) {
                    val target =
                        serial.withLock {
                            if (connection !== socket) return
                            groupId?.also { current.value = SyncPlayState.Waiting(it) }
                        } ?: return
                    socket.close()
                    delay(1_000)
                    val replacement = Connection()
                    try {
                        replacement.attach()
                        serial.withLock {
                            if (connection !== socket) return
                            rejoin(target)
                            connection = replacement
                            socket = replacement
                        }
                        break
                    } catch (e: IOException) {
                        if (e is JellyfinError && e.status in setOf(401, 403)) {
                            serial.withLock {
                                if (connection ===
                                    socket
                                ) {
                                    clear(SyncPlayState.Rejected(SyncPlayState.Rejected.Reason.NotInGroup))
                                }
                            }
                            return
                        }
                    } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                        // Try again while the caller still owns the group.
                    } finally {
                        if (socket !== replacement) replacement.close()
                    }
                }
            }
        } finally {
            socket.close()
            if (socket !== initial) initial.close()
            withContext(kotlinx.coroutines.NonCancellable) {
                serial.withLock {
                    if (connection === socket) clear(SyncPlayState.Disconnected)
                }
            }
        }
    }

    private fun rejoin(id: String) {
        server.post("SyncPlay/Join", buildJsonObject { put("GroupId", id) })
    }

    private fun clear(state: SyncPlayState) {
        connection?.close()
        connection = null
        groupId = null
        clock = null
        lastCommand = null
        lastQueue = null
        current.value = state
    }

    private fun receive(message: JsonObject) {
        val kind = message.text("MessageType")
        val data = message["Data"] as? JsonObject
        if (kind == "KeepAlive" && groupId != null &&
            clock?.let { System.nanoTime() - it.second > 60_000_000_000 } == true
        ) {
            syncClock()
        }
        if (data == null) return
        if (kind == "SyncPlayGroupUpdate") {
            val reason =
                when (data.text("Type")) {
                    "GroupDoesNotExist" -> SyncPlayState.Rejected.Reason.MissingGroup
                    "LibraryAccessDenied" -> SyncPlayState.Rejected.Reason.NoLibraryAccess
                    "NotInGroup" -> SyncPlayState.Rejected.Reason.NotInGroup
                    else -> null
                }
            if (reason != null) {
                clear(SyncPlayState.Rejected(reason))
                return
            }
        }
        val id = syncId(data.text("GroupId")) ?: return
        if (id != groupId) return
        val active = current.value as? SyncPlayState.InGroup
        when (kind) {
            "SyncPlayCommand" -> {
                if (active != null) command(active, data)
            }

            "SyncPlayGroupUpdate" -> {
                when (data.text("Type")) {
                    "GroupJoined" -> {
                        val group = (data["Data"] as? JsonObject)?.group() ?: return
                        if (group.id != id) return
                        syncClock()
                        lastCommand = null
                        lastQueue = null
                        current.value = SyncPlayState.InGroup(group)
                    }

                    "GroupLeft" -> {
                        clear(SyncPlayState.Disconnected)
                    }

                    "UserJoined", "UserLeft" -> {
                        if (active != null) {
                            server.get("SyncPlay/$id").group()?.let { current.value = active.copy(group = it) }
                        }
                    }

                    "PlayQueue" -> {
                        if (active != null) {
                            (data["Data"] as? JsonObject)?.let { queue(active, it) }
                        }
                    }
                }
            }
        }
    }

    private fun queue(
        active: SyncPlayState.InGroup,
        data: JsonObject,
    ) {
        val updated = data.instant("LastUpdate") ?: return
        if (lastQueue?.isAfter(updated) == true) return
        val list = data["Playlist"] as? JsonArray ?: return
        val queue =
            list.map { entry ->
                val row = entry as? JsonObject ?: return
                SyncPlayItem(syncId(row.text("ItemId")) ?: return, syncId(row.text("PlaylistItemId")) ?: return)
            }
        val index = (data["PlayingItemIndex"] as? JsonPrimitive)?.intOrNull ?: return
        val item = queue.getOrNull(index)
        if (item == null && index != -1) return
        val reason = data.text("Reason")
        lastQueue = updated
        if (item != active.item || reason in resets) {
            lastCommand = null
            val position = (data["StartPositionTicks"] as? JsonPrimitive)?.longOrNull ?: 0
            current.value =
                active.copy(
                    queue = queue,
                    item = item,
                    timeline =
                        item?.let {
                            SyncPlayTimeline(position.coerceAtLeast(0) / 10_000, System.nanoTime(), false)
                        },
                    prepare = ++prepare,
                )
        } else {
            current.value = active.copy(queue = queue)
        }
    }

    private fun command(
        active: SyncPlayState.InGroup,
        data: JsonObject,
    ) {
        val emitted = data.instant("EmittedAt") ?: return
        if (lastCommand?.let { !emitted.isAfter(it) } == true || lastQueue?.isAfter(emitted) == true) return
        val action = data.text("Command")
        if (action == "Stop") {
            lastCommand = emitted
            lastQueue = emitted
            current.value = active.copy(queue = emptyList(), item = null, timeline = null)
            return
        }
        if (action !in commands || active.item?.entryId != syncId(data.text("PlaylistItemId"))) return
        val (serverTime, localTime) = clock ?: return
        val time = data.instant("When") ?: return
        val elapsed = time.toEpochMilli() - serverTime.toEpochMilli()
        val position = (data["PositionTicks"] as? JsonPrimitive)?.longOrNull ?: return
        lastCommand = emitted
        current.value =
            active.copy(
                timeline =
                    SyncPlayTimeline(
                        position.coerceAtLeast(0) / 10_000,
                        localTime + TimeUnit.MILLISECONDS.toNanos(elapsed),
                        action == "Unpause",
                    ),
                prepare = if (action == "Seek") ++prepare else active.prepare,
            )
    }

    private fun syncClock() {
        val before = System.nanoTime()
        val time = server.get("GetUtcTime")
        val after = System.nanoTime()
        val received = time.instant("RequestReceptionTime") ?: throw IOException("Missing Jellyfin clock")
        val sent = time.instant("ResponseTransmissionTime") ?: throw IOException("Missing Jellyfin clock")
        val latency =
            (
                after - before -
                    java.time.Duration
                        .between(received, sent)
                        .toNanos()
            ).coerceAtLeast(0) / 2
        clock = sent.plusNanos(latency) to after
        server.post("SyncPlay/Ping", buildJsonObject { put("Ping", TimeUnit.NANOSECONDS.toMillis(latency)) })
    }

    private inner class Connection : WebSocketListener() {
        private val opened = CompletableDeferred<Unit>()
        private var socket: WebSocket? = null
        val inbox = Channel<JsonObject>(64)

        suspend fun attach() {
            socket = server.socket(device, this)
            withTimeout(8_000) { opened.await() }
        }

        fun close() {
            inbox.close(IOException("SyncPlay socket closed"))
            socket?.close(1000, null)
        }

        override fun onMessage(
            webSocket: WebSocket,
            text: String,
        ) {
            val message = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return
            when (message.text("MessageType")) {
                "ForceKeepAlive" -> {
                    webSocket.send("""{"MessageType":"KeepAlive"}""")
                    opened.complete(Unit)
                }
            }
            if (inbox.trySend(message).isFailure) webSocket.cancel()
        }

        override fun onClosing(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            close()
        }

        override fun onFailure(
            webSocket: WebSocket,
            t: Throwable,
            response: Response?,
        ) {
            val error = IOException("Jellyfin SyncPlay connection lost", t)
            opened.completeExceptionally(error)
            inbox.close(error)
        }
    }
}

private val empty = JsonObject(emptyMap())
private val resets = setOf("NewPlaylist", "SetCurrentItem", "NextItem", "PreviousItem")
private val commands = setOf("Pause", "Seek", "Unpause")
private val guid = Regex("[a-fA-F0-9]{32}")

private fun syncId(value: String?): String? {
    val compact = value?.replace("-", "") ?: return null
    if (!guid.matches(compact)) return null
    return compact.lowercase()
}

private fun ticks(positionMs: Long): Long = Math.multiplyExact(positionMs.coerceAtLeast(0), 10_000)

private fun JsonObject.group(): SyncPlayGroup? {
    return SyncPlayGroup(
        syncId(text("GroupId")) ?: return null,
        text("GroupName") ?: return null,
        (get("Participants") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
    )
}
