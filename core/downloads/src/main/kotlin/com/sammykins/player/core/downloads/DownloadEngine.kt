package com.sammykins.player.core.downloads

import com.sammykins.player.diagnostics.Area
import com.sammykins.player.diagnostics.Diagnostics
import com.sammykins.player.diagnostics.Field
import com.sammykins.player.model.DownloadQuality
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

class DownloadEngine internal constructor(
    private val store: DownloadStore,
    private val source: OriginalSource,
    /** The most every viewer's downloads may take between them, or null for no limit. */
    private val limit: suspend () -> Long? = { null },
    private val directory: (DownloadVolume) -> Path?,
) {
    private val transferLock = Mutex()

    // Serialize deletion with the start of a write, not with the entire transfer of another file.
    private val fileGate = Mutex()
    private var writer: Pair<Int, CompletableDeferred<Unit>>? = null

    @Volatile
    private var active: Pair<Int, DownloadState>? = null

    /** Viewers the running batch passes over. */
    private val signedOut = ConcurrentHashMap.newKeySet<String>()

    suspend fun enqueue(
        part: OriginalPart,
        volume: DownloadVolume,
        snapshot: OfflineSnapshot,
        batch: Boolean = false,
    ): Int = store.insert(StoredDownload(0, part, volume, snapshot, null, batch))

    suspend fun get(id: Int): Download? = withContext(Dispatchers.IO) { store.get(id)?.let(::snapshot) }

    /** Process-wide scheduling list without poster bytes. Use [get] for the full snapshot. */
    suspend fun list(batchOnly: Boolean = false): List<Download> =
        withContext(Dispatchers.IO) { store.queue(batchOnly).map(::snapshot) }

    internal fun partialBytes(row: Download): Long = row.partialFile?.sizeIfPresent() ?: 0L

    // Room reloads posters only on table changes. Mounts and transfer progress can change without one.
    private val ticks =
        flow {
            while (true) {
                emit(Unit)
                delay(1_000)
            }
        }

    internal fun updates(serverId: String) = store.rows(serverId).combine(ticks) { rows, _ -> rows.map(::snapshot) }

    internal suspend fun updateMetadata(changes: List<MetadataChange>) {
        if (changes.isNotEmpty()) fileGate.withLock { store.updateMetadata(changes) }
    }

    internal suspend fun recordFailure(
        id: Int,
        reason: DownloadFailure?,
    ) = store.failure(id, reason)

    internal suspend fun batch(
        id: Int,
        member: Boolean,
    ) = store.batch(id, member)

    internal suspend fun pause(
        id: Int,
        paused: Boolean,
    ) = store.pause(id, paused)

    /** Lets a batch already running try [row]'s viewer again, now that they have signed in. */
    internal suspend fun retryInBatch(row: Download) {
        recordFailure(row.id, null)
        signedOut -= row.part.serverId
    }

    /** What the limit leaves for new downloads, or null without one. */
    internal suspend fun allowance(): Long? = limit()?.let { it - used() }

    /** Finished or not, on storage that is in. */
    private suspend fun used(): Long =
        withContext(Dispatchers.IO) {
            store.queue(batchOnly = false).sumOf { row ->
                val root = directory(row.volume) ?: return@sumOf 0L
                root.resolve("${row.id}.original").sizeIfPresent() ?: root.resolve("${row.id}.part").sizeIfPresent()
                    ?: 0L
            }
        }

    /**
     * Transfers the batch's members one at a time, oldest first. A member leaves the batch once it
     * is ready or fails for a reason the user must act on. A lost sign-in or missing card must
     * not prevent other viewers or volumes from making progress.
     */
    internal suspend fun drainBatch(source: OriginalSource?): DownloadState? {
        signedOut.clear()
        val missing = mutableSetOf<DownloadVolume>()
        var blocked: DownloadState? = null
        while (true) {
            val next =
                withContext(Dispatchers.IO) {
                    val members = store.queue(batchOnly = true)
                    members.firstOrNull {
                        !it.paused && it.part.serverId !in signedOut &&
                            (it.volume !in missing || directory(it.volume) != null)
                    }
                } ?: return blocked
            when (val state = transfer(next.id, source)) {
                DownloadState.Failed(DownloadFailure.Network) -> {
                    return state
                }

                DownloadState.Failed(DownloadFailure.SignInRequired) -> {
                    signedOut += next.part.serverId
                    blocked = state
                }

                DownloadState.Unavailable -> {
                    missing += next.volume
                    blocked = state
                }

                // Stopped between the queue being read and this one's turn.
                is DownloadState.Paused -> {}

                else -> {
                    store.batch(next.id, false)
                }
            }
        }
    }

    /** Removes only app-owned files. If the card is out, leave the record so deletion can be retried. */
    suspend fun delete(id: Int): Boolean = deleteIf(id) { true }

    /** Count confirmed copies we couldn't remove. Never widen the set as new episodes finish. */
    internal suspend fun deleteReadyEpisodes(
        storageId: String,
        showId: String,
        season: Int?,
        ids: Set<Int>,
    ): Int {
        var failures = 0
        for (id in ids) {
            val deleted =
                deleteIf(id) { row ->
                    if (row.part.serverId != storageId) return@deleteIf false
                    val copy = snapshot(row)
                    val episode = copy.offlineTitle().episode ?: return@deleteIf false
                    copy.state is DownloadState.Ready && episode.groupId == showId &&
                        (season == null || episode.season == season)
                }
            if (!deleted) failures++
        }
        return failures
    }

    private suspend fun deleteIf(
        id: Int,
        matches: (StoredDownload) -> Boolean,
    ): Boolean =
        fileGate.withLock {
            writer?.takeIf { it.first == id }?.second?.await()
            withContext(Dispatchers.IO) {
                val row = store.get(id) ?: return@withContext true
                if (!matches(row)) return@withContext false
                val root = directory(row.volume) ?: return@withContext false
                try {
                    remove(row, root)
                    true
                } catch (_: IOException) {
                    false
                }
            }
        }

    private suspend fun remove(
        row: StoredDownload,
        root: Path,
    ) {
        val final = root.resolve("${row.id}.original")
        Files.deleteIfExists(root.resolve("${row.id}.part"))
        Files.deleteIfExists(final)
        if (!final.deleteChapters() || !final.deleteSubtitles() ||
            directory(row.volume) != root
        ) {
            fail(DownloadFailure.Storage)
        }
        store.delete(row.id)
    }

    /** Runs or resumes one transfer. The on-disk partial length is the resume offset. */
    suspend fun transfer(id: Int): DownloadState? = transfer(id, null)

    internal suspend fun transfer(
        id: Int,
        source: OriginalSource?,
    ): DownloadState? =
        transferLock.withLock {
            withContext(Dispatchers.IO) {
                val finished = CompletableDeferred<Unit>()
                val (row, root) =
                    fileGate.withLock {
                        val row = store.get(id) ?: return@withContext null
                        val root = directory(row.volume) ?: return@withContext DownloadState.Unavailable
                        if (row.paused) return@withContext snapshot(row).state
                        writer = id to finished
                        row to root
                    }
                try {
                    val final = root.resolve("$id.original")
                    if (!row.complete(final)) {
                        // A temporarily inaccessible completed download isn't a disposable partial.
                        if (Files.exists(final) && !Files.isReadable(final)) fail(DownloadFailure.Storage)
                        active = id to DownloadState.Downloading(0)
                        if (row.failure != null) recordFailure(id, null)
                        Files.createDirectories(root)
                        return@withContext transfer(row, root, final, source ?: this@DownloadEngine.source)
                    }
                    ready(row, root, final)
                } catch (error: IOException) {
                    ensureActive()
                    if (directory(row.volume) != root) {
                        DownloadState.Unavailable
                    } else {
                        val reason = (error as? DownloadSourceFailure)?.reason ?: DownloadFailure.Storage
                        recordFailure(id, reason)
                        Diagnostics.record(Area.Downloads, "failed") { name(Field.Reason, reason) }
                        DownloadState.Failed(reason)
                    }
                } finally {
                    active = null
                    finished.complete(Unit)
                }
            }
        }

    private suspend fun transfer(
        row: StoredDownload,
        root: Path,
        final: Path,
        source: OriginalSource,
    ): DownloadState? {
        val partial = root.resolve("${row.id}.part")
        val converting = row.part.quality != DownloadQuality.Original
        var size = row.part.size
        var offset = partial.sizeIfPresent() ?: 0
        // A fresh encode may differ byte for byte. Never splice it onto an older one.
        if (offset > size || (converting && offset > 0)) {
            Files.delete(partial)
            offset = 0
        } else if (offset == size && offset > 0) {
            // It stopped while saving chapters or subtitles. Asking for the last byte checks the source hasn't changed.
            offset--
            FileOutputStream(partial.toFile(), true).use { it.channel.truncate(offset) }
        }
        active = row.id to DownloadState.Downloading(offset)
        val response = network { source.open(row.part, offset, row.snapshot) }
        try {
            response.replacement?.let {
                if (it.part.serverId != row.part.serverId ||
                    it.part.quality != row.part.quality
                ) {
                    fail(DownloadFailure.InvalidResponse)
                }
                offset = 0
                size = it.part.size
            }
            // A copy made as it downloads has no length until it ends. Until then, go by the estimate.
            val open = converting && response.contentLength == null
            if (converting && !open) {
                size = response.contentLength?.takeIf { it > 0 } ?: fail(DownloadFailure.InvalidResponse)
            }
            if (response.status != 200 && response.status != 206) {
                val later = response.status == 429 || response.status in 500..599
                fail(if (later) DownloadFailure.Network else DownloadFailure.ServerRejected)
            }
            if (response.contentEncoding?.equals("identity", ignoreCase = true) ==
                false
            ) {
                fail(DownloadFailure.InvalidResponse)
            }
            if (response.status == 200) {
                // A server that ignores Range sent a fresh original, so replace the partial.
                if (response.contentRange != null) fail(DownloadFailure.InvalidResponse)
                offset = 0
            } else {
                validateRange(response.contentRange, offset, size)
            }
            if (response.contentLength != null &&
                response.contentLength != size - offset
            ) {
                fail(DownloadFailure.InvalidResponse)
            }
            if (directory(row.volume) != root) fail(DownloadFailure.Storage)
            // Either job may finish first when a replacement and its target are both queued.
            val target = response.replacement?.part ?: row.part
            val metadata = response.replacement?.snapshot ?: row.snapshot
            for (copy in store.otherCopies(row.id, target)) {
                if (!copy.snapshot.sameVersion(metadata, target.titleAndPart.first)) continue
                val saved = snapshot(copy).state as? DownloadState.Ready ?: continue
                remove(row, root)
                return saved
            }
            response.replacement?.let {
                // Never persist a new identity while old bytes could still be resumed after a crash.
                Files.deleteIfExists(partial)
                Files.deleteIfExists(final)
                store.replace(row.id, it)
                active = row.id to DownloadState.Downloading(0)
            }
            val buffer = ByteArray(128 * 1024)
            try {
                FileOutputStream(partial.toFile(), offset != 0L).use { out ->
                    checkSpace(root, size - offset)
                    val room = offset + (allowance() ?: Long.MAX_VALUE - offset)
                    if (room < size) fail(DownloadFailure.OverLimit)
                    while (open || offset < size) {
                        coroutineContext.ensureActive()
                        val count =
                            network {
                                val most = if (open) buffer.size else minOf(buffer.size.toLong(), size - offset).toInt()
                                response.body.read(buffer, 0, most)
                            }
                        if (count < 0 && open) break
                        if (count < 0) fail(DownloadFailure.Network)
                        if (offset + count > room) fail(DownloadFailure.OverLimit)
                        coroutineContext.ensureActive()
                        out.write(buffer, 0, count)
                        offset += count
                        active = row.id to DownloadState.Downloading(offset)
                    }
                    active = row.id to DownloadState.Verifying
                    if (open) size = offset
                    if (network { response.body.read() } != -1) fail(DownloadFailure.InvalidResponse)
                    out.fd.sync()
                }
            } catch (error: IOException) {
                if (error !is DownloadSourceFailure &&
                    root.usableBytes() < maxOf(size - offset, buffer.size.toLong())
                ) {
                    fail(DownloadFailure.NotEnoughSpace)
                }
                throw error
            }
        } finally {
            // The HTTP body has no remaining work after EOF; a close error must not mask the outcome.
            try {
                response.close()
            } catch (_: IOException) {
            }
        }
        coroutineContext.ensureActive()
        if (directory(row.volume) != root || !partial.matchesSize(size)) fail(DownloadFailure.Storage)
        if (converting) {
            if (response.verifyConversion?.invoke(partial) != true) fail(DownloadFailure.InvalidResponse)
            store.converted(row.id, size)
        }
        val context = coroutineContext
        final.saveChapters(response.chapters.onEach { context.ensureActive() })
        final.saveSubtitles(response.subtitles)
        context.ensureActive()
        if (directory(row.volume) != root) fail(DownloadFailure.Storage)
        Files.move(partial, final, ATOMIC_MOVE)
        return ready(store.get(row.id) ?: return null, root, final)
    }

    private fun snapshot(row: StoredDownload): Download {
        val root = directory(row.volume)
        val state =
            if (root == null) {
                DownloadState.Unavailable
            } else {
                active?.takeIf { it.first == row.id && !row.paused }?.second
                    ?: ready(row, root, root.resolve("${row.id}.original"))
            }
        return Download(
            row.id,
            row.part,
            row.volume,
            row.snapshot,
            state,
            row.batch,
            row.convertedBytes ?: row.part.size,
            root?.resolve("${row.id}.part"),
        )
    }

    private fun StoredDownload.complete(file: Path): Boolean =
        if (part.quality ==
            DownloadQuality.Original
        ) {
            file.matchesSize(part.size)
        } else {
            convertedBytes?.let { file.matchesSize(it) } ==
                true
        }

    private fun ready(
        row: StoredDownload,
        root: Path,
        final: Path,
    ): DownloadState {
        val complete = row.complete(final)
        return when {
            directory(row.volume) != root -> DownloadState.Unavailable
            complete -> DownloadState.Ready(final)
            row.paused -> DownloadState.Paused(root.resolve("${row.id}.part").sizeIfPresent() ?: 0)
            row.failure != null -> DownloadState.Failed(row.failure)
            else -> DownloadState.Queued
        }
    }
}

