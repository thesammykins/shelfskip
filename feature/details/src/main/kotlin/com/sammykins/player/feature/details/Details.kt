package com.sammykins.player.feature.details

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.ButtonHeight
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DetailHero
import com.sammykins.player.core.designsystem.DetailShell
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.FormatBadge
import com.sammykins.player.core.designsystem.FormatLogo
import com.sammykins.player.core.designsystem.HeroArtwork
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.Popover
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.PrefetchShelves
import com.sammykins.player.core.designsystem.QualityChips
import com.sammykins.player.core.designsystem.ResumeLine
import com.sammykins.player.core.designsystem.SaveDialog
import com.sammykins.player.core.designsystem.StorageChips
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.WatchedDialog
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.fadeWhenReady
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.refreshAction
import com.sammykins.player.core.designsystem.rememberPosterImage
import com.sammykins.player.core.designsystem.requestAnnouncedFocus
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.SaveList
import com.sammykins.player.core.downloads.SaveSource
import com.sammykins.player.core.downloads.TitleSaver
import com.sammykins.player.core.downloads.saved
import com.sammykins.player.model.AudioFormat
import com.sammykins.player.model.Credit
import com.sammykins.player.model.Destination
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.MediaVersion
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.StorageChoice
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.TitleRating
import com.sammykins.player.model.Track
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.model.gigabytes
import com.sammykins.player.model.mergedTitle
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.SeriesAudio
import com.sammykins.player.playback.ShowTrackPreferences
import com.sammykins.player.playback.ThemeMusic
import com.sammykins.player.playback.screenOutput
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

internal sealed interface DetailsState {
    data object Loading : DetailsState

    data object Failed : DetailsState

    /**
     * For a show, [seasons] and the episodes of [season]; [episodes] is null while they load. [upNext] is the
     * episode the show offers to play, which may be in another season than the one shown.
     */
    data class Ready(
        val details: TitleDetails,
        val seasons: List<Title> = emptyList(),
        val season: Int = 0,
        val episodes: List<Title>? = null,
        val upNext: Title? = null,
    ) : DetailsState
}

/** The chosen season's episodes. A whole show leaves out Specials, which both servers file as season 0. */
internal fun DetailsState.Ready.toSave(
    quality: PlaybackQuality,
    episodes: (season: Title) -> List<Title>,
): SaveList? {
    fun list(
        name: String,
        seasons: List<Title>,
        wider: SaveList? = null,
    ) = SaveList(name, "episode", true, { seasons.flatMap(episodes) }, wider) { _, found ->
        quality.preferred(found.versions)
    }
    val chosen = seasons.getOrNull(season) ?: return null
    val numbered = seasons.filter { (it.kind as? TitleKind.Season)?.index != 0 }
    val show = if (numbered.size > 1) list(details.title.name, numbered) else null
    return list(chosen.name, listOf(chosen), show)
}

