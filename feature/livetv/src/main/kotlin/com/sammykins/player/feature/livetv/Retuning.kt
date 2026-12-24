package com.sammykins.player.feature.livetv

import com.sammykins.player.playback.LiveBuffer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException

/** The server or the connection stopped sending the channel. */
internal class StreamCut(
    cause: IOException,
) : IOException(cause)

/**
 * Watch a channel, tuning it again if the stream is cut. [play] returns true for a cut. A second cut within a minute
 * is left to the viewer.
 */
internal suspend fun <T : Closeable> keepWatching(
    tune: () -> T,
    play: suspend (T) -> Boolean,
) {
    var retuned = false
    while (true) {
        val live = if (retuned) retune(tune) else tune()
        val began = System.nanoTime()
        val cut =
            live.use {
                currentCoroutineContext().ensureActive()
                try {
                    play(it)
                } catch (_: StreamCut) {
                    true
                }
            }
        if (System.nanoTime() - began >= 60_000_000_000L) retuned = false
        if (!cut || retuned) return
        // The viewer can leave as the stream is cut. Don't take the tuner again for nobody.
        currentCoroutineContext().ensureActive()
        retuned = true
    }
}

/** Give a restarting proxy 15 seconds. A refused connection opened nothing, so only that is safe to repeat. */
private suspend fun <T> retune(tune: () -> T): T {
    repeat(15) {
        try {
            return tune()
        } catch (_: ConnectException) {
            delay(1_000)
        }
    }
    return tune()
}

/**
 * Keep reading [reader] into the buffer. When Jellyfin closes a tuner it goes quiet instead of ending the response, so
 * once the session is [lost], two seconds without data is a cut.
 */
internal suspend fun LiveBuffer.fill(
    reader: Call,
    lost: () -> Boolean,
) = coroutineScope {
    var quiet = false
    val watchdog =
        launch {
            while (!quiet) {
                val edge = edgeMs
                delay(2_000)
                if (lost() && edgeMs == edge) {
                    quiet = true
                    reader.cancel()
                }
            }
        }
    try {
        reader.execute().use {
            if (!it.isSuccessful) throw IOException("Tuner unavailable")
            receive(it.body.byteStream())
        }
    } catch (e: IOException) {
        if (quiet || !reader.isCanceled()) throw StreamCut(e)
    } finally {
        watchdog.cancel()
    }
}
