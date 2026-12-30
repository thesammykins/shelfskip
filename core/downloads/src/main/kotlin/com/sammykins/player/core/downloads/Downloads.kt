package com.sammykins.player.core.downloads

import android.content.Context
import android.net.ConnectivityManager
import com.sammykins.player.model.SavedFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * One member's view of the process-wide engine. Keep row IDs global for files and Android jobs.
 */
class Downloads(
    context: Context,
    private val engine: DownloadEngine,
    val storageId: String,
    private val unmeteredOnly: suspend () -> Boolean = { false },
) {
    private val context = context.applicationContext
    private val jobs = downloadJobs(this.context)
    private val connectivity = this.context.getSystemService(ConnectivityManager::class.java)
    private val queueLock = Mutex()
    private val seriesLock = Mutex()
    private val choice by lazy { this.context.getSharedPreferences("downloads", Context.MODE_PRIVATE) }

    private val mutableTarget by lazy { MutableStateFlow(DownloadTarget(chosen = lastVolume)) }

    /** Where this viewer's next download goes. */
    val target: StateFlow<DownloadTarget> get() = mutableTarget

    /** Where the last download was sent, for every viewer on this device. */
    private val lastVolume: DownloadVolume
        get() = choice.getString("card", null)?.let(DownloadVolume::Card) ?: DownloadVolume.Internal

    /** A card can come or go while a page is open. */
    suspend fun refreshPlaces() {
        mutableTarget.value = DownloadTarget(places(), withContext(Dispatchers.IO) { lastVolume })
    }

    /** Sends downloads to the place at [index] of [DownloadTarget.places] from now on. */
    fun choosePlace(index: Int) {
        val volume = mutableTarget.value.places[index].volume
        mutableTarget.update { it.copy(chosen = volume) }
        choice.edit().putString("card", (volume as? DownloadVolume.Card)?.uuid).apply()
    }

    /** Every download with its current state, oldest first, refreshed about once a second while collected. */
    val all: Flow<List<Download>> =
        engine
            .updates(storageId)
            .map { rows ->
                val held = if (rows.any { it.state.waits }) jobs.pending() else emptyMap()
                val metered by lazy { connectivity.isActiveNetworkMetered }
                rows.map row@{ row ->
                    if (!row.state.waits) return@row row
                    val job = held[row.id] ?: if (row.batch) held[BATCH_JOB] else null
                    when {
                        job == null && row.state == DownloadState.Queued -> {
                            row.copy(state = DownloadState.Failed(DownloadFailure.Interrupted))
                        }

                        job?.unmetered == true && metered -> {
                            row.copy(state = DownloadState.WaitingForUnmetered(engine.partialBytes(row)))
                        }

                        job != null && row.state == DownloadState.Failed(DownloadFailure.Network) -> {
                            row.copy(state = DownloadState.Queued)
                        }

                        else -> {
                            row
                        }
                    }
                }
            }.distinctUntilChanged()
            .shareIn(
                CoroutineScope(Dispatchers.IO),
                SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
                replay = 1,
            )

    suspend fun get(id: Int): Download? = engine.get(id)?.takeIf { it.part.serverId == storageId }

    /** Also repairs older saves. Never hold the queue or file lock while asking the server. */
    suspend fun refreshSeries(lookup: (Set<String>) -> Map<String, List<String>>) =
        withContext(Dispatchers.IO) {
            seriesLock.withLock {
                val rows = engine.list().filter { it.part.serverId == storageId }
                val shows = rows.mapNotNull { row -> row.offlineTitle().episode?.let { row to it.showId } }
                val ids = shows.mapTo(mutableSetOf()) { it.second }
                // A failed lookup must neither break the download nor erase a previously verified link.
                val groups =
                    try {
                        if (ids.size < 2) emptyMap() else lookup(ids)
                    } catch (_: IOException) {
                        return@withLock
                    } catch (_: IllegalArgumentException) {
                        return@withLock
                    }
                val changes =
                    shows.mapNotNull { (row, show) ->
                        val metadata = row.snapshot.withSeries(groups[show]) ?: return@mapNotNull null
                        MetadataChange(row.id, row.snapshot.metadataJson, metadata)
                    }
                engine.updateMetadata(changes)
            }
        }

    /**
     * Fills in the file and next episode of episodes saved before both were kept, so autoplay doesn't repeat a
     * shared file. Asks only about those rows. Losing the server keeps what was learned; the rest wait.
     */
    suspend fun refreshFiles(lookup: (titleId: String, partId: String) -> SavedFile?) =
        withContext(Dispatchers.IO) {
            for (row in engine.list()) {
                if (row.part.serverId != storageId || !row.lacksFile) continue
                val (titleId, partId) = row.part.titleAndPart
                val current =
                    try {
                        lookup(titleId, partId)
                    } catch (_: IOException) {
                        return@withContext
                    } catch (_: IllegalArgumentException) {
                        null
                    } catch (_: NoSuchElementException) {
                        null
                    }
                val metadata = current?.let(row::withFile) ?: continue
                engine.updateMetadata(listOf(MetadataChange(row.id, row.snapshot.metadataJson, metadata)))
            }
        }

    /** The download of [part], or null when it has none. */
    fun of(part: OriginalPart): Flow<Download?> =
        all.map { list -> list.lastOrNull { it.part == part } }.distinctUntilChanged()

    /**
     * Queues [part] on [volume] and starts its transfer job. A part already downloaded or queued is not
     * added again. A paused one resumes. A failed one is retried, from the start if it was on another volume.
     * Call it while the app is visible, as Android requires for a user-initiated job. Returns the download's ID.
     */
    suspend fun start(
        part: OriginalPart,
        snapshot: OfflineSnapshot,
        volume: DownloadVolume = DownloadVolume.Internal,
    ): Int =
        queueLock.withLock {
            require(part.serverId == storageId)
            val existing = engine.list().lastOrNull { it.part == part }?.takeUnless { it.leavesFor(volume) }
            val id = existing?.id ?: engine.enqueue(part, volume, snapshot)
            if (existing?.state is DownloadState.Paused) {
                release(listOf(existing))
            } else if (existing?.batch == true) {
                scheduleBatch()
            } else {
                schedule(id, part.size, existing?.state ?: DownloadState.Queued)
            }
            id
        }

    /**
     * Queues [items] in order as one batch, which a single job transfers one at a time under one
     * notification. Parts already ready, under way or in the batch are left alone, and failed or
     * stranded ones join it, so repeating the call adds nothing twice. Call it while the app is visible.
     */
    suspend fun startAll(
        items: List<Pair<OriginalPart, OfflineSnapshot>>,
        volume: DownloadVolume = DownloadVolume.Internal,
    ) {
        queueLock.withLock {
            require(items.all { it.first.serverId == storageId })
            val rows = engine.list()
            val held = jobs.pending()
            for ((part, snapshot) in items.distinctBy { it.first }) {
                val existing = rows.lastOrNull { it.part == part }?.takeUnless { it.leavesFor(volume) }
                when {
                    existing == null -> {
                        engine.enqueue(part, volume, snapshot, batch = true)
                    }

                    existing.batch || existing.id in held -> {}

                    existing.state == DownloadState.Queued || existing.state is DownloadState.Failed -> {
                        engine.batch(existing.id, true)
                    }

                    else -> {}
                }
            }
            scheduleBatch()
        }
    }

    /** A failed download goes where the viewer sends it next, unless its job is about to try again. */
    private suspend fun Download.leavesFor(chosen: DownloadVolume): Boolean {
        if (volume == chosen || state !is DownloadState.Failed) return false
        return (if (batch) BATCH_JOB else id) !in jobs.pending() && engine.delete(id)
    }

    /** Starts a failed download's job again; the transfer resumes from what is on disk. */
    suspend fun retry(id: Int) {
        queueLock.withLock {
            val download = get(id) ?: return
            when {
                !download.batch -> schedule(id, download.part.size, download.state)
                BATCH_JOB in jobs.pending() -> engine.retryInBatch(download)
                else -> scheduleBatch()
            }
        }
    }

    /** Stops [ids] where they are until [resume], even after a restart. The rest of a batch carries on. */
    suspend fun pause(ids: Set<Int>) {
        queueLock.withLock {
            val rows = mine(ids).filter { it.state.waits || it.state is DownloadState.Downloading }
            rows.forEach { engine.pause(it.id, true) }
            rows.filterNot { it.batch }.forEach { jobs.cancel(it.id) }
            if (rows.any { it.batch } && BATCH_JOB in jobs.pending()) {
                jobs.cancel(BATCH_JOB)
                scheduleBatch()
            }
        }
    }

    suspend fun pauseAll() =
        pause(engine.list().filter { it.part.serverId == storageId }.mapTo(mutableSetOf()) { it.id })

    /** Carries on from what is on disk. Call it while the app is visible, as for [start]. */
    suspend fun resume(ids: Set<Int>) {
        queueLock.withLock { release(mine(ids).filter { it.state is DownloadState.Paused }) }
    }

    private suspend fun release(rows: List<Download>) {
        for (row in rows) {
            engine.pause(row.id, false)
            engine.recordFailure(row.id, null)
            if (!row.batch) schedule(row.id, row.part.size, DownloadState.Queued)
        }
        if (rows.any { it.batch }) scheduleBatch()
    }

    private suspend fun mine(ids: Set<Int>) = engine.list().filter { it.id in ids && it.part.serverId == storageId }

    /** What the storage limit leaves for new downloads, or null without one. */
    suspend fun allowance(): Long? = engine.allowance()

    /** Allow metered data for just this download, leaving the rest of its batch under the original policy. */
    suspend fun allowMetered(id: Int) {
        queueLock.withLock {
            val row = get(id) ?: return
            if (row.state != DownloadState.Queued && row.state != DownloadState.Failed(DownloadFailure.Network)) return
            val jobId = if (row.batch) BATCH_JOB else id
            if (jobs.pending()[jobId]?.unmetered != true) return
            if (row.batch) engine.batch(id, false)
            if (!jobs.schedule(id, row.part.size, JobPolicy(unmetered = false, override = true)) &&
                row.batch
            ) {
                engine.batch(id, true)
            }
        }
    }

    /** A setting change from the visible Settings screen also updates work already scheduled. */
    suspend fun updateNetworkPolicy() {
        queueLock.withLock {
            val unmetered = unmeteredOnly()
            val rows = engine.list()
            val held = jobs.pending()
            for ((jobId, members) in rows.groupBy { if (it.batch) BATCH_JOB else it.id }) {
                val job = held[jobId] ?: continue
                if (job.override || job.unmetered == unmetered) continue
                if (!jobs.schedule(jobId, members.sumOf { it.part.size }, JobPolicy(unmetered))) {
                    // Never leave a metered-capable job running after the user enables the restriction.
                    if (unmetered) {
                        jobs.cancel(jobId)
                        members.forEach { engine.recordFailure(it.id, DownloadFailure.Interrupted) }
                    }
                }
            }
        }
    }

    /** Stops its transfer and removes the app's copy. Never touches the Plex original. */
    suspend fun delete(id: Int): Boolean =
        queueLock.withLock {
            val download = get(id) ?: return false
            jobs.cancel(id)
            // The batch job may be writing this part. Stop it, then start it again for the rest.
            val batch = download.batch && BATCH_JOB in jobs.pending()
            if (batch) jobs.cancel(BATCH_JOB)
            engine.delete(id).also { if (batch) scheduleBatch() }
        }

    /** Returns the number of copies left behind. A null season includes Specials and unnumbered copies. */
    suspend fun deleteReadyEpisodes(
        showId: String,
        season: Int?,
        ids: Set<Int>,
    ): Int =
        queueLock.withLock {
            engine.deleteReadyEpisodes(storageId, showId, season, ids)
        }

    /** This device, then each card that is in. */
    suspend fun places(): List<DownloadPlace> = withContext(Dispatchers.IO) { context.downloadPlaces() }

    private suspend fun schedule(
        id: Int,
        size: Long,
        state: DownloadState,
    ) {
        if (state != DownloadState.Queued && state !is DownloadState.Failed) return
        if (id in jobs.pending()) return
        if (state is DownloadState.Failed) engine.recordFailure(id, null)
        if (!jobs.schedule(id, size, JobPolicy(unmeteredOnly()))) engine.recordFailure(id, DownloadFailure.Interrupted)
    }

    // Starts the batch's job unless it is live. Its members' old failures clear, as a retry's would.
    private suspend fun scheduleBatch() {
        if (BATCH_JOB in jobs.pending()) return
        val left = engine.list(batchOnly = true).filter { it.state !is DownloadState.Ready }
        val members = left.filter { it.state !is DownloadState.Paused }
        if (members.isEmpty()) return
        members.forEach { engine.recordFailure(it.id, null) }
        if (!jobs.schedule(BATCH_JOB, members.sumOf { it.part.size }, JobPolicy(unmeteredOnly()))) {
            members.forEach { engine.recordFailure(it.id, DownloadFailure.Interrupted) }
        }
    }
}

/** Queued, or stopped by the network until its job runs again. */
private val DownloadState.waits
    get() = this == DownloadState.Queued || this == DownloadState.Failed(DownloadFailure.Network)

/** One original part of a title. [partId] is Plex's part ID; the adapter reads both back to find the part. */
fun originalPart(
    serverId: String,
    titleId: String,
    partId: String,
    size: Long,
): OriginalPart = OriginalPart(serverId = serverId, partId = "$titleId:$partId", size = size)

/** The title ID and Plex part ID given to [originalPart]. */
val OriginalPart.titleAndPart: Pair<String, String>
    get() = partId.substringBefore(':') to partId.substringAfter(':')
