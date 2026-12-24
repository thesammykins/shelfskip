package com.sammykins.player.jellyfin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One tune's own Jellyfin session. Jellyfin counts a stream's viewers without telling them apart, so releasing it
 * twice takes someone else's place. It does know which session holds a place, so ask before stopping one again.
 */
internal class TunerSession(
    private val server: Jellyfin,
    private val tuners: Tuners,
    private val name: String,
    private val device: SessionDevice,
) : WebSocketListener() {
    private val attached = CompletableFuture<Unit>()
    private var socket: WebSocket? = null
    private var playing: JsonObject? = null
    private var released = false

    /** The stop may have arrived. Saved before sending it, in case the app ends before the reply. */
    private var stopped = false

    /**
     * Jellyfin releases the tuner by itself when this socket closes, as it does when Android ends the app. Its first
     * message means the socket belongs to the session. Some proxies refuse sockets, so tune without one if need be.
     */
    fun attach() {
        socket = server.socket(device, this)
        try {
            attached.get(5, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            socket?.cancel()
        }
    }

    /** Hold the stream for this session. */
    @Synchronized
    fun register(
        item: String,
        source: String,
        session: String,
        live: String,
    ) {
        playing =
            buildJsonObject {
                put("ItemId", item)
                put("MediaSourceId", source)
                put("PlaySessionId", session)
                put("LiveStreamId", live)
                put("PlayMethod", "DirectStream")
            }
        save()
        try {
            start()
        } catch (e: IOException) {
            val held =
                try {
                    holds(server.session(device))
                } catch (_: IOException) {
                    false
                }
            if (!held) {
                close()
                throw e
            }
        }
    }

    fun close() = tuners.releases(server).release(::release)

    /** The stream never opened. */
    fun abandon() {
        socket?.cancel()
    }

    /** False when the server can't be reached or may not have received the stop. */
    @Synchronized
    private fun release(): Boolean {
        released = true
        try {
            // Jellyfin ended a session it doesn't list, or has restarted. By now the same stream ID can be someone else's.
            val session = server.session(device)
            if (session != null && (holds(session) || !stopped)) {
                // An idle session keeps its hold after Jellyfin forgets what it plays. Starting again adds no other.
                if (!holds(session)) start()
                stop()
            }
            tuners.forget(name)
        } catch (_: JellyfinError) {
            // Signed out, for one. Losing the socket releases the tuner, and the file is there for the next sign-in.
        } catch (_: IOException) {
            return false
        }
        socket?.cancel()
        return true
    }

    private fun start() = server.postOnce("Sessions/Playing", checkNotNull(playing), device)

    private fun stop() {
        stopped = true
        save()
        try {
            server.postOnce("Sessions/Playing/Stopped", checkNotNull(playing), device)
        } catch (e: NotSent) {
            stopped = false
            save()
            throw e
        }
    }

    private fun holds(session: JsonObject?) =
        (session?.get("PlayState") as? JsonObject)?.text("LiveStreamId") == playing?.text("LiveStreamId")

    private fun save() =
        tuners.save(
            name,
            buildJsonObject {
                put("viewer", server.storageId)
                put("device", device.id)
                put("playing", checkNotNull(playing))
                put("stopped", stopped)
            },
        )

    /** Jellyfin asks about every 50 seconds. It drops a silent socket after 60, and an idle session after 5 minutes. */
    override fun onMessage(
        webSocket: WebSocket,
        text: String,
    ) {
        if ("ForceKeepAlive" !in text) return
        attached.complete(Unit)
        webSocket.send("""{"MessageType":"KeepAlive"}""")
        checkIn()
    }

    @Synchronized
    private fun checkIn() {
        if (released) return
        try {
            server.postOnce("Sessions/Playing/Progress", playing ?: return, device)
        } catch (_: IOException) {
            // The next one is due well inside the five minutes.
        }
    }

    override fun onFailure(
        webSocket: WebSocket,
        t: Throwable,
        response: Response?,
    ) {
        attached.complete(Unit)
    }

    companion object {
        /** Null when [saved] isn't something [save] wrote. */
        fun restore(
            server: Jellyfin,
            tuners: Tuners,
            name: String,
            saved: JsonObject,
        ): TunerSession? {
            val device = saved.text("device") ?: return null
            val playing = saved["playing"] as? JsonObject ?: return null
            if (playing.text("LiveStreamId").isNullOrBlank()) return null
            return TunerSession(server, tuners, name, SessionDevice(device)).also {
                it.playing = playing
                it.stopped = saved["stopped"] != JsonPrimitive(false)
            }
        }
    }
}
