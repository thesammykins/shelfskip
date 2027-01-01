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
    /** Whether Jellyfin tied the socket to the session. False if the socket was refused. */
    private val attached = CompletableFuture<Boolean>()
    private var socket: WebSocket? = null
    private var playing: JsonObject? = null
    private var released = false
    private var releasePending = false

    /** Jellyfin has ended this session. The stream stops too, unless someone else is watching the channel. */
    @Volatile
    var lost = false
        private set

    /** The stop may have arrived. Saved before sending it, in case the app ends before the reply. */
    private var stopped = false

    /**
     * Whether the socket outlived the last check-in. If a check-in arrives after Jellyfin has ended the session, Jellyfin
     * starts it again and says it holds the stream, but its place has already gone.
     */
    @Volatile
    private var outlived = CompletableFuture.completedFuture(true)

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

    fun close() = tuners.releases(server).release { release() }

    /** The stream never opened. */
    fun abandon() {
        socket?.cancel()
    }

    /** False when the server can't be reached or may not have received the stop. */
    private fun release(): Boolean {
        // No check-in starts after this. The last one's answer needs the lock free to get here.
        val last =
            synchronized(this) {
                released = true
                outlived
            }
        val held =
            try {
                last.get(5, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                true
            }
        return release(held)
    }

    /** [held] is false when Jellyfin has already given up this session's place. */
    @Synchronized
    private fun release(held: Boolean): Boolean {
        try {
            // Jellyfin ended a session it doesn't list, or has restarted. By now the same stream ID can be someone else's.
            val session = server.session(device)
            if (session != null && (holds(session) || !stopped) && held) {
                // An idle session keeps its hold after Jellyfin forgets what it plays. Starting again adds no other.
                if (!holds(session)) start()
                if (!hungUp()) stop()
            }
            tuners.forget(name)
        } catch (_: JellyfinError) {
            // Signed out, for one. Losing the socket releases the tuner, and the file is there for the next sign-in.
        } catch (_: IOException) {
            // Keep accepting the current reply while the release still needs a retry.
            releasePending = true
            if (outlived.getNow(false)) save()
            return false
        }
        releasePending = false
        socket?.cancel()
        return true
    }

    /**
     * Close the socket and wait for Jellyfin to end the session, which gives up its place exactly once. A stop can't
     * promise that: if the socket closes just before it arrives, Jellyfin counts both. False if there was no socket,
     * or Jellyfin hasn't noticed it close, as when the network went first.
     */
    private fun hungUp(): Boolean {
        if (!attached.getNow(false)) return false
        socket?.close(1000, null)
        repeat(10) {
            if (server.session(device) == null) return true
            Thread.sleep(100)
        }
        // Look once more right before the stop, so that there's as little time as possible for the two to cross.
        return server.session(device) == null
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
                put("outlived", outlived.getNow(false))
            },
        )

    /**
     * Jellyfin asks about every 50 seconds. It drops a silent socket after 60, and an idle session after 5 minutes. It
     * answers a KeepAlive with its own, so check in first: the answer shows the check-in reached a live session.
     */
    override fun onMessage(
        webSocket: WebSocket,
        text: String,
    ) {
        if ("ForceKeepAlive" in text) {
            attached.complete(true)
            checkIn()
            webSocket.send("""{"MessageType":"KeepAlive"}""")
        } else if ("KeepAlive" in text && outlived.complete(true)) {
            settle()
        }
    }

    @Synchronized
    private fun settle() {
        if (!released || releasePending) save()
    }

    @Synchronized
    private fun checkIn() {
        val playing = playing
        if (released || playing == null) return
        outlived = CompletableFuture()
        save()
        try {
            server.postOnce("Sessions/Playing/Progress", playing, device)
        } catch (_: NotSent) {
            outlived.complete(true)
            save()
        } catch (_: IOException) {
            // The next one is due well inside the five minutes.
        }
    }

    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        webSocket.close(1000, null)
        gone()
    }

    override fun onFailure(
        webSocket: WebSocket,
        t: Throwable,
        response: Response?,
    ) = gone()

    // A socket that was refused was never holding the stream.
    private fun gone() {
        if (!attached.complete(false)) lost = true
        outlived.complete(false)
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
                it.outlived = CompletableFuture.completedFuture(saved["outlived"] != JsonPrimitive(false))
            }
        }
    }
}
