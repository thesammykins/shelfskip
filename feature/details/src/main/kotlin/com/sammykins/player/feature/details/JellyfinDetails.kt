package com.sammykins.player.feature.details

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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.HeroArtwork
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.SaveDialog
import com.sammykins.player.core.designsystem.rememberPosterImage
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.SaveSource
import com.sammykins.player.core.downloads.TitleSaver
import com.sammykins.player.core.downloads.saved
import com.sammykins.player.jellyfin.Jellyfin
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
import com.sammykins.player.playback.ThemeMusic
import com.sammykins.player.playback.screenOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class JellyfinDetailsModel(
    private val server: Jellyfin,
    downloads: Downloads,
    private val saves: SaveSource,
    private val progress: PlaybackProgress,
) : ViewModel() {
    var state by mutableStateOf<DetailsState>(DetailsState.Loading)
    var originals by mutableStateOf(emptyList<MediaPart>())
    val saver = TitleSaver(viewModelScope, downloads, saves)

    /** What this viewer may save. */
    var qualities by mutableStateOf(emptyList<DownloadQuality>())
    private var groups = emptyList<List<Title>>()
    var returnTo: String? = null

    fun select(index: Int) {
        returnTo = null
        state = (state as DetailsState.Ready).copy(season = index, episodes = groups[index])
    }

    fun download(
        title: Title,
        part: MediaPart,
        quality: DownloadQuality,
    ) = saver.save(title, part, quality, (state as DetailsState.Ready).details)

    fun checkSeason(
        quality: PlaybackQuality,
        downloadQuality: DownloadQuality,
    ) {
        val ready = state as? DetailsState.Ready ?: return
        // The page has every episode already, in the seasons' order.
        val episodes =
            ready.seasons
                .map(Title::id)
                .zip(groups)
                .toMap()
        ready.toSave(quality) { episodes.getValue(it.id) }?.let { saver.check(it, downloadQuality) }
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
        qualities = withContext(Dispatchers.IO) { runCatching(saves::qualities).getOrDefault(emptyList()) }
        originals = sources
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
    saves: SaveSource,
    downloadQuality: DownloadQuality,
    openDownloads: () -> Unit,
    playbackRevision: Int,
    season: Int?,
    onOpenShow: (Destination.Details) -> Unit,
    onShuffle: (Title) -> Unit,
    onWatchChange: suspend (Title, Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The card that opened this page. Its backdrop downloads while the details load. */
    preview: Title? = null,
    /** Shows the libraries, to leave this title for another one. */
    onLibraries: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val model =
        viewModel(key = server.storageId) {
            JellyfinDetailsModel(
                server,
                downloads,
                saves,
                PlaybackProgress(context.applicationContext, server.storageId),
            )
        }
    val rows by downloads.all.collectAsStateWithLifecycle(emptyList())
    val target by downloads.target.collectAsStateWithLifecycle()
    val save by model.saver.state.collectAsStateWithLifecycle()
    val notStarted by model.saver.failed.collectAsStateWithLifecycle()
    val output = downloadQuality.takeIf { it in model.qualities } ?: DownloadQuality.Original
    val look = remember(server.storageId) { DetailsLook(context.applicationContext, server.storageId) }

    fun status(
        part: MediaPart,
        quality: DownloadQuality,
    ): DownloadState? {
        if (part !in model.originals) return null
        val title = (model.state as? DetailsState.Ready)?.details?.cut(part.titleId)?.title ?: return null
        val request = title.saved(server.storageId, part, quality)
        return rows.lastOrNull { it.part == request }?.state
    }
    var retry by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val reload = { retry = !retry }
    LaunchedEffect(retry, playbackRevision) { model.load(id, season) }
    LifecycleResumeEffect(model) {
        val job = lifecycleScope.launch { downloads.refreshPlaces() }
        onPauseOrDispose { job.cancel() }
    }
    // Same colours as the Plex page: from the card's poster while the details load.
    val loaded = (model.state as? DetailsState.Ready)?.details?.title
    if (loaded?.kind is TitleKind.Show && DetailsOption.Theme in look.options) {
        ThemeMusic(loaded.id, server.calls) { server.themeMusic(loaded.id) }
    }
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
                output,
                ::status,
                { title, part, quality ->
                    val status = status(part, quality)
                    if (status == null || status is DownloadState.Failed) {
                        model.download(title, part, quality)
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
                    save = { model.checkSeason(quality, output) }.takeIf { model.qualities.isNotEmpty() },
                    // A Jellyfin episode's backdrop is its own, so the show's page waits for the real one.
                    openShow = { onOpenShow(it.copy(preview = it.preview?.copy(backdrop = null))) },
                    shuffle = onShuffle,
                ),
                onBack = onBack,
                refresh = ButtonAction("Refresh title", reload, PlayerIcons.Refresh, iconOnly = true),
                onMark = { marking = it },
                onLibraries = onLibraries,
                groups = server.groupEditor,
                preview = preview,
                allowDownload = model.originals.isNotEmpty(),
                originals = model.originals,
                converts = model.qualities.size > 1,
                storage = target.choice,
                onStorage = downloads::choosePlace,
                options = look.options,
                onOption = look::toggle,
            ) { title ->
                HeroArtwork(title.heroArt?.let { server.artworkUrl(it, 1920, 1080).toString() }, posterImage)
            }
            save?.let { SaveDialog(it, model.saver) }
            if (notStarted) PlayerText("Couldn’t start the download")
        }
    }
}
