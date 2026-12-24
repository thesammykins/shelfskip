package com.sammykins.player.feature.collection

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.posterWidth
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.group
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleGroup
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
internal sealed interface CollectionState {
    data object Loading : CollectionState

    data object Error : CollectionState

    data class Ready(
        val group: TitleGroup,
        /** Play or Shuffle is resolving the first title's file. */
        val starting: Boolean = false,
    ) : CollectionState
}

/** Where a queued title starts: its file and position. */
private data class Start(
    val titleId: String,
    val partId: String,
    val startMs: Long,
    val details: TitleDetails,
)

internal sealed interface CollectionFocus {
    data class Card(
        val id: String,
    ) : CollectionFocus

    data class Playback(
        val shuffle: Boolean,
    ) : CollectionFocus
}

internal class CollectionModel(
    private val read: () -> TitleGroup,
    private val resolve: (Title) -> TitleDetails,
) : ViewModel() {
    constructor(server: Jellyfin, id: String) : this(
        { server.group(id) },
        { title -> server.details(title.id).also { check(it.title.id == title.id && it.title.kind == title.kind) } },
    )

    private val mutableState = MutableStateFlow<CollectionState>(CollectionState.Loading)
    val state = mutableState.asStateFlow()

    /** The card or action that opened the next page. */
    var returnTo: CollectionFocus? = null

    /** Titles still to play after the one playing now, in order. */
    var queue = emptyList<Title>()
        private set
    private var loading: Job? = null

    /** Loads the group, and reloads it on return so watched state is current without clearing the screen. */
    fun load() {
        loading?.cancel()
        loading =
            viewModelScope.launch {
                val response = withContext(Dispatchers.IO) { runCatching(read) }
                val group = response.getOrNull()
                val shown = mutableState.value
                mutableState.value =
                    when {
                        group != null -> {
                            if (queue.isNotEmpty()) {
                                val visible = group.playable.mapTo(mutableSetOf()) { it.id }
                                queue = queue.filter { it.id in visible }
                            }
                            CollectionState.Ready(
                                group,
                                (shown as? CollectionState.Ready)?.starting == true,
                            )
                        }

                        response.exceptionOrNull() is JellyfinError -> {
                            queue = emptyList()
                            CollectionState.Error
                        }

                        shown is CollectionState.Ready -> {
                            shown
                        }

                        else -> {
                            CollectionState.Error
                        }
                    }
            }
    }

    /**
     * Play starts at the selected row or the first unwatched title, then plays the rest in order.
     * Shuffle plays every title from the start in a random order.
     */
    fun play(
        start: CollectionFocus,
        quality: PlaybackQuality,
        onPlay: (titleId: String, partId: String, startMs: Long, details: TitleDetails) -> Unit,
    ) {
        val ready = mutableState.value as? CollectionState.Ready ?: return
        if (ready.starting) return
        val playable = ready.group.playable
        queue =
            when (start) {
                is CollectionFocus.Card -> {
                    playable.dropWhile { it.id != start.id }
                }

                is CollectionFocus.Playback -> {
                    if (start.shuffle) {
                        playable.shuffled()
                    } else {
                        playable.drop(playable.indexOfFirst { !it.watched }.coerceAtLeast(0))
                    }
                }
            }
        next(quality, resume = start != CollectionFocus.Playback(true)) { id, part, ms, details ->
            returnTo = start
            onPlay(id, part, ms, details)
        }
    }

    /** Plays the next queued title, after the one before it finished. Does nothing at the end of the queue. */
    fun advance(
        quality: PlaybackQuality,
        onPlay: (titleId: String, partId: String, startMs: Long, details: TitleDetails) -> Unit,
    ) = next(quality, resume = true, onPlay)

    private fun next(
        quality: PlaybackQuality,
        resume: Boolean,
        onPlay: (titleId: String, partId: String, startMs: Long, details: TitleDetails) -> Unit,
    ) {
        val ready = mutableState.value as? CollectionState.Ready ?: return
        if (ready.starting || queue.isEmpty()) return
        mutableState.value = ready.copy(starting = true)
        viewModelScope.launch {
            // The viewer may have lost access since playback started. Reserve this start before waiting.
            while (loading?.isActive == true) loading?.join()
            var start: Start? = null
            // A title with no single-file original is skipped, as are ones that fail to load.
            while (start == null && queue.isNotEmpty()) {
                val title = queue.first()
                queue = queue.drop(1)
                start =
                    withContext(Dispatchers.IO) {
                        try {
                            val details = resolve(title)
                            // A playlist names the file to play. A collection's card stands for every cut.
                            val listed = details.cut(title.id)
                            val playlist = ready.group.title.kind is TitleKind.Playlist
                            val cut = if (playlist || !resume) listed else details.resumed ?: listed
                            val part = quality.preferred(cut.versions) ?: return@withContext null
                            val found = cut.title
                            val partway = !found.watched && found.offsetMs in 1 until found.durationMs
                            val resumeAt =
                                if (resume && partway) {
                                    found.offsetMs
                                } else {
                                    0L
                                }
                            Start(part.titleId ?: found.id, part.id, resumeAt, details)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
            }
            (mutableState.value as? CollectionState.Ready)?.let { mutableState.value = it.copy(starting = false) }
            start?.let { onPlay(it.titleId, it.partId, it.startMs, it.details) }
        }
    }
}

/**
 * A collection or video playlist: its titles as posters, with Play and Shuffle when it holds movies or
 * episodes. [onPlay] opens the player on a title; when that title ends, `app` returns here with
 * [advance] set and the next one plays.
 */
@Composable
fun CollectionRoute(
    server: PlexServer,
    groupId: String,
    quality: PlaybackQuality,
    onOpen: (Destination) -> Unit,
    onPlay: (titleId: String, partId: String, startMs: Long, details: TitleDetails) -> Unit,
    advance: Boolean,
    onAdvance: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPartyPlay: ((TitleDetails, String, List<Title>) -> Unit)? = null,
) {
    val model =
        viewModel(key = "collection:${server.storageId}:$groupId") {
            CollectionModel({ server.group(groupId) }, { server.resolveTitle(it.id, it.guid) })
        }
    GroupContent(
        model,
        quality,
        onOpen,
        advance,
        onAdvance,
        onBack,
        artwork = { art, w, h -> server.artworkUrl(art, w, h).toString() },
        onPlay = { id, part, ms, details ->
            if (onPartyPlay != null) onPartyPlay(details, part, model.queue) else onPlay(id, part, ms, details)
        },
        modifier = modifier,
    )
}

@Composable
fun JellyfinCollection(
    server: Jellyfin,
    groupId: String,
    quality: PlaybackQuality,
    onOpen: (Destination) -> Unit,
    advance: Boolean,
    onAdvance: () -> Unit,
    playbackRevision: Int,
    onBack: () -> Unit,
    onPlay: (String, String, Long) -> Unit,
) {
    val model = viewModel(key = "collection:${server.storageId}:$groupId") { CollectionModel(server, groupId) }
    GroupContent(
        model,
        quality,
        onOpen,
        advance,
        onAdvance,
        onBack,
        artwork = { art, w, h -> server.artworkUrl(art, w, h).toString() },
        onPlay = { id, part, ms, _ -> onPlay(id, part, ms) },
        playbackRevision = playbackRevision,
    )
}

@Composable
private fun GroupContent(
    model: CollectionModel,
    quality: PlaybackQuality,
    onOpen: (Destination) -> Unit,
    advance: Boolean,
    onAdvance: () -> Unit,
    onBack: () -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    onPlay: (String, String, Long, TitleDetails) -> Unit,
    modifier: Modifier = Modifier,
    playbackRevision: Int = 0,
) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model, playbackRevision) { model.load() }
    val play by rememberUpdatedState(onPlay)
    val advanced by rememberUpdatedState(onAdvance)
    LaunchedEffect(model, advance) {
        if (advance) {
            advanced()
            model.advance(quality, play)
        }
    }
    val restore = remember { model.returnTo }
    CollectionScreen(
        state = state,
        restore = restore,
        onRetry = model::load,
        onBack = onBack,
        modifier = modifier,
        onPlay = { model.play(it, quality, play) },
        artwork = artwork,
        onOpen = { title ->
            title.destination?.let {
                model.returnTo = CollectionFocus.Card(title.id)
                onOpen(it)
            }
        },
    )
}

