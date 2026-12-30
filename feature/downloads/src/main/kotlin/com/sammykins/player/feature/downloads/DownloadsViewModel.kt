package com.sammykins.player.feature.downloads

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.downloads.Download
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.DownloadVolume
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.OfflineTitle
import com.sammykins.player.core.downloads.offlineTitle
import com.sammykins.player.playback.PlaybackProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

class DownloadsViewModel(
    private val downloads: Downloads,
    context: Context,
    onConnect: suspend () -> Unit = {},
    /** Downloads from servers this viewer turned off. Only finished ones show. */
    off: List<Downloads> = emptyList(),
    checkServer: () -> Unit,
) : ViewModel() {
    private val shelves = listOf(downloads) + off

    // Row IDs are unique across servers. A show ID isn't.
    @Volatile
    private var owners = emptyMap<Int, Downloads>()

    private fun owner(id: Int) = owners[id] ?: downloads

    internal fun storageOf(id: Int): String = owner(id).storageId

    private val armed = MutableStateFlow<Removal?>(null)
    private val failures = MutableStateFlow(0)

    // A batch of episodes can share one poster. Room keeps the bytes fixed for the life of a row.
    private val posterKeys = mutableMapOf<Int, String>()
    private val posters = mutableMapOf<String, ImageBitmap?>()
    private val progress = mutableMapOf<String, PlaybackProgress>()
    private val openProgress =
        context.applicationContext.let { app ->
            { server: String -> PlaybackProgress(app, server) }
        }
    private val refresh = MutableStateFlow(0)

    val state: StateFlow<DownloadsState> =
        combine(
            combine(shelves.map { it.all }) { it.toList() },
            online(context.applicationContext, checkServer, onConnect),
            refresh,
        ) { lists, online, _ ->
            val list = lists.flatten()
            owners = shelves.zip(lists).flatMap { (shelf, rows) -> rows.map { it.id to shelf } }.toMap()
            if (posterKeys.keys.retainAll(list.mapTo(mutableSetOf()) { it.id })) {
                posters.keys.retainAll(posterKeys.values.toSet())
            }
            DownloadsState.Ready(
                rows =
                    lists.flatMapIndexed { index, rows ->
                        rows
                            .filter { (index == 0 && online) || it.state is DownloadState.Ready }
                            .map { it.toRow() }
                            .grouped()
                    },
                storage = storage(list),
                offline = !online,
            )
        }.flowOn(Dispatchers.IO) // Progress is read from disk the first time.
            .combine(armed) { ready, request ->
                val visible =
                    when (request) {
                        is Removal.Single -> ready.rows.any { it.id == request.id }
                        is Removal.Group -> ready.rows.any { it.id in request.ids && it.status == RowStatus.Ready }
                        null -> false
                    }
                ready.copy(armed = request.takeIf { visible })
            }.combine(failures) { ready, count -> ready.copy(removalFailures = count) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsState.Loading)

    /** Reads viewing progress again, such as on returning from the player. */
    fun refresh() {
        refresh.value++
    }

    /** Two taps on the trash icon before the next frame are both requests, never a confirmation. */
    fun onDeleteClick(
        request: Removal,
        confirming: Boolean,
    ) {
        if (!confirming) {
            failures.value = 0
            armed.value = request
        } else if (armed.compareAndSet(request, null)) {
            viewModelScope.launch {
                failures.value =
                    when (request) {
                        is Removal.Single -> {
                            if (owner(request.id).delete(request.id)) 0 else 1
                        }

                        is Removal.Group -> {
                            val owner = request.ids.firstOrNull()?.let(::owner) ?: downloads
                            val show = request.showId.removePrefix(owner.showPrefix)
                            owner.deleteReadyEpisodes(show, request.season, request.ids)
                        }
                    }
            }
        }
    }

    fun cancelDelete() {
        armed.value = null
    }

    fun retry(id: Int) {
        viewModelScope.launch { downloads.retry(id) }
    }

    fun pause(
        ids: Set<Int>,
        paused: Boolean,
    ) {
        viewModelScope.launch { if (paused) downloads.pause(ids) else downloads.resume(ids) }
    }

    fun allowMetered(id: Int) {
        viewModelScope.launch { downloads.allowMetered(id) }
    }

    private val Downloads.showPrefix get() = if (this === downloads) "" else "$storageId/"

    private suspend fun storage(list: List<Download>): List<Storage> =
        downloads.places().map { place ->
            val taken =
                list.filter { it.volume == place.volume }.sumOf {
                    when (val state = it.state) {
                        is DownloadState.Ready -> it.size
                        is DownloadState.Downloading -> state.bytes
                        is DownloadState.WaitingForUnmetered -> state.bytes
                        is DownloadState.Paused -> state.bytes
                        else -> 0
                    }
                }
            val used = place.totalBytes - place.freeBytes
            Storage(
                name = if (place.volume == DownloadVolume.Internal) "Internal storage" else place.name,
                downloadsBytes = taken.coerceAtMost(used),
                otherBytes = (used - taken).coerceAtLeast(0),
                freeBytes = place.freeBytes,
            )
        }

    private suspend fun Download.toRow(): DownloadRow {
        val poster =
            snapshot.poster?.let { bytes ->
                val key = posterKeys.getOrPut(id) { MessageDigest.getInstance("SHA-256").digest(bytes).toHexString() }
                if (key !in posters) {
                    posters[key] =
                        withContext(Dispatchers.Default) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        }
                }
                posters[key]
            }
        val saved = offlineTitle()
        val episode =
            saved.episode?.let {
                EpisodeOf(
                    owner(id).showPrefix + it.groupId,
                    it.show,
                    it.season,
                    it.episode,
                )
            }
        return DownloadRow(
            id,
            snapshot.title,
            size,
            state.toStatus(size),
            poster,
            part.quality,
            episode,
            viewing(saved),
        )
    }

    // This box's own progress wins, else Plex's from when it was saved. Read on each refresh, so a
    // title just played shows where it was left.
    private fun Download.viewing(saved: OfflineTitle): Viewing {
        val progress = progress.getOrPut(part.serverId) { openProgress(part.serverId) }
        val finished = progress.finished(saved.titleId, saved.guid, downloadedAtMs)
        val offset = progress.resumePosition(saved.titleId, saved.offsetMs, saved.guid, downloadedAtMs)
        val duration = saved.durationMs
        return when {
            finished ?: saved.watched -> {
                Viewing.Watched
            }

            duration > 0 && offset in 1 until duration -> {
                Viewing.InProgress(
                    offset.toFloat() / duration,
                    duration - offset,
                )
            }

            else -> {
                Viewing.Unwatched
            }
        }
    }
}

