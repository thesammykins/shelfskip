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
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.CatalogStatus
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.EpisodesLeft
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterProgress
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.SaveDialog
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.bleed
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.posterWidth
import com.sammykins.player.core.designsystem.showsBack
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.SaveList
import com.sammykins.player.core.downloads.SaveSource
import com.sammykins.player.core.downloads.TitleSaver
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.group
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.GroupEdit
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.QueueStart
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleGroup
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.model.duration
import com.sammykins.player.model.start
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

internal sealed interface EditState {
    data object Loading : EditState

    data object Failed : EditState

    /** [edit] already has the viewer's changes. [refused] says the server didn't take the last one. */
    data class Ready(
        val edit: GroupEdit,
        val refused: Boolean = false,
    ) : EditState
}

/** The player finished a queued title, or the viewer picked [titleId] from those after it. */
class NextInQueue(
    val titleId: String?,
)

/** The titles Play would play, each with the file it would open. */
private fun TitleGroup.toSave(quality: PlaybackQuality): SaveList {
    val exact = title.kind is TitleKind.Playlist
    return SaveList(title.name, playable.noun(), episodes = false, { playable }) { title, details ->
        val start = quality.start(title, details, resume = true, exact)
        details.versions
            .flatMap {
                it.parts
            }.find { it.id == start?.partId && (it.titleId ?: title.id) == start.titleId }
    }
}

private class GroupSaves(
    downloads: Downloads,
    private val source: SaveSource,
) : ViewModel() {
    val saver = TitleSaver(viewModelScope, downloads, source)

    /** Whether this viewer may save titles from the server. */
    var allowed by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            allowed = withContext(Dispatchers.IO) { runCatching(source::qualities) }.getOrNull().orEmpty().isNotEmpty()
        }
    }
}