private fun count(
    n: Int,
    one: String,
    many: String,
) = "$n ${if (n == 1) one else many}"

/** What the cards hold: films, shows, seasons or episodes when they are all one kind, else titles. */
private fun TitleGroup.meta(): String {
    val kinds = items.map { it.kind::class }.toSet()
    val noun =
        when (kinds.singleOrNull()) {
            TitleKind.Movie::class -> "film" to "films"
            TitleKind.Show::class -> "show" to "shows"
            TitleKind.Season::class -> "season" to "seasons"
            TitleKind.Episode::class -> "episode" to "episodes"
            else -> "title" to "titles"
        }
    val total = playable.sumOf { it.durationMs } / 60_000
    val time =
        if (total >= 60) {
            "${total / 60} h ${total % 60} min"
        } else if (total > 0) {
            "$total min"
        } else {
            null
        }
    return listOfNotNull(count(items.size, noun.first, noun.second), time).joinToString(" · ")
}

private fun Title.subtitle(): String? =
    when (val kind = kind) {
        is TitleKind.Movie -> {
            kind.year?.toString()
        }

        is TitleKind.Show -> {
            kind.year?.toString()
        }

        is TitleKind.Season -> {
            kind.show.takeIf(String::isNotBlank)
        }

        is TitleKind.Episode -> {
            listOfNotNull(
                kind.show.takeIf(String::isNotBlank),
                if (kind.season != null && kind.episode != null) "S${kind.season} E${kind.episode}" else null,
            ).joinToString(" · ").ifBlank { null }
        }

        else -> {
            null
        }
    }

