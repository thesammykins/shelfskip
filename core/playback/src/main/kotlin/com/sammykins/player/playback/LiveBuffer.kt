package com.sammykins.player.playback

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.TreeMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Jellyfin sends an unseekable transport stream. Keep one reader on it even when the decoder pauses. */
class LiveBuffer private constructor(
    private val file: RandomAccessFile,
    private val capacity: Long,
) : Closeable {
    private val lock = ReentrantLock()
    private val available = lock.newCondition()
    private val index = TreeMap<Long, Long>()
    private var written = 0L
    private var ended = false

    @Volatile
    var firstMs = 0L
        private set

    @Volatile
    var edgeMs = 0L
        private set

    fun receive(input: InputStream) {
        val block = ByteArray(32 * 1024)
        var start = 0L
        try {
            while (true) {
                val count = input.read(block)
                if (count < 0) break
                val now = System.nanoTime()
                if (written == 0L) start = now
                append(block, count, (now - start) / 1_000_000)
            }
        } finally {
            lock.withLock {
                ended = true
                available.signalAll()
            }
        }
    }

    internal fun append(
        bytes: ByteArray,
        count: Int,
        atMs: Long,
    ) = lock.withLock {
        val offset = written % capacity
        val first = minOf(count.toLong(), capacity - offset).toInt()
        file.seek(offset)
        file.write(bytes, 0, first)
        if (first < count) {
            file.seek(0)
            file.write(bytes, first, count - first)
        }
        if (index.isEmpty() || atMs - index.lastKey() >= 250) index[atMs] = written
        written += count
        while (index.isNotEmpty() &&
            (index.getValue(index.firstKey()) < written - capacity || index.firstKey() < atMs - 600_000)
        ) {
            index.pollFirstEntry()
        }
        edgeMs = atMs
        firstMs = index.firstEntry()?.key ?: atMs
        available.signalAll()
    }

    internal fun offset(atMs: Long): Long =
        lock.withLock {
            index.floorEntry(atMs)?.value ?: index.firstEntry()?.value ?: written
        }

    internal fun read(
        position: Long,
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        lock.withLock {
            if (length == 0) return 0
            while (!ended && position >= written) {
                try {
                    available.await()
                } catch (_: InterruptedException) {
                    throw InterruptedIOException()
                }
            }
            if (position < written - capacity) throw IOException("Outside the live window")
            if (position >= written) return -1
            val start = position % capacity
            file.seek(start)
            file.read(bytes, offset, minOf(length.toLong(), written - position, capacity - start).toInt())
        }

    override fun close() =
        lock.withLock {
            ended = true
            available.signalAll()
            file.close()
        }

    companion object {
        /** Unlink immediately: a crash or profile change must not leave a playable copy in the cache. */
        fun open(
            directory: File,
            availableBytes: Long,
        ): LiveBuffer? {
            val limit = minOf(availableBytes / 4, 512L * 1024 * 1024)
            if (limit < 16L * 1024 * 1024) return null
            val path = File.createTempFile("live", null, directory)
            val file = RandomAccessFile(path, "rw")
            if (!path.delete()) {
                file.close()
                return null
            }
            return LiveBuffer(file, limit)
        }
    }
}