internal class DetailsModel(
    private val server: PlexServer,
    private val id: String,
    downloads: Downloads,
    saves: SaveSource,
    /** Season number requested by a season card or an episode's series link. */
    private val season: Int? = null,
) : ViewModel() {
    val saver = TitleSaver(viewModelScope, downloads, saves)

    fun download(
        title: Title,
        part: MediaPart,
        quality: DownloadQuality,
    ) {
        val details = (state as? DetailsState.Ready)?.details?.takeIf { it.cut(part.titleId).title == title }
        saver.save(title, part, quality, details)
    }

    fun checkSeason(
        quality: PlaybackQuality,
        downloadQuality: DownloadQuality,
    ) {
        val ready = state as? DetailsState.Ready ?: return
        ready.toSave(quality) { server.children(it.id) }?.let { saver.check(it, downloadQuality) }
    }

    var state by mutableStateOf<DetailsState>(DetailsState.Loading)
        private set

    /** The episode Details last opened or played, so focus returns to it. */
    var returnTo by mutableStateOf<String?>(null)
    var returnCredit: Credit? = null
    var returnExtra: String? = null
    var playError by mutableStateOf(false)
        private set
    private var seasonJob: Job? = null
    private var loading: Job? = null
    private var updated = System.nanoTime()
    private var revision = server.libraryRevision
    private var entered = false

    init {
        // The player sends its last bookmark as it closes, after this page has already reloaded.
        viewModelScope.launch { server.viewingProgressChanges.collect { refresh() } }
        // Overlap the first request with composition. A retained entry still reloads after playback.
        load()
    }

    fun enter() {
        if (entered && returnCredit == null && returnExtra == null) load()
        entered = true
        returnCredit = null
        returnExtra = null
    }

    /** Re-reads progress in place, so Resume and episode progress update without moving focus. */
    private suspend fun refresh() {
        val ready = state as? DetailsState.Ready ?: return
        val season = ready.seasons.getOrNull(ready.season)
        try {
            val details = withContext(Dispatchers.IO) { server.details(id) }
            val fresh = season?.let { withContext(Dispatchers.IO) { server.children(id).associateBy(Title::id) } }
            val seasons = ready.seasons.map { fresh?.get(it.id) ?: it }
            val next = if (season == null) null else upNext(details.title, seasons)
            val episodes =
                next?.episodes?.takeIf { next.season == ready.season }
                    ?: season?.let { withContext(Dispatchers.IO) { server.children(it.id) } }
            (state as? DetailsState.Ready)?.let { now ->
                val sameSeason = now.season == ready.season && now.episodes != null
                state =
                    now.copy(
                        details = details,
                        upNext = next?.episode ?: now.upNext,
                        seasons = now.seasons.map { fresh?.get(it.id) ?: it },
                        episodes =
                            if (sameSeason &&
                                episodes != null
                            ) {
                                episodes
                            } else {
                                now.episodes
                            },
                    )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't refresh progress", e)
        }
    }

    suspend fun rate(
        title: Title,
        stars: Int?,
    ) {
        withContext(Dispatchers.IO) { server.rate(title, stars) }
        refresh()
    }

    suspend fun check(manual: Boolean) {
        if (state !is DetailsState.Ready) return
        if (manual) {
            server.refreshTitle(id)
        } else {
            if (loading?.isActive == true || System.nanoTime() - updated < 30_000_000_000L) return
            withContext(Dispatchers.IO) { server.sections() }
            if (revision == server.libraryRevision && System.nanoTime() - updated < 120_000_000_000L) return
        }
        read(keep = true)
        loading?.join()
    }

    fun load() = read(keep = false)

    private fun read(keep: Boolean) {
        loading?.cancel()
        seasonJob?.cancel()
        val keepSeason = (state as? DetailsState.Ready)?.run { seasons.getOrNull(season)?.id }
        if (!keep) state = DetailsState.Loading
        loading =
            viewModelScope.launch {
                val loaded =
                    try {
                        DetailsState.Ready(withContext(Dispatchers.IO) { server.details(id) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Couldn't load details", e)
                        if (!keep) state = DetailsState.Failed
                        return@launch
                    }
                updated = System.nanoTime()
                revision = server.libraryRevision
                if (!keep || loaded.details.title.kind !is TitleKind.Show) state = loaded
                loaded.takeIf { it.details.title.kind is TitleKind.Show }?.let { ready ->
                    val seasons =
                        try {
                            withContext(Dispatchers.IO) { server.children(id) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Couldn't load seasons", e)
                            if (keep) return@launch
                            emptyList()
                        }
                    val next = upNext(ready.details.title, seasons)
                    // Start on the season kept from before, else the one chosen, else the up-next episode's season.
                    val start =
                        seasons.selectedSeason(keepSeason, season)
                            ?: next?.season
                            ?: seasons.indexOfFirst { !it.watched }.coerceAtLeast(0)
                    state =
                        ready.copy(
                            seasons = seasons,
                            episodes = if (seasons.isEmpty()) emptyList() else null,
                            upNext = next?.episode,
                        )
                    selectSeason(start, next?.episodes?.takeIf { next.season == start })
                }
            }
    }

    /**
     * The episode a show offers, like Plex's On Deck: the one most recently viewed while it is still in
     * progress, else the first unwatched regular episode numbered after it, crossing into the next unfinished
     * season, and past an episode that is the file just finished. Specials come up only when one is in progress.
     * A show never started, or finished, offers its first regular episode. Reads the last viewed episode and at
     * most two seasons, never the whole series.
     * Plex's own On Deck is not used: it drops shows untouched for a few weeks, which Bobaflix showed.
     */
    private suspend fun upNext(
        show: Title,
        seasons: List<Title>,
    ): UpNext? =
        try {
            withContext(Dispatchers.IO) {
                val regular = seasons.indices.filter { (seasons[it].kind as? TitleKind.Season)?.index != 0 }
                // A completed series and episode keep their play counts during a rewatch.
                val last = server.lastViewedEpisode(id)
                val lastKind = last?.kind as? TitleKind.Episode
                val lastSeason = seasons.indexOfFirst { (it.kind as? TitleKind.Season)?.index == lastKind?.season }
                if (last != null && last.offsetMs in 1 until last.durationMs && lastSeason >= 0) {
                    val episodes = server.children(seasons[lastSeason].id)
                    return@withContext UpNext(lastSeason, episodes, last)
                }
                val first = regular.firstOrNull() ?: return@withContext null
                if (show.watched) {
                    val opening = server.children(seasons[first].id)
                    return@withContext UpNext(first, opening, opening.firstOrNull())
                }
                val from = lastSeason.takeIf { last != null && it in regular } ?: first
                val episodes = server.children(seasons[from].id)
                val after =
                    lastKind?.let { it.episodeEnd ?: it.episode }?.takeIf { from == lastSeason } ?: Int.MIN_VALUE
                episodes
                    .firstOrNull {
                        (it.kind as? TitleKind.Episode)?.episode.let { n -> n != null && n > after } &&
                            !it.watched && (last == null || !server.repeats(last, it))
                    }?.let { return@withContext UpNext(from, episodes, it) }
                if (last == null) return@withContext UpNext(from, episodes, episodes.firstOrNull())
                // The rest of this season is watched or missing: the next season not yet finished.
                val later = regular.firstOrNull { it > from && !seasons[it].watched }
                if (later == null) {
                    val opening = if (from == first) episodes else server.children(seasons[first].id)
                    return@withContext UpNext(first, opening, opening.firstOrNull())
                }
                val next = server.children(seasons[later].id)
                UpNext(later, next, next.firstOrNull { !it.watched } ?: next.firstOrNull())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't find the episode to play", e)
            null
        }

    private class UpNext(
        val season: Int,
        val episodes: List<Title>,
        val episode: Title?,
    )

    fun selectSeason(
        index: Int,
        loaded: List<Title>? = null,
    ) {
        val ready = state as? DetailsState.Ready ?: return
        val season = ready.seasons.getOrNull(index) ?: return
        seasonJob?.cancel()
        if (loaded != null) {
            state = ready.copy(season = index, episodes = loaded)
            return
        }
        state = ready.copy(season = index, episodes = null)
        seasonJob?.cancel()
        seasonJob =
            viewModelScope.launch {
                val episodes =
                    try {
                        withContext(Dispatchers.IO) { server.children(season.id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Couldn't load episodes", e)
                        emptyList()
                    }
                (state as? DetailsState.Ready)?.takeIf { it.season == index }?.let {
                    state =
                        it.copy(episodes = episodes)
                }
            }
    }

    /** Plays [episode]'s first version from Plex's bookmark, without opening its details. */
    fun playEpisode(
        episode: Title,
        quality: PlaybackQuality,
        openDetails: (Title) -> Unit,
        onPlay: (String, String, Long, TitleDetails?) -> Unit,
    ) {
        returnTo = episode.id
        playError = false
        viewModelScope.launch {
            val details =
                try {
                    withContext(Dispatchers.IO) { server.resolveTitle(episode.id, episode.guid) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't load the episode to play", e)
                    null
                }
            if (details == null) {
                playError = true
                return@launch
            }
            val part = quality.preferred(details.versions) ?: return@launch openDetails(episode)
            val title = details.title
            onPlay(
                part.titleId ?: title.id,
                part.id,
                title.offsetMs.coerceIn(0, title.durationMs.coerceAtLeast(0)),
                details,
            )
        }
    }
}

private const val TAG = "Details"

/** The mark for a badge [badges] names, or null for a format with none, such as AAC. */
private fun badgeLogo(name: String): FormatLogo? =
    when (name) {
        "4K" -> FormatLogo.Uhd
        "1080p" -> FormatLogo.FullHd
        "720p" -> FormatLogo.Hd
        "SD" -> FormatLogo.Sd
        "HDR10" -> FormatLogo.Hdr10
        "HLG" -> FormatLogo.Hlg
        "Dolby Vision" -> FormatLogo.DolbyVision
        "SDR" -> FormatLogo.Sdr
        "Dolby Atmos" -> FormatLogo.DolbyAtmos
        "DTS-HD MA" -> FormatLogo.DtsHdMa
        "TrueHD" -> FormatLogo.DolbyTrueHd
        "Dolby Digital+" -> FormatLogo.DolbyDigitalPlus
        "Dolby Digital" -> FormatLogo.DolbyDigital
        "DTS" -> FormatLogo.Dts
        else -> null
    }

private fun MediaPart.badges(): List<String> {
    val video = tracks.filterIsInstance<Track.Video>().firstOrNull()?.format
    val audio = tracks.filterIsInstance<Track.Audio>().firstOrNull()
    return listOfNotNull(
        when (video?.resolution) {
            Resolution.UHD -> "4K"
            Resolution.FULL_HD -> "1080p"
            Resolution.HD -> "720p"
            Resolution.SD -> "SD"
            else -> null
        },
        when (video?.range) {
            DynamicRange.Hdr10 -> "HDR10"
            DynamicRange.Hlg -> "HLG"
            is DynamicRange.DolbyVision -> "Dolby Vision"
            DynamicRange.Sdr -> "SDR"
            null -> null
        },
        audio?.run {
            when {
                format.atmos -> {
                    "Dolby Atmos"
                }

                label?.contains("DTS-HD MA", true) == true -> {
                    "DTS-HD MA"
                }

                else -> {
                    when (format.codec) {
                        "truehd" -> "TrueHD"

                        "eac3" -> "Dolby Digital+"

                        "ac3" -> "Dolby Digital"

                        // Plex names DTS by its FourCC.
                        "dca", "dts" -> "DTS"

                        else -> format.codec?.uppercase()
                    }
                }
            }
        },
    )
}

@Composable
fun DetailsRoute(
    server: PlexServer,
    titleId: String,
    downloads: Downloads,
    saves: SaveSource,
    /** Also hands over the details this page read for the title, so the player needn't read them again. */
    onPlay: (titleId: String, partId: String, startMs: Long, resolved: TitleDetails?) -> Unit,
    onOpenTitle: (Title) -> Unit,
    onOpenShow: (Destination.Details) -> Unit,
    onBack: () -> Unit,
    onOpenPerson: (Credit, String) -> Unit,
    onWatchChange: suspend (Title, Boolean) -> Unit,
    quality: PlaybackQuality,
    downloadQuality: DownloadQuality,
    modifier: Modifier = Modifier,
    pickVersion: Boolean = false,
    onPickVersion: () -> Unit = {},
    season: Int? = null,
    onPlayExtra: (extraId: String) -> Unit = {},
    partyStatus: (@Composable (Title) -> Unit)? = null,
    onTogether: ((Title) -> Unit)? = null,
    onShuffle: ((Title) -> Unit)? = null,
    /** Opens the player paused on its subtitle search. */
    onFindSubtitles: ((titleId: String, partId: String, startMs: Long, resolved: TitleDetails?) -> Unit)? = null,
    /** Shows the libraries, to leave this title for another one. */
    onLibraries: (() -> Unit)? = null,
    /** The card that opened this page. Its artwork shows while the details load. */
    preview: Title? = null,
) {
    val serverId = server.storageId
    val model =
        viewModel(key = "details:${System.identityHashCode(server)}:$titleId") {
            DetailsModel(server, titleId, downloads, saves, season)
        }
    val restore = remember(model) { model.returnCredit }
    val app = LocalContext.current.applicationContext
    val look = remember(serverId) { DetailsLook(app, serverId) }
    val remote = !touch()
    var restoreExtra by remember(model) { mutableStateOf(model.returnExtra) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                runCatching { model.check(manual = false) }
                delay(60_000)
            }
        }
    }
    LaunchedEffect(model) { model.enter() }
    LifecycleResumeEffect(model) {
        val job = lifecycleScope.launch { downloads.refreshPlaces() }
        onPauseOrDispose { job.cancel() }
    }
    val watchlist =
        (model.state as? DetailsState.Ready)?.details?.watchlistId?.let { id ->
            val list =
                viewModel(key = "watchlist:${System.identityHashCode(server)}:${id.value}") {
                    WatchlistModel(server.watchlist, id)
                }
            LaunchedEffect(list) { list.refresh() }
            list.membership.action(list::toggle)
        }
    val more = viewModel(key = "more:${System.identityHashCode(server)}:$titleId") { MoreModel(server, titleId) }
    val extraIndex = more.extras.indexOfFirst { it.id == restoreExtra }
    // Extras and related titles wait until the page, and a show's episodes, are on screen.
    (model.state as? DetailsState.Ready)
        ?.takeIf { it.details.title.kind !is TitleKind.Show || it.episodes != null }
        ?.let { ready -> LaunchedEffect(more) { more.load(ready.details.title.kind) } }
    val rows by downloads.all.collectAsState(emptyList())
    val target by downloads.target.collectAsState()
    val save by model.saver.state.collectAsState()
    val notStarted by model.saver.failed.collectAsState()
    val context = LocalContext.current
    var info by remember(titleId) { mutableStateOf(false) }

    fun downloadState(
        part: MediaPart,
        output: DownloadQuality,
    ): DownloadState? {
        val title = (model.state as? DetailsState.Ready)?.details?.cut(part.titleId)?.title ?: return null
        if ((part.size ?: 0) <= 0) return null
        val key = title.saved(serverId, part, output)
        return rows.lastOrNull { it.part == key }?.state
    }
    val loaded = (model.state as? DetailsState.Ready)?.details?.title
    if (loaded?.kind is TitleKind.Show && DetailsOption.Theme in look.options) {
        ThemeMusic(loaded.id, server.calls) { server.themeMusic(loaded.id) }
    }
    // The card's poster is in memory, so colour the page from it rather than wait for the details.
    val poster = (preview?.poster ?: loaded?.poster)?.let { server.artworkUrl(it, 288, 432).toString() }
    val posterImage = rememberPosterImage(poster)
    CatalogTheme(posterImage) {
        Box(modifier) {
            var marking by remember(titleId) { mutableStateOf<Title?>(null) }
            marking?.let { target ->
                MarkTitle(target, onWatchChange) { marking = null }
            }
            DetailsScreen(
                model.state,
                model::load,
                quality,
                downloadQuality,
                ::downloadState,
                model::download,
                {
                    _,
                    part,
                    offset,
                    ->
                    onPlay(part.titleId ?: titleId, part.id, offset, (model.state as? DetailsState.Ready)?.details)
                },
                { part ->
                    part.tracks
                        .filterIsInstance<Track.Video>()
                        .firstOrNull()
                        ?.let {
                            context.screenOutput(it.format)
                        }.orEmpty()
                },
                info,
                { info = it },
                serverId,
                Episodes(
                    select = { index ->
                        val ready = model.state as? DetailsState.Ready
                        if (ready != null && index != ready.season && Log.isLoggable("PlayerMonitor", Log.DEBUG)) {
                            Log.d("PlayerMonitor", "season-select $index")
                        }
                        model.selectSeason(index)
                    },
                    open = {
                        model.returnTo = it.id
                        onOpenTitle(it)
                    },
                    play = { model.playEpisode(it, quality, onOpenTitle, onPlay) },
                    still = { episode -> episode.still?.let { server.artworkUrl(it, 448, 252).toString() } },
                    returnTo = model.returnTo,
                    mark = { marking = it },
                    save = { model.checkSeason(quality, downloadQuality) },
                    openShow = onOpenShow,
                    shuffle = onShuffle,
                ),
                pickVersion,
                onPickVersion,
                onBack = onBack,
                watchlist = watchlist,
                partyStatus = partyStatus,
                onTogether = onTogether,
                refresh =
                    refreshAction("title") {
                        model.check(manual = true)
                        (model.state as? DetailsState.Ready)?.let { more.load(it.details.title.kind, force = true) }
                    },
                onMark = { marking = it },
                onFindSubtitles =
                    onFindSubtitles?.let { find ->
                        { part, offset ->
                            val details = (model.state as? DetailsState.Ready)?.details
                            find(part.titleId ?: titleId, part.id, offset, details)
                        }
                    },
                onRate = model::rate,
                onLibraries = onLibraries,
                groups = server.groupEditor,
                preview = preview,
                storage = target.choice,
                onStorage = downloads::choosePlace,
                options = look.options,
                onOption = look::toggle,
                restoringExtra = extraIndex >= 0,
                rows = {
                    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        val ready = model.state as? DetailsState.Ready
                        CastAndCrew(
                            ready?.details?.credits.orEmpty(),
                            restore,
                            { server.artworkUrl(it, 160, 160).toString() },
                            restoringExtra = extraIndex >= 0,
                        ) {
                            model.returnCredit = it
                            if (ready != null) onOpenPerson(it, ready.details.title.name)
                        }
                        MoreRows(
                            more.extras,
                            more.related,
                            { extra -> extra.thumb?.let { server.artworkUrl(it, 448, 252).toString() } },
                            { title -> title.poster?.let { server.artworkUrl(it, 288, 432).toString() } },
                            {
                                if (remote) model.returnExtra = it.id
                                onPlayExtra(it.id)
                            },
                            onOpenTitle,
                            restoreIndex = extraIndex,
                            onRestore = { restoreExtra = null },
                        )
                    }
                },
            ) { title ->
                HeroArtwork(title.heroArt?.let { server.artworkUrl(it, 1920, 1080).toString() }, posterImage)
            }
            save?.let { SaveDialog(it, model.saver) }
            if (notStarted) PlayerText("Couldn’t start the download", Modifier.padding(32.dp))
            if (model.playError) PlayerText("Couldn’t play this episode", Modifier.padding(32.dp))
        }
    }
}

@Composable
internal fun DetailsScreen(
    state: DetailsState,
    retry: () -> Unit,
    quality: PlaybackQuality,
    downloadQuality: DownloadQuality,
    downloadState: (MediaPart, DownloadQuality) -> DownloadState?,
    onDownload: (Title, MediaPart, DownloadQuality) -> Unit,
    onPlay: (Title, MediaPart, Long) -> Unit,
    screenOutput: (MediaPart) -> String,
    info: Boolean,
    showInfo: (Boolean) -> Unit,
    serverId: String,
    episodes: Episodes = Episodes(),
    pickVersion: Boolean = false,
    onPickVersion: () -> Unit = {},
    onBack: () -> Unit = {},
    watchlist: ButtonAction? = null,
    refresh: ButtonAction = ButtonAction("Refresh title", {}, PlayerIcons.Refresh, iconOnly = true),
    onMark: (Title) -> Unit = {},
    /** Opens a file at an offset on the subtitle search. Null where the player can't search. */
    onFindSubtitles: ((MediaPart, Long) -> Unit)? = null,
    /** Saves the viewer's own stars, or takes them away. Null on a server without them. */
    onRate: (suspend (Title, stars: Int?) -> Unit)? = null,
    onLibraries: (() -> Unit)? = null,
    /** The server's playlists and collections. Null while offline. */
    groups: GroupEditor? = null,
    allowDownload: Boolean = true,
    /** The files this viewer may save. Null when they may save any. */
    originals: List<MediaPart>? = null,
    /** Whether the server makes smaller copies, so there is a quality to choose. */
    converts: Boolean = true,
    /** The card that opened the page. Its name and artwork fill the hero while the details load. */
    preview: Title? = null,
    /** Where a download goes. Null while there is only one place. */
    storage: StorageChoice? = null,
    onStorage: (Int) -> Unit = {},
    restoringExtra: Boolean = false,
    partyStatus: (@Composable (Title) -> Unit)? = null,
    onTogether: ((Title) -> Unit)? = null,
    /** What this viewer adds to the page or keeps off it. */
    options: Set<DetailsOption> = emptySet(),
    onOption: (DetailsOption) -> Unit = {},
    /** Full-width rows below the actions and any episodes, on both TV and touch. */
    rows: @Composable () -> Unit = {},
    artwork: @Composable (Title) -> Unit,
) {
    // Held above the states: returning from the player reloads, and a picker the player asked for must survive it.
    var picker by remember { mutableStateOf<VersionAction?>(null) }
    var returnToShowLink by rememberSaveable { mutableStateOf(false) }
    // Plex can briefly show retained details before reloading them on re-entry.
    val restoreShowLink = remember { returnToShowLink }
    val back = ButtonAction("Back", onBack, PlayerIcons.Back, iconOnly = true, cue = Cue.Back)
    // The player sends a version this screen can't show back here to choose another.
    val picked by rememberUpdatedState(onPickVersion)
    LaunchedEffect(pickVersion) {
        if (pickVersion) {
            picker = VersionAction.Play
            picked()
        }
    }
    val loading = state == DetailsState.Loading && preview != null
    var revealed by rememberSaveable { mutableStateOf(false) }
    val hides = DetailsOption.HideUnwatched in options && !revealed

    fun Title.shown() = if (hides) veiled() else this
    // One page before and after the details arrive, so the artwork, scroll and Back button carry on.
    val page =
        when (val opened = if (loading) DetailsState.Ready(TitleDetails(preview.asOpened(), emptyList())) else state) {
            is DetailsState.Ready -> opened.copy(episodes = opened.episodes?.map { it.shown() })
            else -> opened
        }
    val fade by fadeWhenReady(!loading)
    PlayerBackground {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when (page) {
                DetailsState.Loading -> {
                    Loading()
                    PlayerButton(back, Modifier.align(Alignment.TopStart).catalogInsets())
                }

                DetailsState.Failed -> {
                    Column {
                        PlayerText("Couldn’t load this title")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PlayerButton(back)
                            PlayerButton(ButtonAction("Retry", retry))
                        }
                    }
                }

                is DetailsState.Ready -> {
                    val title = page.details.title
                    LaunchedEffect(title.id, loading) { if (!loading) Log.d("PlayerPerf", "details-ready") }
                    val versions = page.details.versions
                    val preferred = quality.preferred(page.details)
                    val part = preferred ?: versions.firstNotNullOfOrNull { it.parts.singleOrNull() }
                    val offset = title.offsetMs.coerceIn(0, title.durationMs.coerceAtLeast(0))
                    picker?.takeUnless { loading }?.let { action ->
                        PlayerDialog(onDismissRequest = { picker = null }) {
                            VersionChoices(page.details, preferred, action, downloadState, {
                                picker = null
                            }, downloadQuality, originals, converts, storage, onStorage) { choice, output ->
                                picker = null
                                val cut = page.details.cut(choice.titleId).title
                                when (action) {
                                    VersionAction.Download -> {
                                        onDownload(cut, choice, output)
                                    }

                                    VersionAction.StartOver -> {
                                        onPlay(title, choice, 0)
                                    }

                                    VersionAction.Play -> {
                                        val place = cut.offsetMs.coerceIn(0, cut.durationMs.coerceAtLeast(0))
                                        onPlay(title, choice, place)
                                    }

                                    VersionAction.Together -> {
                                        onTogether?.invoke(cut)
                                    }

                                    VersionAction.Subtitles -> {
                                        val place = cut.offsetMs.coerceIn(0, cut.durationMs.coerceAtLeast(0))
                                        onFindSubtitles?.invoke(choice, place)
                                    }
                                }
                            }
                        }
                    }
                    val source =
                        if (originals ==
                            null
                        ) {
                            part
                        } else {
                            originals.find { it == part } ?: originals.firstOrNull()
                        }
                    val download = source?.let { downloadState(it, downloadQuality) }
                    val sourceTitle = page.details.cut(source?.titleId).title
                    val downloadSize = downloadQuality.estimate(sourceTitle.durationMs, source?.size ?: 0)
                    val focus = remember { FocusRequester() }
                    val play = remember { FocusRequester() }
                    val showLink = remember { FocusRequester() }
                    val show = title.kind is TitleKind.Show
                    var customising by remember(title.id) { mutableStateOf(false) }
                    if (customising) {
                        PlayerDialog(onDismissRequest = { customising = false }) {
                            CustomiseDetails(options, onOption) { customising = false }
                        }
                    }
                    var rating by remember(title.id) { mutableStateOf(false) }
                    if (rating && onRate != null) {
                        RateTitle(title.name, page.details.stars, { onRate(title, it) }) { rating = false }
                    }
                    var adding by remember(title.id) { mutableStateOf(false) }
                    if (adding && groups != null) AddToGroup(title, groups) { adding = false }
                    var more by remember(title.id) { mutableStateOf(false) }
                    if (more) {
                        val choices =
                            buildList {
                                if (part != null && versions.size > 1) {
                                    val version = { picker = VersionAction.Play }
                                    add(ButtonAction("Play version", version, PlayerIcons.Versions, cue = Cue.Open))
                                }
                                if (part != null && offset > 0) {
                                    val restart = {
                                        if (preferred == null) {
                                            picker = VersionAction.StartOver
                                        } else {
                                            onPlay(title, preferred, 0)
                                        }
                                    }
                                    add(ButtonAction("Start over", restart, PlayerIcons.StartOver))
                                }
                                if (part != null && onFindSubtitles != null) {
                                    val find = {
                                        if (preferred == null) {
                                            picker = VersionAction.Subtitles
                                        } else {
                                            onFindSubtitles(preferred, offset)
                                        }
                                    }
                                    add(ButtonAction("Find subtitles", find, PlayerIcons.Subtitles, cue = Cue.Open))
                                }
                                episodes.shuffle?.takeIf { show && page.upNext != null }?.let { shuffle ->
                                    add(ButtonAction("Shuffle episodes", { shuffle(title) }, PlayerIcons.Shuffle))
                                }
                                val mark = if (title.watched) "Mark unwatched" else "Mark watched"
                                add(ButtonAction(mark, { onMark(title) }, title.watchIcon, cue = Cue.Open))
                                if (onRate != null) {
                                    val stars = page.details.stars
                                    val name = stars?.let { "Your rating: ${stars(it)}" } ?: "Rate"
                                    val icon = if (stars == null) PlayerIcons.StarOutline else PlayerIcons.Star
                                    add(ButtonAction(name, { rating = true }, icon, cue = Cue.Open))
                                }
                                if (groups != null) {
                                    add(ButtonAction("Add to…", { adding = true }, PlayerIcons.Add, cue = Cue.Open))
                                }
                                add(refresh)
                                if (hides && (title.unseen || page.episodes.orEmpty().any { it.unseen })) {
                                    val reveal = { revealed = true }
                                    add(ButtonAction("Show pictures and plots", reveal, PlayerIcons.ShowPassword))
                                }
                                if (onLibraries != null) {
                                    add(ButtonAction("Libraries", onLibraries, PlayerIcons.Library, cue = Cue.Open))
                                }
                                val look = { customising = true }
                                add(ButtonAction("Customise Details", look, PlayerIcons.Appearance, cue = Cue.Open))
                            }
                        TitleActions(title, serverId, choices) { more = false }
                    }
                    val actions =
                        buildList {
                            if (loading) return@buildList
                            // A show plays its up-next episode, named so the viewer knows which.
                            val next = page.upNext.takeIf { show }
                            val number = next?.kind as? TitleKind.Episode
                            if (next != null && number?.season != null && number.episode != null) {
                                val label = if (next.offsetMs > 0) "Resume" else "Play"
                                add(
                                    ButtonAction(
                                        "$label S${number.season} E${number.episode}",
                                        { episodes.play(next) },
                                        PlayerIcons.Play,
                                        primary = true,
                                    ),
                                )
                            }
                            if (part != null) {
                                add(
                                    ButtonAction(
                                        if (offset > 0) "Resume" else "Play",
                                        {
                                            if (preferred == null) {
                                                picker = VersionAction.Play
                                            } else {
                                                onPlay(title, preferred, offset)
                                            }
                                        },
                                        PlayerIcons.Play,
                                        true,
                                        { picker = VersionAction.Play },
                                        cue = if (preferred == null) Cue.Open else Cue.Tap,
                                    ),
                                )
                            }
                            val shared =
                                next ?: title.takeIf {
                                    part != null && (it.kind is TitleKind.Movie || it.kind is TitleKind.Episode)
                                }
                            val afterPlay = size
                            if (show || title.kind is TitleKind.Movie) watchlist?.let { add(it) }
                            if (source != null && allowDownload) {
                                if ((originals ?: versions).size > 1) {
                                    add(
                                        ButtonAction(
                                            "Download",
                                            { picker = VersionAction.Download },
                                            PlayerIcons.Download,
                                            iconOnly = true,
                                            cue = Cue.Open,
                                        ),
                                    )
                                } else if ((source.size ?: 0) > 0) {
                                    add(
                                        ButtonAction(
                                            when (download) {
                                                null -> "Download"
                                                DownloadState.Queued -> "Queued"
                                                is DownloadState.WaitingForUnmetered -> "Waiting for unmetered network"
                                                is DownloadState.Downloading -> "Downloading"
                                                DownloadState.Verifying -> "Verifying"
                                                is DownloadState.Paused -> "Download paused"
                                                is DownloadState.Ready -> "Downloaded"
                                                is DownloadState.Failed -> "Retry download"
                                                DownloadState.Unavailable -> "Unavailable"
                                            },
                                            {
                                                if (!converts && (storage == null || download.started)) {
                                                    onDownload(sourceTitle, source, DownloadQuality.Original)
                                                } else {
                                                    picker = VersionAction.Download
                                                }
                                            },
                                            if (download is DownloadState.Ready) {
                                                PlayerIcons.DownloadDone
                                            } else {
                                                PlayerIcons.Download
                                            },
                                            iconOnly = true,
                                            cue = Cue.Open,
                                            progress =
                                                when (download) {
                                                    is DownloadState.Downloading -> {
                                                        (
                                                            download.bytes.toFloat() /
                                                                downloadSize
                                                        ).coerceIn(0f, 1f)
                                                    }

                                                    is DownloadState.Paused -> {
                                                        (download.bytes.toFloat() / downloadSize).coerceIn(0f, 1f)
                                                    }

                                                    DownloadState.Queued, DownloadState.Verifying -> {
                                                        0f
                                                    }

                                                    else -> {
                                                        null
                                                    }
                                                },
                                        ),
                                    )
                                }
                            }
                            add(
                                ButtonAction(
                                    "More actions",
                                    { more = true },
                                    PlayerIcons.More,
                                    iconOnly = true,
                                    cue = Cue.Open,
                                ),
                            )
                            if (onTogether != null && shared != null) {
                                val suffix =
                                    if (number?.season != null && number.episode != null) {
                                        " S${number.season} E${number.episode}"
                                    } else {
                                        ""
                                    }
                                // The touch toolbar pins Play at the trailing edge.
                                add(
                                    if (touch()) size else afterPlay,
                                    ButtonAction(
                                        "Watch Together$suffix",
                                        {
                                            if (shared == title && page.details.cuts.size > 1) {
                                                picker = VersionAction.Together
                                            } else {
                                                onTogether(shared)
                                            }
                                        },
                                        PlayerIcons.Party,
                                        cue = Cue.Open,
                                        revealLabelOnFocus = true,
                                    ),
                                )
                            }
                        }
                    if (info) {
                        Popover {
                            MediaInfo(
                                page.details.copy(title = title.shown()),
                                part,
                                screenOutput,
                            ) { showInfo(false) }
                        }
                        return@Box
                    }
                    val header: @Composable () -> Unit = {
                        DetailHero(
                            artwork = {
                                // A card without a backdrop may yet get one, so keep its poster blurred until then.
                                val unsure = loading && title.backdrop == null && title.still == null
                                artwork(title.shown().let { if (unsure) it.copy(poster = null) else it })
                            },
                            top = {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PlayerButton(back)
                                    ShowLink(title, Modifier.focusRequester(showLink)) {
                                        returnToShowLink = true
                                        episodes.openShow(it)
                                    }
                                }
                            },
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Heading(
                                    page,
                                    part,
                                    loading,
                                    { fade },
                                    title.shown().summary,
                                    options,
                                ) { showInfo(true) }
                                if (!loading) partyStatus?.invoke(page.upNext ?: title)
                                if (loading && !touch()) {
                                    // Hold the buttons' place, so the name above stays still when they arrive.
                                    Spacer(Modifier.height(ButtonHeight))
                                } else if (!touch()) {
                                    ButtonGroup(
                                        actions,
                                        Modifier
                                            .graphicsLayer { alpha = fade }
                                            .focusRequester(focus)
                                            .focusRequester(play),
                                    )
                                }
                            }
                        }
                    }
                    DetailShell(
                        actions = actions,
                        touchContent = { scroll, padding ->
                            TouchDetails(page, episodes, rows, scroll, padding, loading, { fade }, header)
                        },
                    ) {
                        val belowEpisodes = remember { FocusRequester() }
                        Column(
                            Modifier.fillMaxWidth().panelScroll(),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            header()
                            if (!loading) {
                                Column(
                                    Modifier.graphicsLayer { alpha = fade },
                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                ) {
                                    if (show) EpisodePicker(page, episodes, focus, belowEpisodes, restoringExtra)
                                    Box(Modifier.focusRequester(belowEpisodes)) { rows() }
                                }
                            }
                        }
                        val playFirst = show && page.upNext != null && episodes.returnTo == null
                        LaunchedEffect(loading, page.episodes?.isEmpty(), playFirst) {
                            if (loading || restoringExtra) return@LaunchedEffect
                            when {
                                restoreShowLink && (title.kind as? TitleKind.Episode)?.showTitleId != null -> {
                                    showLink.requestAnnouncedFocus()
                                    returnToShowLink = false
                                }

                                // The season chip shares [focus] as its fallback, so Play needs its own.
                                playFirst -> {
                                    play.requestAnnouncedFocus()
                                }

                                !show || page.episodes?.isEmpty() == true -> {
                                    focus.requestAnnouncedFocus()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What a card already knows about the page it opens. A season opens its show. */
private fun Title.asOpened(): Title {
    val season = kind as? TitleKind.Season ?: return this
    return copy(name = season.show, summary = null, offsetMs = 0, kind = TitleKind.Show(null), watched = false)
}

/** What an episode knows about its series, or null without the series' name. */
private fun Title.series(): Title? {
    val episode = kind as? TitleKind.Episode ?: return null
    val id = episode.showTitleId ?: return null
    if (episode.show.isBlank()) return null
    // Without a series poster, Jellyfin's episodes fall back to their own still.
    return Title(
        id,
        episode.show,
        0,
        0,
        TitleKind.Show(null),
        poster = poster.takeIf { it != still },
        backdrop = backdrop,
    )
}

/** Keep the toolbar in reach while long seasons scroll lazily below the title. */
@Composable
private fun TouchDetails(
    state: DetailsState.Ready,
    episodes: Episodes,
    rows: @Composable () -> Unit,
    scroll: LazyListState,
    padding: PaddingValues,
    loading: Boolean,
    fade: () -> Float,
    banner: @Composable () -> Unit,
) {
    val show = !loading && state.details.title.kind is TitleKind.Show
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val start = padding.calculateStartPadding(LocalLayoutDirection.current)
        val end = padding.calculateEndPadding(LocalLayoutDirection.current)
        val gutter = Modifier.padding(start = start, end = end)
        val details = gutter.graphicsLayer { alpha = fade() }
        val columns = if (maxWidth - start - end >= 600.dp * LocalDensity.current.fontScale) 2 else 1
        val titles = if (show) state.episodes.orEmpty() else emptyList()
        if (titles.isNotEmpty()) {
            // The title and season picker precede the first episode row.
            PrefetchShelves(scroll, { StillWidth }, columns) { row, card ->
                titles.getOrNull((row - 2) * columns + card)?.let(episodes.still)
            }
        }
        LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())) {
            item("banner") { Box(gutter.padding(top = 16.dp)) { banner() } }
            if (show) {
                item("seasons") {
                    Box(details.padding(top = 20.dp)) { TouchSeasons(state, episodes) }
                }
            }
            items((titles.size + columns - 1) / columns) { row ->
                Row(details.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(columns) { card ->
                        val episode = titles.getOrNull(row * columns + card)
                        if (episode == null) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            EpisodeRow(episode, episodes, Modifier.weight(1f))
                        }
                    }
                }
            }
            if (!loading) {
                item("rows") {
                    Column(details.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) { rows() }
                }
            }
        }
    }
}

/** An episode's way to its series. Without a series to open, [Heading] names it instead. */
@Composable
private fun ShowLink(
    title: Title,
    modifier: Modifier = Modifier,
    openShow: (Destination.Details) -> Unit,
) {
    val kind = title.kind as? TitleKind.Episode ?: return
    val showId = kind.showTitleId ?: return
    PlayerButton(
        ButtonAction(
            if (kind.show.isBlank()) "Go to series" else kind.showLabel,
            { openShow(Destination.Details(showId, kind.season, preview = title.series())) },
            cue = Cue.Open,
        ),
        modifier.semantics { onClick(label = "Go to series", action = null) },
    )
}

private val TitleKind.Episode.showLabel get() =
    listOfNotNull(
        show.takeIf(String::isNotBlank),
        season?.let { season -> episode?.let { "S$season E$it" } },
    ).joinToString(" · ")

@Composable
private fun Heading(
    state: DetailsState.Ready,
    part: MediaPart?,
    loading: Boolean,
    fade: () -> Float,
    summary: String?,
    options: Set<DetailsOption>,
    onInfo: () -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val title = state.details.title
    (title.kind as? TitleKind.Episode)
        ?.takeIf { it.showTitleId == null && it.showLabel.isNotEmpty() }
        ?.let { PlayerText(it.showLabel, style = PlayerTheme.type.title) }
    val large = LocalDensity.current.fontScale > 1.3f
    val type = if (large) PlayerTheme.type.headline else PlayerTheme.type.hero
    PlayerText(title.name, style = type, maxLines = 2)
    val meta = facts(state.details).joinToString(" · ")
    if (meta.isNotEmpty()) PlayerText(meta, color = PlayerTheme.colors.onSurfaceVariant, maxLines = 2)
    val rating =
        state.details.ratings
            .firstOrNull()
            .takeIf { DetailsOption.Rating in options }
    val format = part?.badges().takeIf { DetailsOption.Format in options }
    val extras = listOfNotNull(rating?.label(), format?.joinToString(" · ")).filter { it.isNotEmpty() }
    if (extras.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            extras.forEach { PlayerText(it, color = PlayerTheme.colors.primary) }
        }
    }
    val resume = state.upNext ?: title
    ResumeLine(resume.offsetMs, resume.durationMs, Modifier.widthIn(max = 336.dp))
    if (!loading && part == null && title.kind !is TitleKind.Show) {
        PlayerText("No single-file original available for this version")
    }
    Row(
        Modifier.widthIn(max = 512.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        summary?.let { PlayerText(it, Modifier.weight(1f, fill = false), maxLines = 2) }
        if (loading) {
            Spacer(Modifier.size(48.dp))
        } else {
            ToolbarButton(PlayerIcons.Info, null, onInfo, Modifier.graphicsLayer { alpha = fade() })
        }
    }
}

@Composable
private fun TitleActions(
    title: Title,
    serverId: String,
    choices: List<ButtonAction>,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val preferences =
        remember(serverId, title.id, title.guid) {
            if (title.kind is TitleKind.Show) ShowTrackPreferences(context, serverId, title) else null
        }
    var audio by remember(preferences) { mutableStateOf(preferences?.seriesAudio) }
    var picking by remember(preferences) { mutableStateOf(false) }
    PlayerDialog(onDismissRequest = { if (picking) picking = false else close() }) {
        val selected = audio
        if (picking && selected != null && preferences != null) {
            SeriesLanguageMenu(selected) {
                preferences.setSeriesAudio(it)
                audio = it
                picking = false
            }
        } else {
            MoreActions(title.name, choices, selected, { picking = true }, close = close)
        }
    }
}

private fun seriesLanguageName(choice: SeriesAudio) =
    when (choice) {
        SeriesAudio.FollowPlayback -> "Use playback setting"
        SeriesAudio.Original -> "Original language"
        is SeriesAudio.Language -> Locale.forLanguageTag(choice.code).displayLanguage
    }

@Composable
private fun SeriesLanguageMenu(
    selected: SeriesAudio,
    choose: (SeriesAudio) -> Unit,
) {
    val choices =
        remember {
            listOf(SeriesAudio.FollowPlayback, SeriesAudio.Original) +
                LanguagePreferences.orderedLanguages().map { SeriesAudio.Language(it) }
        }
    ChoiceMenu("Audio language", choices, selected, ::seriesLanguageName, choose = choose)
}

@Composable
private fun MoreActions(
    name: String,
    choices: List<ButtonAction>,
    audio: SeriesAudio? = null,
    pickAudio: () -> Unit = {},
    dismissLabel: String = "Back",
    close: () -> Unit,
) {
    val first = remember { FocusRequester() }
    DialogPanel(name) {
        if (audio != null) {
            PreferenceRow("Audio language", seriesLanguageName(audio), pickAudio, Modifier.focusRequester(first))
        }
        choices.forEachIndexed { i, choice ->
            PlayerButton(
                ButtonAction(choice.label, {
                    close()
                    choice.onClick()
                }, choice.icon, cue = choice.cue),
                if (audio == null && i == 0) Modifier.focusRequester(first) else Modifier,
            )
        }
        PlayerButton(ButtonAction(dismissLabel, close, cue = Cue.Back))
        // In touch mode a forced focus leaves a ripple under the first label without the keyboard highlight.
        val focusOnOpen = showsFocus()
        LaunchedEffect(Unit) { if (focusOnOpen) first.requestFocus() }
    }
}

@Composable
private fun MediaInfo(
    details: TitleDetails,
    part: MediaPart?,
    screenOutput: (MediaPart) -> String,
    close: () -> Unit,
) {
    BackHandler(onBack = PlayerTheme.feedback.action(Cue.Back, close))
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    Panel {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.weight(1f, fill = false).panelScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlayerText(details.title.name, style = PlayerTheme.type.headline)
                TitleFacts(facts(details).joinToString(" · "), details.ratings)
                part?.badges()?.takeIf { it.isNotEmpty() }?.let { names ->
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        names.forEach { name -> badgeLogo(name)?.let { FormatBadge(it) } ?: FormatBadge(name) }
                    }
                }
                val values = about(details, part, screenOutput)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= 560.dp * LocalDensity.current.fontScale && values.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                            details.title.summary?.let { PlayerText(it, Modifier.weight(3f)) }
                            About(values, Modifier.weight(2f))
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            details.title.summary?.let { PlayerText(it) }
                            About(values)
                        }
                    }
                }
            }
            PlayerButton(
                ButtonAction("Done", close, cue = Cue.Back),
                Modifier.focusRequester(focus).onPreviewKeyEvent {
                    val direction =
                        when (it.key) {
                            Key.DirectionDown -> 1
                            Key.DirectionUp -> if (scroll.canScrollBackward) -1 else return@onPreviewKeyEvent false
                            else -> return@onPreviewKeyEvent false
                        }
                    if (it.type == KeyEventType.KeyDown) {
                        scope.launch { scroll.scrollBy(direction * scroll.viewportSize / 2f) }
                    }
                    true
                },
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

private fun facts(details: TitleDetails): List<String> {
    val title = details.title
    val year =
        details.year ?: (title.kind as? TitleKind.Movie)?.year ?: (title.kind as? TitleKind.Show)?.year
    // With no cut chosen yet, no one length is the film's.
    val length = title.durationMs.takeIf { title.kind !is TitleKind.Show && it > 0 && details.resumed != null }
    val runtime = length?.let(::duration)
    val status = "Watched".takeIf { title.watched }
    return listOfNotNull(year?.toString(), details.contentRating, runtime, status) + details.genres.take(3)
}

private fun duration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
}

/** Facts about the title and its file, each a label and a value. */
private fun about(
    details: TitleDetails,
    part: MediaPart?,
    screenOutput: (MediaPart) -> String,
): List<Pair<String, String>> {
    val video =
        part
            ?.tracks
            ?.filterIsInstance<Track.Video>()
            ?.firstOrNull()
            ?.format
    return listOfNotNull(
        details.studios.firstOrNull()?.let { "Studio" to it },
        video?.let {
            "Video" to
                listOfNotNull(
                    "${it.width} × ${it.height}",
                    (it.range as? DynamicRange.DolbyVision)?.profile?.let { p -> "Dolby Vision Profile $p" },
                ).joinToString(" · ")
        },
        part?.let { "Plays as" to screenOutput(it) }?.takeIf { it.second.isNotBlank() },
        part?.size?.takeIf { it > 0 }?.let {
            "File" to if (it >= 1e9) "%.1f GB".format(it / 1e9) else "%.0f MB".format(it / 1e6)
        },
    )
}

@Composable
private fun About(
    facts: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
) {
    if (facts.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        facts.forEach { (label, value) ->
            Column {
                PlayerText(label, style = PlayerTheme.type.caption, color = PlayerTheme.colors.onSurfaceVariant)
                PlayerText(value)
            }
        }
    }
}

@Composable
private fun TouchSeasons(
    state: DetailsState.Ready,
    actions: Episodes,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val season = state.seasons.getOrNull(state.season)
        if (season == null || (actions.mark == null && actions.save == null)) {
            SeasonRow(state, actions)
        } else {
            val button = remember { FocusRequester() }
            var menu by rememberSaveable(season.id) { mutableStateOf(false) }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Leave room for the selected chip and a glimpse of the next, even with large text.
                val menuWidth = if (state.seasons.size > 1) (maxWidth - 88.dp).coerceAtLeast(48.dp) else maxWidth
                val compact = maxWidth < 280.dp * LocalDensity.current.fontScale
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.seasons.size > 1) SeasonRow(state, actions, Modifier.weight(1f), compact = compact)
                    ToolbarButton(
                        PlayerIcons.More,
                        season.name,
                        { menu = true },
                        Modifier
                            .focusRequester(button)
                            .widthIn(max = menuWidth)
                            .background(PlayerTheme.colors.secondaryContainer, RoundedCornerShape(50)),
                        contentDescription = "${season.name} actions",
                    )
                }
            }
            if (menu) {
                val close: () -> Unit = {
                    menu = false
                    button.requestFocus()
                }
                PlayerDialog(onDismissRequest = close) {
                    SeasonActions(state.details.title.name, season, actions, close)
                }
            }
        }
        when {
            state.episodes == null -> Loading()
            state.episodes.isEmpty() -> PlayerText("No episodes")
        }
    }
}