@Composable
internal fun CollectionScreen(
    state: CollectionState,
    restore: CollectionFocus?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onPlay: (CollectionFocus) -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    onOpen: (Title) -> Unit,
    modifier: Modifier = Modifier,
) {
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    CatalogTheme(image) {
        PlayerBackground(modifier) {
            when (state) {
                CollectionState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading() }
                }

                CollectionState.Error -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CatalogMessage("Can’t load this collection or playlist.", retry = onRetry)
                    }
                }

                is CollectionState.Ready -> {
                    Ready(state, restore, onBack, onPlay, artwork, onOpen) { image = it }
                }
            }
            if (state !is CollectionState.Ready) FloatingBack(true, onBack, Modifier.catalogInsets())
        }
    }
}

@Composable
private fun Ready(
    state: CollectionState.Ready,
    restore: CollectionFocus?,
    onBack: () -> Unit,
    onPlay: (CollectionFocus) -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    onOpen: (Title) -> Unit,
    onPoster: (ImageBitmap?) -> Unit,
) {
    val group = state.group
    val items = group.items
    val playlist = group.title.kind is TitleKind.Playlist
    val playable = remember(group) { group.playable }
    val next = playable.firstOrNull { !it.watched }
    val restoreId = (restore as? CollectionFocus.Card)?.id
    val restoreIndex = items.indexOfFirst { it.id == restoreId }
    var selected by remember { mutableStateOf(restoreIndex.coerceAtLeast(0)) }
    val actionIndex = if ((restore as? CollectionFocus.Playback)?.shuffle == true && playable.size > 1) 1 else 0
    // The header is the grid's first item, so posters scroll it away like Library's grid.
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = if (restoreIndex >= 0) restoreIndex + 1 else 0)
    val poster = { title: Title -> title.poster?.let { artwork(it, 288, 432) } }
    PrefetchArtwork(grid) { items.getOrNull(it - 1)?.let(poster) }
    val actions = remember { FocusRequester() }
    val previous = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().catalogInsets()) {
        LazyVerticalGrid(
            columns = if (playlist) GridCells.Fixed(1) else GridCells.Adaptive(posterWidth),
            state = grid,
            modifier = Modifier.fillMaxSize().frostedEdges(grid, vertical = true),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(if (playlist) 6.dp else 20.dp),
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    // Room for Back, which floats over the grid on a touch screen.
                    Modifier.padding(top = if (touch()) 52.dp else 0.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PlayerText(group.title.name, style = PlayerTheme.type.hero, maxLines = 2)
                    PlayerText(group.meta(), color = PlayerTheme.colors.onSurfaceVariant, maxLines = 1)
                    group.title.summary?.let { PlayerText(it, Modifier.widthIn(max = 520.dp), maxLines = 3) }
                    if (playable.isNotEmpty()) {
                        val resume = next != null && playable.any { it.watched || it.offsetMs > 0 }
                        ButtonGroup(
                            buildList {
                                val play = if (resume) "Resume ${next.name}" else "Play"
                                val start = { onPlay(CollectionFocus.Playback(false)) }
                                add(ButtonAction(play, start, PlayerIcons.Play, true))
                                if (playable.size > 1) {
                                    val shuffle = { onPlay(CollectionFocus.Playback(true)) }
                                    add(ButtonAction("Shuffle", shuffle, PlayerIcons.Shuffle))
                                }
                            },
                            actionModifier = { index ->
                                if (index == actionIndex) Modifier.focusRequester(actions) else Modifier
                            },
                        )
                        if (state.starting) Loading()
                        if (restoreIndex < 0) LaunchedEffect(Unit) { if (!placed) placed = actions.requestFocus() }
                    }
                }
            }
            if (items.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    CatalogMessage(if (playlist) "This playlist is empty." else "This collection is empty.")
                }
            }
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
                val requester =
                    when {
                        index == restoreIndex -> previous
                        index == 0 && playable.isEmpty() && restoreIndex < 0 -> first
                        else -> null
                    }
                val focus =
                    (requester?.let { Modifier.focusRequester(it) } ?: Modifier).onFocusChanged {
                        if (it.isFocused) {
                            selected = index
                            onPoster(bitmap)
                        }
                    }
                val url = remember(item.poster, poster) { poster(item) }
                val receive = { art: ImageBitmap ->
                    bitmap = art
                    if (index == selected) onPoster(art)
                }
                if (playlist) {
                    val open = { onOpen(item) }
                    val canPlay = item.kind is TitleKind.Movie || item.kind is TitleKind.Episode
                    val play = { onPlay(CollectionFocus.Card(item.id)) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WideRow(
                            if (canPlay) play else open,
                            Modifier.weight(1f).then(focus),
                            verticalPadding = 8.dp,
                            cue = if (canPlay) Cue.Tap else Cue.Open,
                        ) {
                            QueueEntry(index + 1, item, url, receive)
                        }
                        if (canPlay) {
                            ToolbarButton(PlayerIcons.Info, null, open, contentDescription = "${item.name} details")
                        }
                    }
                } else {
                    CatalogPoster(
                        item.name,
                        item.subtitle(),
                        url,
                        { onOpen(item) },
                        focusModifier = focus,
                        onImage = receive,
                    )
                }
                if (requester != null) LaunchedEffect(Unit) { if (!placed) placed = requester.requestFocus() }
            }
        }
        // Out of the way while the viewer reads down the list, back as soon as they turn round.
        val visible by remember(grid) {
            derivedStateOf { !grid.canScrollBackward || !grid.lastScrolledForward }
        }
        FloatingBack(visible, onBack)
    }
}

