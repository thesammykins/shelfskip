package com.sammykins.player.shared

import android.os.StatFs
import android.os.SystemClock
import coil3.disk.DiskCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs

private const val MIB = 1024L * 1024
private const val RESERVE = 512 * MIB
private const val DAY = 24 * 60 * 60 * 1000L

/** The most a whole library may take. */
internal const val LIBRARY_CACHE = 512 * MIB

/** Home alone, with room for shelves that change. */
internal const val HOME_CACHE = 64 * MIB

/** One Coil journal for both visible and prefetched artwork. Only accessed from the fetchers' IO threads. */
internal class ArtworkCache(
    private val volume: File,
    /** The viewer's limit in bytes. Zero saves nothing. */
    private val limit: () -> Long,
) : DiskCache {
    override val directory = volume.resolve("coil3_disk_cache").toOkioPath()
    override val fileSystem = FileSystem.SYSTEM
    private var disk = open(LIBRARY_CACHE)
    private val inUse = mutableSetOf<Any>()
    private val maintenance = CoroutineScope(Dispatchers.IO)
    private var trimPending = false
    private var nextCheck = 0L
    private var budget: Long? = null

    private fun open(bytes: Long) =
        DiskCache
            .Builder()
            .directory(directory)
            .maxSizeBytes(bytes)
            .build()

    private fun reopen(bytes: Long) {
        disk.shutdown()
        disk = open(bytes)
    }

    @get:Synchronized
    override val size: Long get() = occupiedBytes() ?: 0L

    // Coil's first size read creates the journal. Don't create one on a full volume.
    private fun occupiedBytes() = onDisk { if ((budget ?: 0L) > 0L || fileSystem.exists(directory)) disk.size else 0L }

    @get:Synchronized
    override val maxSize: Long
        get() {
            val now = SystemClock.elapsedRealtime()
            if (now >= nextCheck) {
                nextCheck = now + 10_000
                val occupied = occupiedBytes() ?: return 0L
                budget = capacity(occupied)
                resizeWhenIdle(occupied)
            }
            return budget ?: 0L
        }

    private fun capacity(occupied: Long): Long? =
        try {
            // Count reclaimable artwork once, so filling the cache won't push it into a smaller tier.
            val available = StatFs(volume.absolutePath).availableBytes + occupied
            val share = (available - RESERVE).coerceAtLeast(0) / 16
            if (share < 8 * MIB) 0L else share.takeHighestOneBit().coerceAtMost(limit())
        } catch (_: IllegalArgumentException) {
            null // StatFs can't read this volume. Don't discard cached posters on a failed probe.
        }

    private inline fun <T> onDisk(action: () -> T): T? =
        try {
            action()
        } catch (_: IOException) {
            budget = null // Let Coil use the network response directly until the next storage check.
            null
        }

    // Coil fixes its limit at construction. Keep its journal open until we actually need to evict.
    private fun resizeWhenIdle(occupied: Long) {
        val limit = budget ?: return
        if (inUse.isNotEmpty() || disk.maxSize == limit) return
        if (limit > disk.maxSize || (occupied == 0L && limit > 0L)) {
            reopen(limit)
        } else if (occupied > limit && !trimPending) {
            trimPending = true
            maintenance.launch {
                delay(100) // Give the current batch of visible posters first access to the disk.
                trim()
            }
        }
    }

    @Synchronized
    private fun trim() {
        trimPending = false
        val limit = budget ?: return
        if (inUse.isNotEmpty() || disk.maxSize <= limit) return
        onDisk {
            if (disk.size <= limit) return
            forgetLibraries() // Some of their files are about to go.
            if (limit == 0L) {
                disk.clear()
            } else {
                reopen(limit)
                // Closing an initialized cache runs Coil's LRU trim even without another write.
                if (disk.size > limit) reopen(limit)
            }
        }
    }

    @Synchronized
    override fun openSnapshot(key: String): DiskCache.Snapshot? =
        if (maxSize == 0L) null else onDisk { disk.openSnapshot(key)?.let(::track) }

    // A decoder can still be using the old cache when the budget drops. Don't grow it while waiting.
    private fun canWrite(): Boolean {
        val limit = maxSize
        return limit > 0L && (disk.maxSize <= limit || disk.size <= limit)
    }

    @Synchronized
    override fun openEditor(key: String): DiskCache.Editor? =
        onDisk { if (canWrite()) disk.openEditor(key)?.let(::track) else null }

    private fun track(snapshot: DiskCache.Snapshot): DiskCache.Snapshot {
        inUse += snapshot
        return object : DiskCache.Snapshot by snapshot {
            override fun close() = finish(snapshot) { snapshot.close() }

            override fun closeAndOpenEditor() =
                finish(snapshot) {
                    if (canWrite()) {
                        snapshot.closeAndOpenEditor()?.let(::track)
                    } else {
                        snapshot.close()
                        null
                    }
                }
        }
    }

    private fun track(editor: DiskCache.Editor): DiskCache.Editor {
        inUse += editor
        return object : DiskCache.Editor by editor {
            override fun commit() = finish(editor) { editor.commit() }

            override fun commitAndOpenSnapshot() = finish(editor) { editor.commitAndOpenSnapshot()?.let(::track) }

            override fun abort() = finish(editor) { editor.abort() }
        }
    }

    private inline fun <T> finish(
        handle: Any,
        action: () -> T,
    ): T =
        synchronized(this) {
            try {
                action()
            } finally {
                inUse -= handle
                if (inUse.isEmpty() && budget != disk.maxSize) resizeWhenIdle(disk.size)
            }
        }

    @Synchronized
    override fun remove(key: String) = disk.remove(key)

    @Synchronized
    override fun clear() {
        forgetLibraries()
        disk.clear()
    }

    private fun file(name: String) = File(directory.toFile(), name)

    // Kept beside the artwork, so Android clearing the cache clears this too.
    private fun record(library: String) = file("saved-${UUID.nameUUIDFromBytes(library.toByteArray())}")

    /** Whether [library] was last saved in full over a day ago, or its files are gone. */
    fun libraryDue(library: String) = abs(System.currentTimeMillis() - record(library).lastModified()) > DAY

    fun librarySaved(library: String) {
        val record = record(library)
        try {
            record.createNewFile()
        } catch (_: IOException) {
            return // Only costs another look through the library.
        }
        record.setLastModified(System.currentTimeMillis())
    }

    fun forgetLibraries() {
        directory.toFile().listFiles { file -> file.name.startsWith("saved-") }?.forEach(File::delete)
    }

    /**
     * Before build 420, artwork was saved as JPEG under addresses nothing asks for now. A heavily used cache was
     * full of it, which left a library no room. Frees that space once. False while a picture is being read.
     */
    fun dropOldArtwork(): Boolean {
        val done = file("webp")
        if (done.exists()) return true
        val bodies = directory.toFile().listFiles { file -> file.name.endsWith(".1") } ?: return true
        val old =
            bodies.filterNot(::isWebp).sumOf { it.length() + File(it.path.removeSuffix("1") + "0").length() }
        return synchronized(this) {
            if (inUse.isNotEmpty()) return false
            onDisk {
                if (old > 0) {
                    // Nothing has read the old files since the update, so they are the first Coil evicts.
                    val keep = disk.size - old
                    val limit = disk.maxSize
                    if (keep > 0) {
                        reopen(keep)
                        disk.size
                        reopen(limit)
                    } else {
                        disk.clear()
                    }
                }
                done.createNewFile()
            }
            true
        }
    }

    private fun isWebp(file: File): Boolean =
        try {
            val start = file.inputStream().use { input -> ByteArray(12).also { input.read(it) } }
            start.decodeToString(8, 12) == "WEBP"
        } catch (_: IOException) {
            true // Evicted since it was listed.
        }

    /** Apply a changed [limit] now rather than at the next check. */
    @Synchronized
    fun recheck() {
        nextCheck = 0L
        maxSize
    }

    @Synchronized
    override fun shutdown() {
        maintenance.cancel()
        budget = null
        nextCheck = Long.MAX_VALUE
        disk.shutdown()
    }
}
