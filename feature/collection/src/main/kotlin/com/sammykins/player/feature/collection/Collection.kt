package com.sammykins.player.feature.collection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogBackdrop
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.DetailShell
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterTheme
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.rememberPosterSeed
import com.sammykins.player.core.designsystem.touch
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

private class CollectionModel(
    private val server: PlexServer,
    private val id: String,
) : ViewModel() {
    private val mutableState = MutableStateFlow<CollectionState>(CollectionState.Loading)
    val state = mutableState.asStateFlow()

    /** The card or action that opened the next page. */
    var returnTo: CollectionFocus? = null

    /** Titles still to play after the one playing now, in order. */
    private var queue = emptyList<Title>()
    private var loading: Job? = null

    /** Loads the group, and reloads it on return so watched state is current without clearing the screen. */
    fun load() {
        loading?.cancel()
        loading =
            viewModelScope.launch {
                val group = withContext(Dispatchers.IO) { runCatching { server.group(id) } }.getOrNull()
                val shown = mutableState.value
                mutableState.value =
                    when {
                        group != null -> {
                            CollectionState.Ready(
                                group,
                                (shown as? CollectionState.Ready)?.starting == true,
                            )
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
     * Play starts at the first title not yet watched and resumes it, then plays the rest in order.
     * Shuffle plays every title from the start in a random order.
     */
    fun play(
        shuffle: Boolean,
        quality: PlaybackQuality,
        onPlay: (titleId: String, partId: String, startMs: Long, details: TitleDetails) -> Unit,
    ) {
        val ready = mutableState.value as? CollectionState.Ready ?: return
        if (ready.starting) return
        val playable = ready.group.playable
        queue =
            if (shuffle) {
                playable.shuffled()
            } else {
                playable.drop(playable.indexOfFirst { !it.watched }.coerceAtLeast(0))
            }
        next(quality, resume = !shuffle) { id, part, ms, details ->
            returnTo = CollectionFocus.Playback(shuffle)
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
            var start: Start? = null
            // A title with no single-file original is skipped, as are ones that fail to load.
            while (start == null && queue.isNotEmpty()) {
                val title = queue.first()
                queue = queue.drop(1)
                start =
                    withContext(Dispatchers.IO) {
                        try {
                            val details = server.resolveTitle(title.id, title.guid)
                            val part = quality.preferred(details.versions) ?: return@withContext null
                            val found = details.title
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
    modifier: Modifier = Modifier,
) {
    val model = viewModel(key = "collection:$groupId") { CollectionModel(server, groupId) }
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.load() }
    val play by rememberUpdatedState(onPlay)
    val advanced by rememberUpdatedState(onAdvance)
    LaunchedEffect(advance) {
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
        modifier = modifier,
        onPlay = { shuffle -> model.play(shuffle, quality, play) },
        artwork = { art, width, height -> server.artworkUrl(art, width, height).toString() },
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
    onPlay: (shuffle: Boolean) -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    onOpen: (Title) -> Unit,
    modifier: Modifier = Modifier,
) {
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    PosterTheme(rememberPosterSeed(image)) {
        PlayerBackground(modifier) {
            when (state) {
                CollectionState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading() }
                }

                CollectionState.Error -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CatalogMessage("Can’t load this from Plex.", retry = onRetry)
                    }
                }

                is CollectionState.Ready -> {
                    val group = state.group
                    var focused by remember { mutableStateOf<Title?>(null) }
                    val grid: @Composable () -> Unit = {
                        Ready(state, restore, onPlay, artwork, onOpen, onFocus = { title, bitmap ->
                            focused = title
                            if (bitmap != null) image = bitmap
                        })
                    }
                    if (touch()) {
                        // Touch DetailShell scrolls its content; the grid needs a bounded viewport instead.
                        Box(Modifier.fillMaxSize().catalogInsets()) { grid() }
                    } else {
                        val art =
                            (focused ?: group.title).backdrop
                                ?: group.title.backdrop
                                ?: group.items.firstNotNullOfOrNull { it.backdrop }
                        DetailShell(artwork = { CatalogBackdrop(art?.let { artwork(it, 1280, 720) }) }, content = grid)
                    }
                }
            }
        }
    }
}

@Composable
private fun Ready(
    state: CollectionState.Ready,
    restore: CollectionFocus?,
    onPlay: (shuffle: Boolean) -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    onOpen: (Title) -> Unit,
    onFocus: (Title?, ImageBitmap?) -> Unit,
) {
    val group = state.group
    val items = group.items
    val restoreId = (restore as? CollectionFocus.Card)?.id
    val restoreIndex = items.indexOfFirst { it.id == restoreId }
    val actionIndex = if ((restore as? CollectionFocus.Playback)?.shuffle == true && group.playable.size > 1) 1 else 0
    // The header is the grid's first item, so posters scroll it away like Library's grid.
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = if (restoreIndex >= 0) restoreIndex + 1 else 0)
    val actions = remember { FocusRequester() }
    val previous = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            state = grid,
            modifier = Modifier.fillMaxSize().frostedEdges(grid, vertical = true),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier
                        .padding(top = 24.dp, bottom = 4.dp)
                        .onFocusChanged { if (it.hasFocus) onFocus(null, null) },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PlayerText(group.title.name, style = PlayerTheme.type.hero, maxLines = 2)
                    PlayerText(group.meta(), color = PlayerTheme.colors.onSurfaceVariant, maxLines = 1)
                    group.title.summary?.let { PlayerText(it, Modifier.widthIn(max = 520.dp), maxLines = 3) }
                    if (group.playable.isNotEmpty()) {
                        val resume =
                            group.playable.any { it.watched || it.offsetMs > 0 } && !group.playable.all { it.watched }
                        ButtonGroup(
                            buildList {
                                val play = if (resume) "Resume" else "Play"
                                add(ButtonAction(play, { onPlay(false) }, PlayerIcons.Play, true))
                                if (group.playable.size > 1) {
                                    add(ButtonAction("Shuffle", { onPlay(true) }, PlayerIcons.Shuffle))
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
                    val playlist = group.title.kind is TitleKind.Playlist
                    CatalogMessage(if (playlist) "This playlist is empty." else "This collection is empty.")
                }
            }
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
                val requester =
                    when {
                        index == restoreIndex -> previous
                        index == 0 && group.playable.isEmpty() && restoreIndex < 0 -> first
                        else -> null
                    }
                CatalogPoster(
                    title = item.name,
                    subtitle = item.subtitle(),
                    url = item.poster?.let { artwork(it, 288, 432) },
                    onClick = { onOpen(item) },
                    focusModifier =
                        (requester?.let { Modifier.focusRequester(it) } ?: Modifier).onFocusChanged {
                            if (it.isFocused) onFocus(item, bitmap)
                        },
                    onImage = { bitmap = it },
                )
                if (requester != null) LaunchedEffect(Unit) { if (!placed) placed = requester.requestFocus() }
            }
        }
    }
}
