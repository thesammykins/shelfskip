package com.sammykins.player.core.downloads

import android.app.job.JobScheduler
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import com.sammykins.player.model.SavedFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * One member's view of the process-wide engine. Keep row IDs global for files and Android jobs.
 * Every download goes to internal storage until a volume can be picked.
 */
class Downloads(
    context: Context,
    private val engine: DownloadEngine,
    private val storageId: String,
    private val unmeteredOnly: suspend () -> Boolean = { false },
) {
    private val context = context.applicationContext
    private val scheduler = this.context.getSystemService(JobScheduler::class.java)
    private val connectivity = this.context.getSystemService(ConnectivityManager::class.java)
    private val queueLock = Mutex()
    private val seriesLock = Mutex()

    /** Every download with its current state, oldest first, refreshed about once a second while collected. */
    val all: Flow<List<Download>> =
        engine
            .updates(storageId)
            .map { rows ->
                val scheduled by lazy { scheduler.allPendingJobs.associateBy { it.id } }
                val metered by lazy { connectivity.isActiveNetworkMetered }
                rows.map row@{ row ->
                    if (row.state != DownloadState.Queued &&
                        row.state != DownloadState.Failed(DownloadFailure.Network)
                    ) {
                        return@row row
                    }
                    val job = scheduled[row.id] ?: if (row.batch) scheduled[BATCH_JOB] else null
                    when {
                        job == null && row.state == DownloadState.Queued -> {
                            row.copy(state = DownloadState.Failed(DownloadFailure.Interrupted))
                        }

                        job?.extras?.getBoolean(UNMETERED) == true && metered -> {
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
    suspend fun refreshSeries(
        viewer: String,
        lookup: (Set<String>) -> Map<String, List<String>>,
    ) = withContext(Dispatchers.IO) {
        require(viewer == storageId)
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
    suspend fun refreshFiles(
        viewer: String,
        lookup: (titleId: String, partId: String) -> SavedFile?,
    ) = withContext(Dispatchers.IO) {
        require(viewer == storageId)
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
     * Queues [part] and starts its transfer job. A part already downloaded or queued is not added
     * again; a failed one is retried. Call it while the app is visible, as Android requires for a
     * user-initiated job. Returns the download's ID.
     */
    suspend fun start(
        part: OriginalPart,
        snapshot: OfflineSnapshot,
    ): Int =
        queueLock.withLock {
            require(part.serverId == storageId)
            val existing = engine.list().lastOrNull { it.part == part }
            val id = existing?.id ?: engine.enqueue(part, DownloadVolume.Internal, snapshot)
            if (existing?.batch == true) {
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
    suspend fun startAll(items: List<Pair<OriginalPart, OfflineSnapshot>>) {
        queueLock.withLock {
            require(items.all { it.first.serverId == storageId })
            val rows = engine.list()
            val scheduled = scheduler.allPendingJobs.mapTo(mutableSetOf()) { it.id }
            for ((part, snapshot) in items.distinctBy { it.first }) {
                val existing = rows.lastOrNull { it.part == part }
                when {
                    existing == null -> {
                        engine.enqueue(part, DownloadVolume.Internal, snapshot, batch = true)
                    }

                    existing.batch || existing.id in scheduled -> {}

                    existing.state == DownloadState.Queued || existing.state is DownloadState.Failed -> {
                        engine.batch(existing.id, true)
                    }

                    else -> {}
                }
            }
            scheduleBatch()
        }
    }

    /** Starts a failed download's job again; the transfer resumes from what is on disk. */
    suspend fun retry(id: Int) {
        queueLock.withLock {
            val download = get(id) ?: return
            if (download.batch) scheduleBatch() else schedule(id, download.part.size, download.state)
        }
    }

    /** Allow metered data for just this download, leaving the rest of its batch under the original policy. */
    suspend fun allowMetered(id: Int) {
        queueLock.withLock {
            val row = get(id) ?: return
            if (row.state != DownloadState.Queued && row.state != DownloadState.Failed(DownloadFailure.Network)) return
            val jobId = if (row.batch) BATCH_JOB else id
            if (scheduler.getPendingJob(jobId)?.extras?.getBoolean(UNMETERED) != true) return
            if (row.batch) engine.batch(id, false)
            if (!accepts(id, row.part.size, unmetered = false, overrideMetered = true) &&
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
            for ((jobId, members) in rows.groupBy { if (it.batch) BATCH_JOB else it.id }) {
                val job = scheduler.getPendingJob(jobId) ?: continue
                if (job.extras.getBoolean(METERED_OVERRIDE) || job.extras.getBoolean(UNMETERED) == unmetered) continue
                if (!accepts(jobId, members.sumOf { it.part.size }, unmetered)) {
                    // Never leave a metered-capable job running after the user enables the restriction.
                    if (unmetered) {
                        scheduler.cancel(jobId)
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
            scheduler.cancel(id)
            // The batch job may be writing this part. Stop it, then start it again for the rest.
            val batch = download.batch && scheduler.getPendingJob(BATCH_JOB) != null
            if (batch) scheduler.cancel(BATCH_JOB)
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

    /** The space on [volume], or null when it is not mounted. */
    suspend fun space(volume: DownloadVolume): VolumeSpace? =
        withContext(Dispatchers.IO) { downloadSpace(context, volume) }

    // Android 14 added the user-initiated job; older Google TVs get a WorkManager host when one turns up.
    private suspend fun schedule(
        id: Int,
        size: Long,
        state: DownloadState,
    ) {
        if (state != DownloadState.Queued && state !is DownloadState.Failed) return
        if (scheduler.getPendingJob(id) != null) return
        if (state is DownloadState.Failed) engine.recordFailure(id, null)
        if (!accepts(id, size, unmeteredOnly())) engine.recordFailure(id, DownloadFailure.Interrupted)
    }

    // Starts the batch's job unless it is live. Its members' old failures clear, as a retry's would.
    private suspend fun scheduleBatch() {
        if (scheduler.getPendingJob(BATCH_JOB) != null) return
        val members = engine.list(batchOnly = true).filter { it.state !is DownloadState.Ready }
        if (members.isEmpty()) return
        members.forEach { engine.recordFailure(it.id, null) }
        if (!accepts(BATCH_JOB, members.sumOf { it.part.size }, unmeteredOnly())) {
            members.forEach { engine.recordFailure(it.id, DownloadFailure.Interrupted) }
        }
    }

    private fun accepts(
        id: Int,
        size: Long,
        unmetered: Boolean,
        overrideMetered: Boolean = false,
    ): Boolean =
        try {
            Build.VERSION.SDK_INT >= 34 &&
                scheduleDownload(context, id, size, unmetered, overrideMetered) == JobScheduler.RESULT_SUCCESS
        } catch (_: IllegalStateException) {
            false // JobScheduler can reject a caller that exceeds its job limit.
        } catch (_: SecurityException) {
            false // The caller is no longer allowed to schedule a user-initiated job.
        }
}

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