/**
 * Keeps films and shows in the order they were first downloaded, and puts each show's episodes
 * together by season and number. Specials come after the numbered seasons, and an episode saved
 * before numbers were kept comes after the numbered ones.
 */
internal fun List<DownloadRow>.grouped(): List<DownloadRow> {
    val first = mutableMapOf<String, Int>()
    forEachIndexed { index, row -> row.episode?.let { first.putIfAbsent(it.showId, index) } }
    return withIndex()
        .sortedWith(
            compareBy<IndexedValue<DownloadRow>> { (index, row) ->
                row.episode?.let { first.getValue(it.showId) }
                    ?: index
            }.thenBy { (_, row) -> row.episode?.season?.takeIf { it > 0 } ?: Int.MAX_VALUE }
                .thenBy { (_, row) -> row.episode?.season == null }
                .thenBy { (_, row) -> row.episode?.number ?: Int.MAX_VALUE }
                .thenBy { it.index },
        ).map { it.value }
}

private fun DownloadState.toStatus(size: Long): RowStatus =
    when (this) {
        DownloadState.Queued -> RowStatus.Queued
        is DownloadState.WaitingForUnmetered -> RowStatus.WaitingForUnmetered
        is DownloadState.Downloading -> RowStatus.Downloading((bytes.toFloat() / size).coerceIn(0f, 1f))
        DownloadState.Verifying -> RowStatus.Verifying
        is DownloadState.Paused -> RowStatus.Paused((bytes.toFloat() / size).coerceIn(0f, 1f))
        is DownloadState.Ready -> RowStatus.Ready
        DownloadState.Unavailable -> RowStatus.CardRemoved
        is DownloadState.Failed -> RowStatus.Failed(reason)
    }

/** A LAN may reach the server without internet, and a working internet connection may not reach home. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private fun online(
    context: Context,
    checkServer: () -> Unit,
    onConnect: suspend () -> Unit,
): Flow<Boolean> =
    callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    trySend(network)
                }

                override fun onLost(network: Network) {
                    trySend(manager.activeNetwork)
                }
            }
        manager.registerDefaultNetworkCallback(callback)
        trySend(manager.activeNetwork)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged().transformLatest { network ->
        emit(false)
        if (network != null) {
            var connected = false
            while (true) {
                val reachable = runCatching { checkServer() }.isSuccess
                emit(reachable)
                if (reachable && !connected) onConnect()
                connected = reachable
                delay(15_000)
            }
        }
    }

/** The Downloads screen with its view model. [onPlay] opens a ready download from the server that saved it. */
@Composable
fun DownloadsRoute(
    downloads: Downloads,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    checkServer: () -> Unit,
    onConnect: suspend () -> Unit = {},
    off: List<Downloads> = emptyList(),
    onPlay: (storageId: String, id: Int) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val model = viewModel { DownloadsViewModel(downloads, context, onConnect, off, checkServer) }
    val state by model.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose { model.cancelDelete() }
    }
    DownloadsScreen(
        state = state,
        destinations = destinations,
        selected = selected,
        onSelect = onSelect,
        onRowClick = { row ->
            model.cancelDelete()
            when (row.status) {
                RowStatus.Ready -> onPlay(model.storageOf(row.id), row.id)
                is RowStatus.Failed -> model.retry(row.id)
                is RowStatus.Paused -> model.pause(setOf(row.id), false)
                else -> if (row.status.canPause) model.pause(setOf(row.id), true)
            }
        },
        onDeleteClick = model::onDeleteClick,
        onCancelDelete = model::cancelDelete,
        onUseMeteredData = model::allowMetered,
        onPause = model::pause,
    )
}