private fun Path.sizeIfPresent(): Long? =
    try {
        Files.size(this)
    } catch (_: NoSuchFileException) {
        null
    }

private fun Path.matchesSize(size: Long): Boolean =
    size > 0 && Files.isRegularFile(this) && Files.isReadable(this) && toFile().length() == size

private fun checkSpace(
    root: Path,
    remaining: Long,
) {
    if (root.usableBytes() < remaining) fail(DownloadFailure.NotEnoughSpace)
}

// Use actual free space without asking Android to evict other caches. Android blocks getFileStore.
@Suppress("UsableSpace")
private fun Path.usableBytes(): Long = toFile().usableSpace

private val byteRange = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

private fun validateRange(
    header: String?,
    offset: Long,
    size: Long,
) {
    val match = header?.let(byteRange::matchEntire) ?: fail(DownloadFailure.InvalidResponse)
    val (start, end, total) = match.destructured
    if (start.toLongOrNull() != offset || end.toLongOrNull() != size - 1 || total.toLongOrNull() != size) {
        fail(DownloadFailure.InvalidResponse)
    }
}

private fun fail(reason: DownloadFailure): Nothing = throw DownloadSourceFailure(reason)

private inline fun <T> network(block: () -> T): T =
    try {
        block()
    } catch (error: DownloadSourceFailure) {
        throw error
    } catch (_: IOException) {
        fail(DownloadFailure.Network)
    }