/** What the page needs to save its titles for offline. */
class GroupDownloads(
    val downloads: Downloads,
    val source: SaveSource,
    val quality: DownloadQuality,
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
    private val editor: GroupEditor? = null,
) : ViewModel() {
    constructor(server: Jellyfin, id: String) : this(
        { server.group(id) },
        { title -> server.details(title.id).also { check(it.title.id == title.id && it.title.kind == title.kind) } },
        server.groupEditor,
    )

    private val mutableState = MutableStateFlow<CollectionState>(CollectionState.Loading)
    val state = mutableState.asStateFlow()

    /** The card or action that opened the next page. */
    var returnTo: CollectionFocus? = null

    /** Titles still to play after the one playing now, in order. */
    var queue = emptyList<Title>()
        private set

    /** The next title, ready to play. The page on screen takes it, as Android can rebuild the page while it loads. */
    var opening by mutableStateOf<QueueStart?>(null)
        private set
    private var loading: Job? = null
    private var starting: Job? = null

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

    /** The open editor, or null. */
    var editing by mutableStateOf<EditState?>(null)
        private set
    private val changes = Mutex()

    /** Changes on screen that the server hasn't answered yet. */
    private var unsent = 0
    private var stale = false

    /** Whether the server refused a change that the viewer hasn't been told about, or hasn't answered yet. */
    private var refused = false

    fun edit() {
        val group = group ?: return
        editing = EditState.Loading
        refused = false
        viewModelScope.launch { readEntries(group) }
    }

    fun closeEditor() {
        editing = null
        viewModelScope.launch { changes.withLock { load() } }
    }

    private val group get() = (mutableState.value as? CollectionState.Ready)?.group?.title

    private suspend fun readEntries(group: Title) {
        val edit = withContext(Dispatchers.IO) { runCatching { checkNotNull(editor).read(group) } }.getOrNull()
        when {
            editing == null -> Unit

            // This answer is older than what the viewer has done since.
            unsent > 0 -> stale = true

            else -> editing = edit?.let { EditState.Ready(it, refused) } ?: EditState.Failed
        }
    }

    /** Shows the change at once, then sends each in turn. After a refusal, shows what the server has. */
    private fun change(
        shown: (GroupEdit) -> GroupEdit,
        send: GroupEditor.(Title) -> Unit,
    ) {
        val group = group ?: return
        val now = editing as? EditState.Ready ?: return
        if (now.refused) refused = false
        editing = EditState.Ready(shown(now.edit))
        unsent++
        viewModelScope.launch {
            changes.withLock {
                val sent = withContext(Dispatchers.IO) { runCatching { checkNotNull(editor).send(group) } }
                if (sent.isFailure) stale = true
                refused = refused || sent.isFailure
                unsent--
                if (stale) {
                    stale = false
                    readEntries(group)
                }
            }
        }
    }

    fun arrange(order: List<String>) =
        change({ edit -> edit.copy(entries = edit.entries.sortedBy { order.indexOf(it.id) }) }) { arrange(it, order) }

    fun remove(entry: String) =
        change({ edit -> edit.copy(entries = edit.entries.filter { it.id != entry }) }) { remove(it, entry) }

    fun delete(onDeleted: () -> Unit) {
        val group = group ?: return
        viewModelScope.launch {
            changes.withLock {
                val sent = withContext(Dispatchers.IO) { runCatching { checkNotNull(editor).delete(group) } }
                if (sent.isSuccess) {
                    onDeleted()
                } else {
                    refused = true
                    readEntries(group)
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
        next(quality, resume = start != CollectionFocus.Playback(true), from = start)
    }

    /** Plays the next queued title, or [pick] without those before it. Does nothing at the end of the queue. */
    fun advance(
        quality: PlaybackQuality,
        pick: String? = null,
    ) {
        if (pick != null) queue = queue.dropWhile { it.cardId != pick }
        next(quality, resume = true)
    }

    fun opened() {
        opening = null
    }

    /** Going to another page gives up a title still loading, which would otherwise play on the way back. */
    fun giveUp() {
        starting?.cancel()
        opening = null
        (mutableState.value as? CollectionState.Ready)?.let { mutableState.value = it.copy(starting = false) }
    }

    private fun next(
        quality: PlaybackQuality,
        resume: Boolean,
        from: CollectionFocus? = null,
    ) {
        val ready = mutableState.value as? CollectionState.Ready ?: return
        if (ready.starting || queue.isEmpty()) return
        mutableState.value = ready.copy(starting = true)
        starting =
            viewModelScope.launch {
                // The viewer may have lost access since playback started. Reserve this start before waiting.
                while (loading?.isActive == true) loading?.join()
                val playlist = ready.group.title.kind is TitleKind.Playlist
                var start: QueueStart? = null
                // A title with no single-file original is skipped, as are ones that fail to load.
                while (start == null && queue.isNotEmpty()) {
                    val title = queue.first()
                    queue = queue.drop(1)
                    start =
                        withContext(Dispatchers.IO) {
                            try {
                                quality.start(title, resolve(title), resume, exact = playlist)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                }
                (mutableState.value as? CollectionState.Ready)?.let { mutableState.value = it.copy(starting = false) }
                if (start != null && from != null) returnTo = from
                opening = start
            }
    }
}

/**
 * A collection or video playlist: its titles as posters, with Play and Shuffle when it holds movies or
 * episodes. [onPlay] opens the player on a title; when that title ends, `app` returns here with
 * [advance] set and the next one plays, or the one picked from the player's queue.
 */
@Composable
fun CollectionRoute(
    server: PlexServer,
    groupId: String,
    quality: PlaybackQuality,
    onOpen: (Destination) -> Unit,
    onPlay: (titleId: String, partId: String, startMs: Long, details: TitleDetails, rest: List<Title>) -> Unit,
    advance: NextInQueue?,
    onAdvance: () -> Unit,
    onBack: () -> Unit,
    downloads: GroupDownloads,
    modifier: Modifier = Modifier,
    onPartyPlay: ((TitleDetails, String, List<Title>) -> Unit)? = null,
) {
    val model =
        viewModel(key = "collection:${server.storageId}:$groupId") {
            CollectionModel({ server.group(groupId) }, { server.resolveTitle(it.id, it.guid) }, server.groupEditor)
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
            onPartyPlay?.invoke(details, part, model.queue) ?: onPlay(id, part, ms, details, model.queue)
        },
        downloads = downloads,
        modifier = modifier,
    )
}

@Composable
fun JellyfinCollection(
    server: Jellyfin,
    groupId: String,
    quality: PlaybackQuality,
    onOpen: (Destination) -> Unit,
    advance: NextInQueue?,
    onAdvance: () -> Unit,
    playbackRevision: Int,
    onBack: () -> Unit,
    downloads: GroupDownloads,
    onPlay: (String, String, Long, rest: List<Title>) -> Unit,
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
        onPlay = { id, part, ms, _ -> onPlay(id, part, ms, model.queue) },
        downloads = downloads,
        playbackRevision = playbackRevision,
    )
}

@Composable
private fun GroupContent(
    model: CollectionModel,
    quality: PlaybackQuality,
    onOpen: (Destination) -> Unit,
    advance: NextInQueue?,
    onAdvance: () -> Unit,
    onBack: () -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    onPlay: (String, String, Long, TitleDetails) -> Unit,
    downloads: GroupDownloads,
    modifier: Modifier = Modifier,
    playbackRevision: Int = 0,
) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model, playbackRevision) { model.load() }
    val play by rememberUpdatedState(onPlay)
    val advanced by rememberUpdatedState(onAdvance)
    LaunchedEffect(model, advance) {
        if (advance != null) {
            advanced()
            model.advance(quality, advance.titleId)
        }
    }
    LaunchedEffect(model, model.opening) {
        val next = model.opening ?: return@LaunchedEffect
        model.opened()
        play(next.titleId, next.partId, next.startMs, next.details)
    }
    val group = (state as? CollectionState.Ready)?.group
    model.editing?.let { editing ->
        if (group == null) return@let
        EditGroup(
            group.title,
            editing,
            model::edit,
            model::arrange,
            model::remove,
            { model.delete(onBack) },
            model::closeEditor,
        )
    }
    val saves =
        viewModel(key = "saves:${downloads.downloads.storageId}") { GroupSaves(downloads.downloads, downloads.source) }
    val save by saves.saver.state.collectAsStateWithLifecycle()
    val notStarted by saves.saver.failed.collectAsStateWithLifecycle()
    save?.let { SaveDialog(it, saves.saver) }
    val restore = remember { model.returnTo }
    CollectionScreen(
        state = state,
        restore = restore,
        onRetry = model::load,
        onBack = onBack,
        modifier = modifier,
        onPlay = { model.play(it, quality) },
        onEdit = model::edit,
        onSave =
            {
                group?.toSave(quality)?.let { saves.saver.check(it, downloads.quality) }
                Unit
            }.takeIf { saves.allowed },
        notSaved = notStarted,
        artwork = artwork,
        onOpen = { title ->
            title.destination?.let {
                model.giveUp()
                model.returnTo = CollectionFocus.Card(title.id)
                onOpen(it)
            }
        },
    )
}

/** Film, show, season or episode when these are all one kind, else title. */
private fun List<Title>.noun() =
    when (map { it.kind::class }.toSet().singleOrNull()) {
        TitleKind.Movie::class -> "film"
        TitleKind.Show::class -> "show"
        TitleKind.Season::class -> "season"
        TitleKind.Episode::class -> "episode"
        else -> "title"
    }

private fun TitleGroup.meta(): String {
    val time = playable.sumOf { it.durationMs }.takeIf { it >= 60_000 }?.let(::duration)
    return listOfNotNull("${items.size} ${items.noun()}${if (items.size == 1) "" else "s"}", time).joinToString(" · ")
}

internal fun Title.subtitle(): String? =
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
                kind.number,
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
    onEdit: () -> Unit = {},
    /** Saves the group's films and episodes for offline. Null where this viewer may not. */
    onSave: (() -> Unit)? = null,
    notSaved: Boolean = false,
) {
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    CatalogTheme(image) {
        PlayerBackground(modifier) {
            when (state) {
                CollectionState.Loading -> {
                    CatalogLoading()
                }

                CollectionState.Error -> {
                    CatalogStatus(
                        "Can’t load this page",
                        PlayerIcons.Offline,
                        actions = listOf(ButtonAction("Try again", onRetry, primary = true)),
                    )
                }

                is CollectionState.Ready -> {
                    Ready(state, restore, onBack, onPlay, onEdit, onSave, notSaved, artwork, onOpen) { image = it }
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
    onEdit: () -> Unit,
    onSave: (() -> Unit)?,
    notSaved: Boolean,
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
            modifier = Modifier.bleed(focusRoom).fillMaxSize().frostedEdges(grid, vertical = true),
            contentPadding = PaddingValues(horizontal = focusRoom, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(if (playlist) 6.dp else 20.dp),
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    // Room for Back, which floats over the grid on a touch screen.
                    Modifier.padding(top = if (touch() && showsBack()) 52.dp else 0.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val editName = if (playlist) "Edit playlist" else "Edit collection"
                    val edit = ButtonAction(editName, onEdit, PlayerIcons.Edit, iconOnly = true, cue = Cue.Open)
                    // A long Resume button would push this off a phone.
                    val beside = group.editable && touch()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PlayerText(group.title.name, Modifier.weight(1f), PlayerTheme.type.hero, maxLines = 2)
                        if (beside) PlayerButton(edit)
                    }
                    PlayerText(group.meta(), color = PlayerTheme.colors.onSurfaceVariant, maxLines = 1)
                    group.title.summary?.let { PlayerText(it, Modifier.widthIn(max = 520.dp), maxLines = 3) }
                    if (playable.isNotEmpty() || (group.editable && !beside)) {
                        val resume = next != null && playable.any { it.watched || it.offsetMs > 0 }
                        val buttons =
                            buildList {
                                val play = if (resume) "Resume ${next.name}" else "Play"
                                val start = { onPlay(CollectionFocus.Playback(false)) }
                                if (playable.isNotEmpty()) add(ButtonAction(play, start, PlayerIcons.Play, true))
                                if (playable.size > 1) {
                                    val shuffle = { onPlay(CollectionFocus.Playback(true)) }
                                    add(ButtonAction("Shuffle", shuffle, PlayerIcons.Shuffle))
                                }
                                if (playable.isNotEmpty() && onSave != null) {
                                    val save = if (playlist) "Download playlist" else "Download collection"
                                    val icon = PlayerIcons.Download
                                    add(ButtonAction(save, onSave, icon, iconOnly = true, cue = Cue.Open))
                                }
                                if (group.editable && !beside) add(edit)
                            }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            ButtonGroup(
                                modifier = Modifier.weight(1f, fill = false),
                                actions = buttons,
                                actionModifier = { index ->
                                    if (index == actionIndex) Modifier.focusRequester(actions) else Modifier
                                },
                            )
                            // Beside the buttons, so the posters stay where they are.
                            if (state.starting) Loading(Modifier.size(40.dp))
                        }
                        if (notSaved) PlayerText("Couldn’t start the download")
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
                            onLongClick = holdMenu(item),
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
                        onLongClick = holdMenu(item),
                        onImage = receive,
                        unwatchedEpisodes = item.episodeCounts?.unwatched,
                        progress = item.watchProgress,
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

/** For a headset: phones and remotes have Back already. TalkBack can't reach a hidden button, so with it on this stays. */
@Composable
private fun FloatingBack(
    visible: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!touch() || !showsBack()) return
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
        PlayerText("$number", Modifier.widthIn(min = 20.dp), style = PlayerTheme.type.readout)
        if (url != null) {
            Box(Modifier.size(42.dp, 63.dp).clip(RoundedCornerShape(8.dp))) {
                CatalogThumbnail(url, receive)
                PosterProgress(title.watchProgress, Modifier.align(Alignment.BottomCenter), compact = true)
            }
        }
        Column(Modifier.weight(1f)) {
            PlayerText(title.name, style = PlayerTheme.type.title, maxLines = 2)
            val duration =
                when {
                    title.offsetMs in 1 until title.durationMs -> {
                        "${time(title.durationMs - title.offsetMs + 999)} left"
                    }

                    title.durationMs > 0 -> {
                        val total = title.durationMs / 60_000
                        if (total >= 60) "${total / 60} h ${total % 60} min" else "$total min"
                    }

                    else -> {
                        null
                    }
                }
            val meta = listOfNotNull(title.subtitle(), duration).joinToString(" · ")
            if (meta.isNotEmpty()) PlayerText(meta, style = PlayerTheme.type.body)
        }
        EpisodesLeft(title.episodeCounts?.unwatched)
        if (title.kind is TitleKind.Movie || title.kind is TitleKind.Episode) {
            PlayerIcon(PlayerIcons.Play, "Play")
        }
    }
}