/** A TV remote has its own Back button. With TalkBack on this one stays, because it can't reach a hidden button. */
@Composable
private fun FloatingBack(
    visible: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!touch()) return
    val context = LocalContext.current
    val explored =
        remember(context) {
            context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled ==
                true
        }
    AnimatedVisibility(
        visible || explored,
        modifier,
        enter = fadeIn(PlayerTheme.effects()),
        exit = fadeOut(PlayerTheme.effects()),
    ) {
        PlayerButton(ButtonAction("Back", onBack, PlayerIcons.Back, iconOnly = true, cue = Cue.Back))
    }
}

@Composable
private fun QueueEntry(
    number: Int,
    title: Title,
    url: String?,
    receive: (ImageBitmap) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (touch()) 8.dp else 16.dp),
    ) {
        PlayerText("$number", style = PlayerTheme.type.label)
        if (url != null) {
            Box(Modifier.size(42.dp, 63.dp).clip(RoundedCornerShape(8.dp))) { CatalogThumbnail(url, receive) }
        }
        Column(Modifier.weight(1f)) {
            PlayerText(title.name, style = PlayerTheme.type.title, maxLines = 2)
            val duration =
                when {
                    title.offsetMs in 1 until title.durationMs -> {
                        "${time(title.durationMs - title.offsetMs + 999)} left"
                    }

                    title.durationMs > 0 -> {
                        time(title.durationMs)
                    }

                    else -> {
                        null
                    }
                }
            val meta = listOfNotNull(title.subtitle(), duration).joinToString(" · ")
            if (meta.isNotEmpty()) PlayerText(meta, style = PlayerTheme.type.label)
        }
        if (title.kind is TitleKind.Movie || title.kind is TitleKind.Episode) {
            PlayerIcon(PlayerIcons.Play, "Play")
        }
    }
}