@Composable
private fun SeasonActions(
    show: String,
    season: Title,
    actions: Episodes,
    close: () -> Unit,
) {
    val choices =
        buildList {
            actions.mark?.let { mark ->
                val status = if (season.watched) "unwatched" else "watched"
                add(ButtonAction("Mark ${season.name} $status", { mark(season) }, season.watchIcon, cue = Cue.Open))
            }
            actions.save?.let { save ->
                add(ButtonAction("Download ${season.name}", save, PlayerIcons.Download, cue = Cue.Open))
            }
        }
    MoreActions("$show · ${season.name}", choices, dismissLabel = "Cancel", close = close)
}

/** When the chosen season is empty, the remote returns to its chip or the lone season's download button. */
@Composable
private fun SeasonRow(
    state: DetailsState.Ready,
    actions: Episodes,
    modifier: Modifier = Modifier,
    fallback: FocusRequester? = null,
    compact: Boolean = false,
) {
    if (state.seasons.isEmpty()) return
    // Leave the previous season in sight and the selected chip clear of the edge fade.
    val peek = with(LocalDensity.current) { (if (compact) 8.dp else 12.dp).roundToPx() }
    val row =
        rememberLazyListState(
            initialFirstVisibleItemIndex = if (fallback == null) state.season else (state.season - 1).coerceAtLeast(0),
            initialFirstVisibleItemScrollOffset = if (fallback == null && state.season > 0) -peek else 0,
        )
    if (fallback == null) {
        // Selecting Season 10 widens both the chip and the menu. Scroll against their new widths.
        LaunchedEffect(state.season, compact) { row.scrollToItem(state.season, -peek) }
    }
    val focus = if (fallback != null) Modifier.focusRequester(fallback) else Modifier
    LazyRow(
        modifier = if (compact) modifier else modifier.frostedEdges(row),
        state = row,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        contentPadding = PaddingValues(vertical = if (touch()) 0.dp else 8.dp),
    ) {
        if (state.seasons.size > 1 || actions.save == null) {
            itemsIndexed(state.seasons, key = { _, season -> season.id }) { index, season ->
                val selected = index == state.season
                val number = (season.kind as? TitleKind.Season)?.index
                FilterChip(
                    label =
                        if (compact && number != null &&
                            season.name == "Season $number"
                        ) {
                            "$number"
                        } else {
                            season.name
                        },
                    spokenLabel = season.name,
                    selected = selected,
                    onClick = { actions.select(index) },
                    modifier = if (selected) focus else Modifier,
                    horizontalPadding = if (compact) 8.dp else 16.dp,
                )
            }
        }
        if (fallback == null) return@LazyRow
        if (actions.mark != null) item(key = "mark") { SeasonWatchButton(state, actions) }
        if (actions.save != null) {
            item(key = "download") {
                ToolbarButton(
                    PlayerIcons.Download,
                    null,
                    actions.save,
                    if (state.seasons.size == 1) focus else Modifier,
                )
            }
        }
    }
}

