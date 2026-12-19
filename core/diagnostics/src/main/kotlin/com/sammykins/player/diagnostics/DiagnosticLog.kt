package com.sammykins.player.diagnostics

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The newest events in one small file. Callers format a line and return; one background thread
 * writes it. Nothing here sends anything anywhere.
 */
class DiagnosticLog(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var size: Pair<Int, Long>? = null
    private var last: Pair<String, Long>? = null

    // A burst beyond the queue is dropped rather than held in memory or allowed to block a caller.
    private val writer =
        ThreadPoolExecutor(
            1,
            1,
            10,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(PENDING),
            { task -> Thread(task, "Diagnostics").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy(),
        ).apply { allowCoreThreadTimeOut(true) }

    /** Notes an event and returns without touching storage. [name] is lower-case words joined by hyphens. */
    fun record(
        area: Area,
        name: String,
        values: Values.() -> Unit = {},
    ) {
        val event = event(area, name, values) ?: return
        writer.execute { write(event) }
    }

    /** Writes before returning, for a crash handler whose process is about to end. */
    fun recordNow(
        area: Area,
        name: String,
        values: Values.() -> Unit = {},
    ) {
        event(area, name, values)?.let(::write)
    }

    private fun event(
        area: Area,
        name: String,
        values: Values.() -> Unit,
    ): Event? {
        if (!Event.names.matches(name)) return null
        return Event(clock(), area, name, Values().apply(values).pairs)
    }

    /** Oldest first. Reads storage, so call it off the main thread. */
    fun events(): List<Event> =
        synchronized(lock) {
            try {
                file.readLines().mapNotNull(Event::parse).takeLast(MAX_EVENTS)
            } catch (_: IOException) {
                emptyList()
            }
        }

    fun clear() {
        synchronized(lock) {
            file.delete()
            size = 0 to 0L
            last = null
        }
    }

    private fun write(event: Event) {
        val line = event.line()
        val bytes = line.toByteArray()
        if (bytes.size >= MAX_LINE) return
        val body = line.substringAfter('\t')
        synchronized(lock) {
            // A failure that repeats every frame must not push out the events that led to it.
            last?.let { (text, at) -> if (text == body && event.atMillis - at in 0 until REPEAT_MILLIS) return }
            last = body to event.atMillis
            try {
                var (count, length) = size ?: measure()
                file.parentFile?.mkdirs()
                Files.write(
                    file.toPath(),
                    bytes + '\n'.code.toByte(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                )
                count += 1
                length += bytes.size + 1
                size = if (count > MAX_EVENTS || length > MAX_BYTES) trim() else count to length
            } catch (_: IOException) {
                // Diagnostics never get in the app's way. A full disk loses the event.
                size = null
            }
        }
    }

    private fun measure(): Pair<Int, Long> {
        if (!file.exists()) return 0 to 0L
        // A record that grew past its limit some other way, such as a restored backup, starts again.
        if (file.length() > MAX_BYTES) return trim()
        // A process that died partway through a line must not swallow the next event into it.
        val torn =
            RandomAccessFile(file, "r").use {
                it.length() > 0 &&
                    it.apply { seek(length() - 1) }.read() != '\n'.code
            }
        if (torn) Files.write(file.toPath(), byteArrayOf('\n'.code.toByte()), StandardOpenOption.APPEND)
        return file.useLines { it.count() } to file.length()
    }

    /** Rewrites the file with the newest events, well inside both limits, so trims stay rare. */
    private fun trim(): Pair<Int, Long> {
        val kept = ArrayDeque<String>()
        var length = 0L
        file.useLines { lines ->
            for (line in lines) {
                if (Event.parse(line) == null) continue
                kept.addLast(line)
                length += line.toByteArray().size + 1
                while (kept.size > KEEP_EVENTS || length > KEEP_BYTES) {
                    length -= kept.removeFirst().toByteArray().size + 1
                }
            }
        }
        val next = File(file.path + ".next")
        next.writeText(kept.joinToString("") { "$it\n" })
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return kept.size to length
    }

    companion object {
        const val MAX_EVENTS = 200
        const val MAX_BYTES = 48L * 1024
        private const val KEEP_EVENTS = 150
        private const val KEEP_BYTES = 36L * 1024
        private const val MAX_LINE = 1024
        private const val PENDING = 64
        private const val REPEAT_MILLIS = 5_000L
    }
}

/** The app's one record. Empty until the application installs a log, so callers never check. */
object Diagnostics {
    @Volatile
    var log: DiagnosticLog? = null

    fun record(
        area: Area,
        name: String,
        values: Values.() -> Unit = {},
    ) {
        log?.record(area, name, values)
    }
}
