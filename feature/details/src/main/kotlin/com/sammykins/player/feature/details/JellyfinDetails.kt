package com.sammykins.player.feature.details

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.HeroArtwork
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.rememberPosterImage
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.OfflineSnapshot
import com.sammykins.player.core.downloads.offlineMetadata
import com.sammykins.player.core.downloads.originalPart
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.skipMarkers
import com.sammykins.player.jellyfin.withoutCoveredEpisodes
import com.sammykins.player.model.Destination
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.model.mergedTitle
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
    var originals by mutableStateOf(emptyList<MediaPart>())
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
        val details = (state as DetailsState.Ready).details
        val chapters = details.versions.first { part in it.parts }.chapters
        // Resume follows the latest viewing of this cut. The rest belongs to the chosen file.
        val owner =
            details.owner(part).let {
                it.copy(offsetMs = title.offsetMs.coerceAtMost(it.durationMs), watched = title.watched)
            }
        starting = true
        downloadError = false
        viewModelScope.launch {
            try {
                val snapshot =
                    withContext(Dispatchers.IO) {
                        val markers = server.skipMarkers(part, chapters, owner.durationMs)
                        val next = optional { server.nextEpisode(owner) }
                        val metadata = offlineMetadata(owner, owner.id, markers, next, part)
                        OfflineSnapshot(owner.name, metadata, optional { server.poster(owner) })
                    }
                downloads.start(request(part), snapshot)
                if (title.kind is TitleKind.Episode) {
                    downloads.refreshSeries(server.storageId, server::seriesLinks)
                }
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
                    val (details, sources) = server.detailsWithDownloads(id)
                    val episodes =
                        if (details.title.kind is TitleKind.Show) {
                            server
                                .episodes(
                                    id,
                                ).map(::withProgress)
                        } else {
                            emptyList()
                        }
                    val copies = details.copies.map(::withProgress)
                    val title = if (details.cuts.size > 1) copies.mergedTitle { it } else withProgress(details.title)
                    Triple(details.copy(title = title, copies = copies), episodes, sources)
                }.getOrNull()
            }
        if (result == null) {
            state = DetailsState.Failed
            return
        }
        val (details, episodes, sources) = result
        originals = if (Build.VERSION.SDK_INT >= 34) sources else emptyList()
        val grouped = episodes.groupBy { (it.kind as TitleKind.Episode).season ?: 0 }
        groups = grouped.values.toList()
        val seasons =
            grouped.map { (number, members) ->
                Title(
                    "$id:$number",
                    if (number == 0) "Specials" else "Season $number",
                    0,
                    0,
                    TitleKind.Season(details.title.name, number, id),
                    watched = members.all { it.watched },
                )
            }
        val regular = episodes.filter { (it.kind as TitleKind.Episode).season != 0 }.ifEmpty { episodes }
        val next =
            episodes.filter { it.offsetMs in 1 until it.durationMs }.maxByOrNull { it.lastViewedAtMs ?: 0L }
                ?: regular.withoutCoveredEpisodes().firstOrNull { !it.watched } ?: regular.firstOrNull()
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
    open: (Title) -> Unit,
    play: (String, String?, Long) -> Unit,
    downloads: Downloads,
    openDownloads: () -> Unit,
    playbackRevision: Int,
    season: Int?,
    onOpenShow: (Destination.Details) -> Unit,
    onWatchChange: suspend (Title, Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The card that opened this page. Its backdrop downloads while the details load. */
    preview: Title? = null,
) {
    val context = LocalContext.current
    val model =
        viewModel(key = server.storageId) {
            JellyfinDetailsModel(
                server,
                downloads,
                PlaybackProgress(context.applicationContext, server.storageId),
            )
        }
    val rows by downloads.all.collectAsStateWithLifecycle(emptyList())

    fun status(part: MediaPart): DownloadState? {
        if (part !in model.originals) return null
        val request = model.request(part)
        return rows.lastOrNull { it.part == request }?.state
    }
    var retry by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val reload = { retry = !retry }
    LaunchedEffect(retry, playbackRevision) { model.load(id, season) }
    // Same colours as the Plex page: from the card's poster while the details load.
    val loaded = (model.state as? DetailsState.Ready)?.details?.title
    val poster = (preview?.poster ?: loaded?.poster)?.let { server.artworkUrl(it, 288, 432).toString() }
    val posterImage = rememberPosterImage(poster)
    CatalogTheme(posterImage) {
        Box(modifier) {
            var marking by remember(model, id) { mutableStateOf<Title?>(null) }
            marking?.let { target -> MarkTitle(target, onWatchChange) { marking = null } }
            DetailsScreen(
                model.state,
                reload,
                quality,
                DownloadQuality.Original,
                { part, _ -> status(part) },
                { title, part, _ ->
                    val status = status(part)
                    if (status == null || status is DownloadState.Failed) {
                        model.download(title, part)
                    } else {
                        openDownloads()
                    }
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
                        open(it)
                    },
                    play = {
                        model.returnTo = it.id
                        play(it.id, null, it.offsetMs)
                    },
                    still = { title -> title.still?.let { server.artworkUrl(it, 480, 270).toString() } },
                    returnTo = model.returnTo,
                    mark = { marking = it },
                    save = null,
                    // A Jellyfin episode's backdrop is its own, so the show's page waits for the real one.
                    openShow = { onOpenShow(it.copy(preview = it.preview?.copy(backdrop = null))) },
                ),
                onBack = onBack,
                refresh = ButtonAction("Refresh title", reload, PlayerIcons.Refresh, iconOnly = true),
                onMark = { marking = it },
                preview = preview,
                allowDownload = model.originals.isNotEmpty(),
                originals = model.originals,
            ) { title ->
                HeroArtwork(title.heroArt?.let { server.artworkUrl(it, 1920, 1080).toString() }, posterImage)
            }
            if (model.downloadError) PlayerText("Couldn’t start the download")
        }
    }
}
