package com.sammykins.player.jellyfin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * The Jellyfin tuners this device has open. Each has a file in [directory] until its release is confirmed, because
 * Android can end the app first. The files hold no credentials. Use one of these for the life of the app.
 */
class Tuners(
    private val directory: File,
) {
    private val ours = ConcurrentHashMap.newKeySet<String>()
    private val releases = ConcurrentHashMap<String, TunerReleases>()

    /** Release what an earlier run of the app left open. [login] finds the viewer who opened it. */
    fun finish(login: (storageId: String) -> Jellyfin?) {
        for (file in directory.listFiles().orEmpty()) {
            if (file.name in ours) continue
            val saved =
                try {
                    Json.parseToJsonElement(file.readText()).jsonObject
                } catch (_: IOException) {
                    continue
                } catch (_: IllegalArgumentException) {
                    file.delete()
                    continue
                }
            val server = saved.text("viewer")?.let(login) ?: continue
            val session = TunerSession.restore(server, this, file.name, saved)
            if (session == null) {
                file.delete()
            } else if (ours.add(file.name)) {
                session.close()
            }
        }
    }

    /** What this viewer still has to release goes before their next tune. */
    internal fun finish(server: Jellyfin) {
        finish { id -> server.takeIf { it.storageId == id } }
        releases(server).flush()
    }

    internal fun session(
        server: Jellyfin,
        playSession: String,
    ): TunerSession {
        val name = UUID.randomUUID().toString()
        ours += name
        return TunerSession(server, this, name, server.sessionDevice(playSession))
    }

    internal fun releases(server: Jellyfin) = releases.computeIfAbsent(server.storageId) { TunerReleases() }

    @Synchronized
    internal fun save(
        name: String,
        state: JsonObject,
    ) {
        try {
            directory.mkdirs()
            val whole = File("$directory.new")
            whole.writeText(state.toString())
            whole.renameTo(File(directory, name))
        } catch (_: IOException) {
            // With no storage left, the socket and this run of the app still release it.
        }
    }

    internal fun forget(name: String) {
        File(directory, name).delete()
    }
}

/** Releases that still have to reach one server. They go before the next tune, or in the background without one. */
internal class TunerReleases {
    private val waiting = ArrayDeque<() -> Boolean>()
    private var retrying = false

    /** [attempt] returns false while it needs another try. */
    @Synchronized
    fun release(attempt: () -> Boolean) {
        waiting += attempt
        flush()
    }

    @Synchronized
    fun flush() {
        while (waiting.isNotEmpty()) {
            if (!waiting.first()()) return retryLater()
            waiting.removeFirst()
        }
    }

    private fun retryLater() {
        if (retrying) return
        retrying = true
        thread(isDaemon = true, name = "Release tuner") {
            var wait = 5_000L
            do {
                Thread.sleep(wait)
                wait = (wait * 2).coerceAtMost(60_000)
            } while (!sent())
        }
    }

    @Synchronized
    private fun sent(): Boolean {
        flush()
        if (waiting.isEmpty()) retrying = false
        return waiting.isEmpty()
    }
}