private val StillWidth = 128.dp

/** The episode's picture, or its number where there is none to show. */
@Composable
private fun EpisodeStill(
    still: String?,
    number: Int?,
) {
    if (still != null) {
        AsyncImage(still, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    } else if (number != null) {
        Box(
            // The name beside it says the number too.
            Modifier.fillMaxSize().background(PlayerTheme.colors.surfaceContainerHigh).clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            PlayerText("$number", style = PlayerTheme.type.headline, color = PlayerTheme.colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Title,
    actions: Episodes,
    modifier: Modifier = Modifier,
) {
    val number = (episode.kind as? TitleKind.Episode)?.episode
    WideRow({ actions.open(episode) }, modifier, onLongClick = { actions.play(episode) }, cue = Cue.Open) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(
                Modifier
                    .width(StillWidth)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(PlayerTheme.colors.primaryContainer),
            ) {
                EpisodeStill(actions.still(episode), number)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PlayerText(
                    listOfNotNull(number?.let { "$it." }, episode.name).joinToString(" "),
                    style = PlayerTheme.type.label,
                    maxLines = 2,
                )
                PlayerText(
                    episode.progress(),
                    style = PlayerTheme.type.caption,
                    color = PlayerTheme.colors.onSurfaceVariant,
                    maxLines = 1,
                )
                episode.summary?.let {
                    PlayerText(
                        it,
                        style = PlayerTheme.type.caption,
                        color = PlayerTheme.colors.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

private val Title.watchIcon get() = if (watched) PlayerIcons.Watched else PlayerIcons.Unwatched

@Composable
private fun SeasonWatchButton(
    state: DetailsState.Ready,
    actions: Episodes,
) {
    val season = state.seasons.getOrNull(state.season) ?: return
    ToolbarButton(season.watchIcon, if (season.watched) "Mark season unwatched" else "Mark season watched", {
        actions.mark?.invoke(season)
    })
}

@Composable
internal fun MarkTitle(
    target: Title,
    onChange: suspend (Title, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val kind = target.kind
    WatchedDialog(
        if (kind is TitleKind.Season) "${kind.show} · ${target.name}" else target.name,
        target.watched,
        kind is TitleKind.Show || kind is TitleKind.Season,
        onDismiss,
        { onChange(target, it) },
    )
}

/** What the show page does with its seasons and episodes. OK opens an episode; holding OK plays it. */
internal class Episodes(
    val select: (Int) -> Unit = {},
    val open: (Title) -> Unit = {},
    val play: (Title) -> Unit = {},
    val still: (Title) -> String? = { null },
    val returnTo: String? = null,
    val mark: ((Title) -> Unit)? = {},
    /** Saves the chosen season, or every season when true. */
    val save: (() -> Unit)? = {},
    /** Opens the show an episode belongs to. */
    val openShow: (Destination.Details) -> Unit = {},
    /** Plays a show's episodes in a random order. */
    val shuffle: ((Title) -> Unit)? = null,
)

/** Already saved or on its way, so there is nothing to choose. */
private val DownloadState?.started get() = this != null && this !is DownloadState.Failed

private enum class VersionAction { Play, StartOver, Download, Together, Subtitles }

@Composable
private fun VersionChoices(
    details: TitleDetails,
    preferred: MediaPart?,
    action: VersionAction,
    downloadState: (MediaPart, DownloadQuality) -> DownloadState?,
    close: () -> Unit,
    default: DownloadQuality,
    originals: List<MediaPart>?,
    converts: Boolean = true,
    storage: StorageChoice? = null,
    onStorage: (Int) -> Unit = {},
    choose: (MediaPart, DownloadQuality) -> Unit,
) {
    var output by remember(default) { mutableStateOf(default) }
    val durationMs = details.title.durationMs
    val cuts = details.cuts
    // Keep one cut's files together, in the order its best file comes.
    val versions =
        remember(details) {
            details.versions
                .groupBy { v ->
                    cuts.indexOfFirst { v in it.versions }
                }.values
                .flatten()
        }
    val lengths = versions.mapNotNull { it.parts.singleOrNull()?.durationMs }
    // With several lengths the cut comes first, and its files are told apart below it.
    val byCut = cuts.size > 1 || (lengths.maxOrNull() ?: 0) - (lengths.minOrNull() ?: 0) > 15_000
    val libraries = versions.mapNotNull { it.library }.distinct().size > 1
    val name =
        when (action) {
            VersionAction.Download -> "Download"
            VersionAction.Together -> "Watch Together"
            VersionAction.Subtitles -> "Find subtitles"
            else -> "Play version"
        }
    DialogPanel(name, Modifier.widthIn(max = 560.dp)) {
        if (action == VersionAction.Download) storage?.let { StorageChips(it, onStorage) }
        if (action == VersionAction.Download && converts) {
            QualityChips(output, { output = it })
            if (output != DownloadQuality.Original) {
                val estimate = if (durationMs > 0) " · about ${gigabytes(output.estimate(durationMs, 0))}" else ""
                PlayerText("Download: up to ${output.label}$estimate")
            }
        }
        // Several cuts are a choice to make, not a sign that none of the files fits.
        if (preferred == null && details.resumed != null && action != VersionAction.Download) {
            PlayerText("No original matches your playback range.")
        }
        val focus = remember { FocusRequester() }

        fun available(part: MediaPart?) =
            part != null &&
                (
                    action != VersionAction.Download ||
                        (
                            (part.size ?: 0) > 0 && originals?.contains(part) != false &&
                                !downloadState(part, output).started
                        )
                )
        val first =
            versions
                .indexOfFirst {
                    it.parts.singleOrNull() == preferred &&
                        available(
                            preferred,
                        )
                }.takeIf { it >= 0 }
                ?: versions.indexOfFirst { available(it.parts.singleOrNull()) }
        versions.forEachIndexed { i, version ->
            val part = version.parts.singleOrNull()
            val file = version.parts.firstOrNull()
            val cut = details.cut(file?.titleId).title
            val length = file?.durationMs ?: cut.durationMs
            val edition = file?.edition?.trim()?.takeIf { it.isNotEmpty() }
            val facts = file?.badges().orEmpty() + listOfNotNull(version.library.takeIf { libraries })
            val heading = listOfNotNull(edition, length.takeIf { byCut && it > 0 }?.let(::duration))
            val label = (heading + facts).joinToString(" · ").ifEmpty { "Version ${i + 1}" }
            val left =
                (length - cut.offsetMs)
                    .takeIf { action == VersionAction.Play && cut.offsetMs > 0 && it > 0 }
                    ?.let { "${time(it + 999)} left" }
            if (part == null) {
                PlayerText("$label · Multi-part original")
            } else if (!available(part)) {
                val split = part.rest.isNotEmpty()
                val reason = if (split) "Can’t download a split film" else "Download unavailable or already added"
                PlayerText("$label · $reason")
            } else {
                val row = Modifier.fillMaxWidth()
                WideRow({ choose(part, output) }, if (i == first) row.focusRequester(focus) else row) {
                    val beside = left != null && !touch()
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(if (beside) Modifier.weight(1f) else Modifier) {
                            val split = byCut && heading.isNotEmpty()
                            PlayerText(
                                if (split) heading.joinToString(" · ") else label,
                                style = PlayerTheme.type.label,
                            )
                            if (split && facts.isNotEmpty()) {
                                PlayerText(facts.joinToString(" · "), style = PlayerTheme.type.body)
                            }
                            if (left != null && !beside) PlayerText(left, style = PlayerTheme.type.body)
                            if (action == VersionAction.Download) {
                                val prefix = if (output == DownloadQuality.Original) "" else "Source: "
                                PlayerText(
                                    "$prefix${gigabytes(requireNotNull(part.size))}",
                                    style = PlayerTheme.type.body,
                                )
                            }
                        }
                        if (left != null && beside) PlayerText(left, style = PlayerTheme.type.body)
                    }
                }
            }
        }
        PlayerButton(
            ButtonAction("Back", close, cue = Cue.Back),
            if (first <
                0
            ) {
                Modifier.focusRequester(focus)
            } else {
                Modifier
            },
        )
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

private fun minutes(ms: Long) = "${ms / 60_000} min"

private fun Title.progress(): String =
    when {
        watched -> "Watched"
        offsetMs in 1 until durationMs -> "${offsetMs / 60_000} of ${minutes(durationMs)}"
        else -> minutes(durationMs)
    }

@Composable
private fun EpisodePicker(
    state: DetailsState.Ready,
    actions: Episodes,
    fallback: FocusRequester,
    belowEpisodes: FocusRequester,
    restoringExtra: Boolean,
) {
    if (!state.episodes.isNullOrEmpty() && Log.isLoggable("PlayerMonitor", Log.DEBUG)) {
        LaunchedEffect(state.season) { Log.d("PlayerMonitor", "season-ready ${state.season}") }
    }
    var focused by remember { mutableStateOf<Title?>(null) }
    var placed by remember { mutableStateOf(restoringExtra) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SeasonRow(state, actions, fallback = fallback)
        when (val episodes = state.episodes) {
            null -> {
                Loading()
            }

            emptyList<Title>() -> {
                PlayerText("No episodes")
            }

            else -> {
                val returning = episodes.indexOfFirst { it.id == actions.returnTo }.takeIf { it >= 0 }
                val target =
                    returning ?: episodes.indexOfFirst { it.id == state.upNext?.id }.coerceAtLeast(0)
                val requester = remember { FocusRequester() }
                val inView = remember { BringIntoViewRequester() }
                val row = rememberLazyListState(initialFirstVisibleItemIndex = target)
                PrefetchArtwork(row) { episodes.getOrNull(it)?.let(actions.still) }
                LazyRow(
                    state = row,
                    modifier = Modifier.fillMaxWidth().frostedEdges(row),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    // Room for the focus lift and glow, which would otherwise be clipped.
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                ) {
                    itemsIndexed(episodes, key = { _, episode -> episode.id }) { index, episode ->
                        // The next row may be entirely below the viewport, outside spatial focus search.
                        val card = Modifier.focusProperties { down = belowEpisodes }
                        EpisodeCard(
                            episode,
                            actions.still(episode),
                            { actions.open(episode) },
                            { actions.play(episode) },
                            { focused = episode },
                            focusModifier =
                                if (index == target) {
                                    card.bringIntoViewRequester(inView).focusRequester(requester)
                                } else {
                                    card
                                },
                        )
                    }
                }
                LaunchedEffect(target) {
                    if (!placed) {
                        if (row.layoutInfo.visibleItemsInfo.none { it.index == target }) row.scrollToItem(target)
                        // With an up-next episode, Play holds focus and the strip only scrolls to it.
                        placed = returning == null && state.upNext != null
                        if (!placed) {
                            // A screen reader isn't told about a card that takes focus below the screen's edge.
                            inView.bringIntoView()
                            placed = requester.requestAnnouncedFocus()
                        }
                    }
                }
                PlayerText(
                    focused?.takeIf { it in episodes }?.summary.orEmpty(),
                    Modifier.width(600.dp),
                    color = PlayerTheme.colors.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: Title,
    still: String?,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
) {
    // A name too long for two lines scrolls round while the card has focus.
    var tooLong by remember(episode.name) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val number = (episode.kind as? TitleKind.Episode)?.episode
    val name = listOfNotNull(number?.let { "$it." }, episode.name).joinToString(" ")
    val progress = episode.progress()
    Column(modifier.width(200.dp)) {
        MediaCard(
            onClick = onOpen,
            onLongClick = onPlay,
            modifier =
                focusModifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        focused = it.isFocused
                        if (it.isFocused) onFocus()
                    }.semantics { contentDescription = "$name, $progress" },
            aspectRatio = 16f / 9f,
        ) {
            Box(Modifier.fillMaxSize().background(PlayerTheme.colors.primaryContainer)) {
                EpisodeStill(still, number)
            }
        }
        // The card says both lines.
        val visual = Modifier.clearAndSetSemantics {}
        val style = PlayerTheme.type.label
        // It scrolls on one line, in the room of the two it had.
        val held = with(LocalDensity.current) { if (tooLong) style.lineHeight.toDp() * 2 else 0.dp }
        Box(visual.padding(top = 8.dp).heightIn(min = held)) {
            PlayerText(name, style = style, marquee = focused && tooLong, maxLines = 2, onOverflow = { tooLong = it })
        }
        PlayerText(
            progress,
            visual,
            style = PlayerTheme.type.caption,
            color = PlayerTheme.colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun Example(
    state: DetailsState,
    profile: DisplayProfile = DisplayProfile.Tv,
    info: Boolean = false,
    input: Input = Input.Remote,
    membership: Membership = Membership.Unlisted,
    preview: Title? = null,
) = PlayerTheme(profile, input = input) {
    DetailsScreen(state, {
    }, PlaybackQuality(), DownloadQuality.Original, { _, _ -> null }, { _, _, _ -> }, { _, _, _ -> }, {
        "1080p SDR on this screen"
    }, info, {}, serverId = "preview", watchlist = membership.action {}, onTogether = {}, preview = preview, rows = {
        Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
            CastAndCrew(exampleCredits, null, { null }) {}
            MoreRows(sampleExtras, sampleRelated, { null }, { null }, {}, {})
        }
    }) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(Brush.verticalGradient(listOf(Color(0xff22394d), Color(0xffca937c))))
            drawCircle(
                Color(0xffffd8b0),
                w * 0.045f,
                androidx.compose.ui.geometry
                    .Offset(w * 0.77f, h * 0.31f),
            )
            val ridge =
                androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, h * 0.8f)
                    lineTo(w * 0.38f, h * 0.31f)
                    lineTo(w * 0.57f, h * 0.69f)
                    lineTo(w * 0.9f, h * 0.4f)
                    lineTo(w, h * 0.59f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
            drawPath(ridge, Color(0xff374852))
        }
    }
}

private val example =
    DetailsState.Ready(
        TitleDetails(
            Title(
                "sample",
                "Southern Passage",
                6240000,
                385000,
                kind = TitleKind.Movie(2024),
                summary = "Two climbers cross the pass before winter closes the last road home.",
            ),
            listOf(
                MediaVersion(
                    1,
                    "mkv",
                    listOf(
                        MediaPart(
                            "1",
                            "",
                            24_000_000_000,
                            listOf(
                                Track.Video(
                                    1,
                                    null,
                                    null,
                                    "hevc",
                                    VideoFormat(3840, 1608, 10, DynamicRange.DolbyVision(5)),
                                ),
                                Track.Audio(2, null, null, AudioFormat("truehd", 8, true)),
                            ),
                        ),
                    ),
                    library = "Films UHD",
                ),
                MediaVersion(
                    2,
                    "mkv",
                    listOf(
                        MediaPart(
                            "2",
                            "",
                            2_000_000_000,
                            listOf(
                                Track.Video(3, null, null, "h264", VideoFormat(1920, 1080, 8, DynamicRange.Sdr)),
                                Track.Audio(4, null, null, AudioFormat("aac", 2, false)),
                            ),
                        ),
                    ),
                    library = "Films HD",
                ),
            ),
        ),
    )

/** [example] with the facts only the touch page shows. */
private val movieExample =
    example.copy(
        details =
            example.details.copy(
                title =
                    example.details.title.copy(
                        kind = TitleKind.Movie(2024),
                        summary =
                            "Two climbers cross the pass before winter closes the last road home. With one rope, a " +
                                "borrowed map and a promise made to a dying guide, they push into the storm that has " +
                                "already turned back three expeditions, and learn what each of them left behind.",
                    ),
                genres = listOf("Drama", "Adventure"),
                contentRating = "M",
                studios = listOf("Northlight Pictures"),
                ratings =
                    listOf(
                        TitleRating("imdb", 7.8),
                        TitleRating("rottentomatoes", 9.1),
                        TitleRating("rottentomatoes", 8.5, audience = true),
                        TitleRating("themoviedb", 7.3),
                    ),
            ),
    )

private fun episode(
    number: Int,
    name: String,
    watched: Boolean = false,
    offset: Long = 0,
) = Title(
    "e$number",
    name,
    2_820_000,
    offset,
    TitleKind.Episode("Harbour Lights", 2, number, showId = "show", showTitleId = "show"),
    summary = "The harbourmaster finds a ledger that should have gone down with the ferry.",
    watched = watched,
)

private val showExample =
    DetailsState.Ready(
        TitleDetails(
            Title(
                "show",
                "Harbour Lights",
                0,
                0,
                TitleKind.Show(2021),
                summary =
                    "A small coastal town keeps its secrets until a ferry goes missing in calm water. Each season " +
                        "follows the harbourmaster as the town's oldest families close ranks around what they know.",
            ),
            emptyList(),
            genres = listOf("Mystery", "Drama"),
            contentRating = "MA15+",
            studios = listOf("Tidewater"),
            ratings = listOf(TitleRating("Audience", 8.4)),
        ),
        seasons = (1..3).map { Title("s$it", "Season $it", 0, 0, TitleKind.Season("Harbour Lights", it, "show")) },
        season = 1,
        episodes =
            listOf(
                episode(1, "Slack Water", watched = true),
                episode(2, "The Ledger", offset = 1_200_000),
                episode(3, "Lanterns"),
                episode(4, "Low Tide"),
                episode(5, "Breakwater"),
            ),
    )

private val episodeExample =
    movieExample.copy(
        details =
            movieExample.details.copy(
                title = episode(2, "The Ledger", offset = 1_200_000),
                year = 2023,
                genres = emptyList(),
            ),
    )

private class SeriesProfiles : PreviewParameterProvider<DisplayProfile> {
    override val values = DisplayProfile.entries.asSequence()
}

@Preview(widthDp = 640, heightDp = 420)
@Composable
private fun SeriesActionsPreview(
    @PreviewParameter(SeriesProfiles::class) profile: DisplayProfile,
) = DialogPreview(profile = profile) {
    MoreActions(
        "Harbour Lights",
        listOf(
            ButtonAction("Mark watched", {
            }),
            ButtonAction("Refresh title", {}),
        ),
        SeriesAudio.FollowPlayback,
        {},
    ) {}
}

@Preview(widthDp = 540, heightDp = 480)
@Composable
private fun SeriesLanguagePreview(
    @PreviewParameter(SeriesProfiles::class) profile: DisplayProfile,
) = DialogPreview(profile = profile) {
    SeriesLanguageMenu(SeriesAudio.Original) {}
}

@Preview(widthDp = 360, heightDp = 460, fontScale = 1.6f)
@Composable
private fun SeriesPhonePreview() =
    DialogPreview(input = Input.Touch) {
        MoreActions("Harbour Lights", listOf(ButtonAction("Refresh title", {})), SeriesAudio.Language("ja"), {}) {}
    }

@Preview(widthDp = 560, heightDp = 280)
@Composable
private fun VersionsPreview() =
    DialogPreview {
        VersionChoices(example.details, example.details.onlyPart, VersionAction.Play, { _, _ -> null }, {
        }, DownloadQuality.Original, null) { _, _ -> }
    }

/** Two cuts of a film, the first stopped partway. */
private fun cutsExample(
    editions: List<String?>,
    minutes: List<Int> = listOf(235, 179),
    files: Int = 1,
    offsetMs: Long = 4_324_000,
): TitleDetails {
    val titles =
        editions.indices.map { i ->
            example.details.title.copy(
                id = "cut$i",
                durationMs = minutes[i] * 60_000L,
                offsetMs = if (i == 0) offsetMs else 0,
                lastViewedAtMs = offsetMs.takeIf { i == 0 && it > 0 },
            )
        }
    val versions =
        titles.flatMapIndexed { i, title ->
            example.details.versions.let { if (files == 2) it else listOf(it[i % 2]) }.map { version ->
                val part = version.parts.single()
                val copy =
                    part.copy(
                        id = "$i-${part.id}",
                        titleId = title.id,
                        edition = editions[i],
                        durationMs = title.durationMs,
                    )
                version.copy(library = "Films", parts = listOf(copy))
            }
        }
    return example.details.copy(title = titles.mergedTitle { it }, copies = titles, versions = versions)
}

@Composable
private fun CutChoices(
    details: TitleDetails,
    action: VersionAction = VersionAction.Play,
) = VersionChoices(details, PlaybackQuality().preferred(details), action, { _, _ -> null }, {
}, DownloadQuality.Original, null) { _, _ -> }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CutsPreview() = DialogPreview { CutChoices(cutsExample(listOf("Extended Edition", "Theatrical"))) }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CutFilesPreview() = DialogPreview { CutChoices(cutsExample(listOf("Extended Edition", null), files = 2)) }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CutsNewPreview() =
    DialogPreview { CutChoices(cutsExample(listOf(null, "Extended Cut"), listOf(160, 174), offsetMs = 0)) }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SameCutPreview() = DialogPreview { CutChoices(cutsExample(listOf(null, "IMAX"), listOf(181, 181))) }

@Preview(widthDp = 360, heightDp = 420)
@Composable
private fun CutsPhonePreview() =
    DialogPreview(input = Input.Touch) { CutChoices(cutsExample(listOf("Extended Edition", "Theatrical"))) }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CutsDownloadPreview() =
    DialogPreview {
        CutChoices(cutsExample(listOf("Extended Edition", "Theatrical")), VersionAction.Download)
    }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsCuts() =
    Example(DetailsState.Ready(cutsExample(listOf("Extended Edition", "Theatrical"), offsetMs = 0)))

@Preview(widthDp = 480, heightDp = 380)
@Composable
private fun DownloadPreview() =
    DialogPreview {
        VersionChoices(example.details, example.details.onlyPart, VersionAction.Download, { _, _ -> null }, {
        }, DownloadQuality.HD, null) { _, _ -> }
    }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsTv() = Example(movieExample)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsInfo() = Example(movieExample, info = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsShowInfo() = Example(showExample, info = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsProjector() = Example(movieExample, DisplayProfile.Projector)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsGlasses() = Example(movieExample, DisplayProfile.Glasses)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsLoading() = Example(DetailsState.Loading)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsOpening() = Example(DetailsState.Loading, preview = movieExample.details.title)

@Preview(device = "id:pixel_9")
@Composable
private fun DetailsOpeningPhone() =
    Example(DetailsState.Loading, input = Input.Touch, preview = showExample.details.title)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsError() = Example(DetailsState.Failed)

@Preview(widthDp = 960, heightDp = 1500)
@Composable
private fun DetailsTvWholePage() = Example(example)

@Preview(widthDp = 412, heightDp = 2400)
@Composable
private fun DetailsPhoneWholePage() = Example(movieExample, input = Input.Touch)

@Preview(device = "id:pixel_9")
@Composable
private fun DetailsPhone() = Example(movieExample, input = Input.Touch)

@Preview(widthDp = 410, heightDp = 920)
@Composable
private fun DetailsFoldFolded() = Example(movieExample, input = Input.Touch)

@Preview(device = "id:pixel_9_pro_fold")
@Composable
private fun DetailsFoldOpen() = Example(movieExample, input = Input.Touch)

@Preview(device = "id:pixel_9")
@Composable
private fun DetailsShowPhone() = Example(showExample, input = Input.Touch, membership = Membership.Listed)

@Preview(widthDp = 320, heightDp = 640, fontScale = 2f)
@Preview(widthDp = 411, heightDp = 480)
@Composable
private fun SeasonMenuPhone() =
    DialogPreview(input = Input.Touch) {
        SeasonActions("Harbour Lights", showExample.seasons[1], Episodes()) {}
    }

private val tenSeasons =
    (1..10).map { Title("s$it", "Season $it", 0, 0, TitleKind.Season("Harbour Lights", it, "show")) }

@Preview(widthDp = 320, heightDp = 300)
@Preview(widthDp = 320, heightDp = 300, fontScale = 2f)
@Composable
private fun SeasonControlsPhone() =
    PlayerTheme(input = Input.Touch) {
        PlayerBackground {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                TouchSeasons(showExample, Episodes())
                TouchSeasons(showExample.copy(seasons = tenSeasons, season = 9), Episodes())
                TouchSeasons(showExample.copy(seasons = showExample.seasons.take(1), season = 0), Episodes())
                TouchSeasons(showExample, Episodes(mark = null, save = null))
            }
        }
    }

@Preview(device = "id:pixel_9")
@Composable
private fun DetailsTenSeasonsPhone() =
    Example(showExample.copy(seasons = tenSeasons), input = Input.Touch, membership = Membership.Listed)

@Preview(device = "id:tv_1080p")
@Composable
private fun WatchlistPending() = Example(movieExample, membership = Membership.Pending)

@Preview(device = "id:tv_1080p")
@Composable
private fun WatchlistRetry() = Example(movieExample, membership = Membership.Failed)

private val exampleShow =
    DetailsState.Ready(
        TitleDetails(
            Title(
                "show",
                "Harbour Lights",
                0,
                0,
                TitleKind.Show(2019),
                summary = "A lighthouse keeper's family keeps the coast's last working light running.",
            ),
            emptyList(),
        ),
        seasons = (1..3).map { Title("s$it", "Season $it", 0, 0, TitleKind.Season("Harbour Lights", it, "show")) },
        episodes =
            (1..5).map {
                Title("e$it", "Episode $it", 2_520_000, 0, TitleKind.Episode("Harbour Lights", 1, it, "show"))
            },
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsShow() = Example(exampleShow)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsEpisodeTv() = Example(episodeExample)

private val exampleUpNext =
    exampleShow.copy(
        upNext = Title("e4", "Episode 4", 2_520_000, 1_140_000, TitleKind.Episode("Harbour Lights", 1, 4, "show")),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsShowUpNext() = Example(exampleUpNext)

@Preview(device = "id:pixel_9")
@Composable
private fun DetailsShowUpNextPhone() = Example(exampleUpNext, input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DetailsOneSeason() = Example(exampleShow.copy(seasons = exampleShow.seasons.take(1)))

@Preview(device = "id:pixel_9_pro_fold")
@Composable
private fun DetailsShowFoldOpen() = Example(showExample, input = Input.Touch)

@Preview(widthDp = 410, heightDp = 920)
@Composable
private fun DetailsEpisodeFoldFolded() = Example(episodeExample, input = Input.Touch)

@Preview(device = "id:pixel_9_pro_fold")
@Composable
private fun DetailsEpisodeFoldOpen() = Example(episodeExample, input = Input.Touch)

/** The still behind the title block. */
internal val Title.heroArt get() = backdrop ?: still ?: poster
