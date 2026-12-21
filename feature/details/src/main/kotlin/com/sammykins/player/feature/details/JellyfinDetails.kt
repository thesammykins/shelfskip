package com.sammykins.player.feature.details

import android.os.Build
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.OfflineSnapshot
import com.sammykins.player.core.downloads.offlineMetadata
import com.sammykins.player.core.downloads.originalPart
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.RemoteProgress
import com.sammykins.player.playback.screenOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

private class JellyfinDetailsModel(
    private val server: Jellyfin,
    private val downloads: Downloads,
    private val progress: PlaybackProgress,
) : ViewModel() {
    var state by mutableStateOf<DetailsState>(DetailsState.Loading)
    var original by mutableStateOf<MediaPart?>(null)
    var downloadError by mutableStateOf(false)
    private var starting = false
    private var groups = emptyList<List<Title>>()
    var returnTo: String? = null

    fun select(index: Int) {
        returnTo = null
        state = (state as DetailsState.Ready).copy(season = index, episodes = groups[index])
    }

    fun request(part: MediaPart) =
        originalPart(server.storageId, requireNotNull(part.titleId), part.id, requireNotNull(part.size))

    fun download(
        title: Title,
        part: MediaPart,
    ) {
        if (starting) return
        starting = true
        downloadError = false
        viewModelScope.launch {
            try {
                val (poster, next) =
                    withContext(Dispatchers.IO) {
                        optional { server.poster(title) } to optional { server.nextEpisode(title) }
                    }
                val metadata = offlineMetadata(title, title.id, emptyList(), next, part)
                downloads.start(request(part), OfflineSnapshot(title.name, metadata, poster))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                downloadError = true
            } finally {
                starting = false
            }
        }
    }

    private fun withProgress(title: Title): Title {
        val remote = RemoteProgress(title.offsetMs, title.lastViewedAtMs, title.guid)
        val position = progress.pendingPosition(title.id, remote) ?: return title
        return title.copy(offsetMs = position.takeIf { it in 1 until title.durationMs } ?: 0L)
    }

    suspend fun load(
        id: String,
        season: Int?,
    ) {
        val result =
            withContext(Dispatchers.IO) {
                runCatching {
                    val (details, source) = server.detailsWithDownload(id)
                    val episodes =
                        if (details.title.kind is TitleKind.Show) {
                            server
                                .episodes(
                                    id,
                                ).map(::withProgress)
                        } else {
                            emptyList()
                        }
                    Triple(details.copy(title = withProgress(details.title)), episodes, source)
                }.getOrNull()
            }
        if (result == null) {
            state = DetailsState.Failed
            return
        }
        val (details, episodes, source) = result
        original = source?.takeIf { Build.VERSION.SDK_INT >= 34 }
        val grouped = episodes.groupBy { (it.kind as TitleKind.Episode).season ?: 0 }
        groups = grouped.values.toList()
        val seasons =
            grouped.keys.map { number ->
                Title(
                    "$id:$number",
                    if (number == 0) "Specials" else "Season $number",
                    0,
                    0,
                    TitleKind.Season(details.title.name, number, id),
                )
            }
        val regular = episodes.filter { (it.kind as TitleKind.Episode).season != 0 }.ifEmpty { episodes }
        val next =
            episodes.filter { it.offsetMs > 0 && !it.watched }.maxByOrNull { it.lastViewedAtMs ?: 0L }
                ?: regular.firstOrNull { !it.watched } ?: regular.firstOrNull()
        val previous = (state as? DetailsState.Ready)?.let { it.seasons.getOrNull(it.season)?.id }
        val selected =
            seasons.selectedSeason(previous, season)
                ?: groups.indexOfFirst { next in it }.coerceAtLeast(0)
        state = DetailsState.Ready(details, seasons, selected, groups.getOrNull(selected).orEmpty(), next)
    }
}

@Composable
fun JellyfinDetails(
    server: Jellyfin,
    id: String,
    quality: PlaybackQuality,
    open: (String) -> Unit,
    play: (String, String?, Long) -> Unit,
    downloads: Downloads,
    openDownloads: () -> Unit,
    playbackRevision: Int,
    season: Int?,
    onOpenShow: (String, Int?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val model =
        viewModel {
            JellyfinDetailsModel(
                server,
                downloads,
                PlaybackProgress(context.applicationContext, server.storageId),
            )
        }
    val rows by downloads.all.collectAsStateWithLifecycle(emptyList())
    val request = model.original?.let(model::request)
    val status = rows.lastOrNull { it.part == request }?.state
    var retry by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val reload = { retry = !retry }
    LaunchedEffect(retry, playbackRevision) { model.load(id, season) }
    androidx.compose.foundation.layout.Box(modifier) {
        DetailsScreen(
            model.state,
            reload,
            quality,
            DownloadQuality.Original,
            { _, _ -> status },
            { title, part, _ ->
                if (status == null || status is DownloadState.Failed) model.download(title, part) else openDownloads()
            },
            { title, part, offset -> play(title.id, part.id, offset) },
            { part ->
                part.tracks
                    .filterIsInstance<Track.Video>()
                    .firstOrNull()
                    ?.let { context.screenOutput(it.format) }
                    .orEmpty()
            },
            info,
            { info = it },
            server.storageId,
            Episodes(
                select = model::select,
                open = {
                    model.returnTo = it.id
                    open(it.id)
                },
                play = {
                    model.returnTo = it.id
                    play(it.id, null, it.offsetMs)
                },
                still = { title -> title.still?.let { server.artworkUrl(it, 480, 270).toString() } },
                returnTo = model.returnTo,
                mark = null,
                save = null,
                openShow = onOpenShow,
            ),
            onBack = onBack,
            refresh = ButtonAction("Refresh title", reload, PlayerIcons.Refresh, iconOnly = true),
            onMark = null,
            allowDownload = model.original != null,
            originalOnly = model.original,
        ) { title ->
            (title.backdrop ?: title.still ?: title.poster)?.let {
                AsyncImage(
                    server.artworkUrl(it, 1920, 1080).toString(),
                    null,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        if (model.downloadError) PlayerText("Couldn’t start the download")
    }
}
