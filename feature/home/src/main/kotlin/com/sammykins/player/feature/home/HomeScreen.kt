package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImageModelEqualityDelegate
import coil3.compose.LocalAsyncImageModelEqualityDelegate
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogStatus
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.FirstFrame
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.OpeningHome
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterGrid
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.PrefetchShelves
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.bleed
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.openingArtwork
import com.sammykins.player.core.designsystem.posterWidth
import com.sammykins.player.core.designsystem.rowBleed
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.model.duration
import com.sammykins.player.model.seriesDestination
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.plex.PlexSource
import kotlinx.coroutines.delay
import java.io.IOException

/** Home can show saved shelves while sign-in reconnects. */
@Composable
fun HomeRoute(
    server: PlexServer?,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    onOpen: (Destination) -> Unit,
    onResume: (Title) -> Unit,
    onSeeAll: (Hub) -> Unit,
    cached: HomeSnapshot?,
    save: (PlexServer, HomeSnapshot) -> Unit,
    onSwitchServer: (() -> Unit)?,
    modifier: Modifier = Modifier,
    arrival: HomeArrival? = null,
    preferences: HomePreferences = rememberHomePreferences(server?.storageId ?: cached?.storageId.orEmpty()),
    shelf: PlexShelf? = null,
    servers: ServerFilter? = null,
    live: HomeLive? = null,
) {
    val model = viewModel(key = server?.storageId ?: cached?.storageId) { HomeViewModel(cached) }
    val restore = remember(model) { model.returnTo }
    val layout = preferences.layout
    val includeWatchlist = layout.shelf(WATCHLIST).visible
    val includeSuggested = layout.shelf(SUGGESTED).visible
    var retry by remember { mutableIntStateOf(0) }
    var listed = shelf?.connecting != true
    val state =
        if (shelf == null) {
            listed = model.listed
            serverHome(model, server, null, includeWatchlist, includeSuggested, retry, save)
        } else {
            val states =
                shelf.sources.associateWith { source ->
                    val active = source.server
                    key(active) {
                        val local =
                            if (active === server) {
                                model
                            } else {
                                viewModel(key = active.storageId) { HomeViewModel(null) }
                            }
                        listed = listed && local.listed
                        serverHome(local, active, source, includeWatchlist, includeSuggested, retry, save)
                    }
                }
            remember(states, shelf) {
                val rows = shelf.hubs(states.mapValues { (_, value) -> (value as? HomeState.Hubs)?.hubs.orEmpty() })
                when {
                    rows.isNotEmpty() -> HomeState.Hubs(rows.sortedBy { trailing.indexOf(it.id) })
                    shelf.connecting || HomeState.Loading in states.values -> HomeState.Loading
                    HomeState.Error in states.values -> HomeState.Error
                    else -> HomeState.Empty
                }
            }
        }
    val channels = rememberLiveShelf(live, layout)
    val plex = shelf ?: remember(server) { server?.let(::PlexShelf) }
    val ready = plex != null && (state is HomeState.Hubs || state == HomeState.Empty)
    val pinned =
        pinnedShelves(preferences.storageId, plex, layout, ready, retry) {
            requireNotNull(plex).titles(it, preferences.storageId)
        }
    val all =
        remember(state, channels, layout.removed, pinned) {
            state.kept(layout).withPinned(pinned).withLive(channels)
        }
    val currentShelf by rememberUpdatedState(shelf)
    val removal =
        remember(model, server, preferences) {
            server ?: return@remember null
            Removal(preferences, model.viewModelScope) { title ->
                val owner = currentShelf?.let { it.server(title.source?.storageId) ?: throw IOException() } ?: server
                owner.removeFromContinueWatching(title)
            }
        }
    FinishRemoval(removal)
    LaunchedEffect(preferences, all) {
        (all as? HomeState.Hubs)?.let { preferences.discover(it.hubs) }
    }
    val display =
        remember(all, layout) {
            if (all !is HomeState.Hubs) return@remember all
            val visible = layout.display(all.hubs)
            if (visible.isEmpty()) HomeState.Empty else HomeState.Hubs(visible)
        }
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumes++
    }
    val onCardDraw =
        remember(resumes) {
            var reported = false
            {
                if (!reported) {
                    reported = true
                    Log.d("PlayerPerf", "home-card-drawn")
                }
            }
        }
    val artwork = { art: Artwork, width: Int, height: Int ->
        if (shelf != null) {
            shelf.artwork(art, width, height)
        } else {
            (server?.artworkUrl(art, width, height) ?: cached?.artworkUrl(art, width, height))?.toString()
        }
    }
    OpeningHome(
        arrival,
        loading = display == HomeState.Loading,
        hasTitles = display is HomeState.Hubs,
        cacheOnly = server == null,
        modifier = modifier,
        posters = rememberSetupPosters(display, arrival, artwork),
        complete = listed,
    ) { frame ->
        HomeScreen(
            state = display,
            layout = layout,
            emptyMessage = "Choose Home shelves in More → Settings → Appearance".takeIf { all is HomeState.Hubs },
            destinations = destinations,
            selected = 0,
            onSelect = onSelect,
            onRetry = { retry++ },
            onSwitchServer = onSwitchServer,
            restore = restore,
            artwork = artwork,
            onResume = { title, card ->
                model.returnTo = card
                onResume(title)
            },
            onOpenTitle = { title, card ->
                title.destination?.let {
                    model.returnTo = card
                    onOpen(it)
                }
            },
            onSeries = { title, card ->
                title.seriesDestination?.let {
                    model.returnTo = card
                    onOpen(it)
                }
            },
            onSeeAll = { hub, card ->
                model.returnTo = card
                onSeeAll(hub)
            },
            cacheOnly = server == null,
            onCardDraw = onCardDraw,
            firstFrame = frame,
            servers = servers,
            live = channels,
            onWatch = { channel, card ->
                model.returnTo = card
                channels?.onWatch?.invoke(channel)
            },
            removal = removal,
        )
    }
}

/** Each shelf's posters for the first connection to a server. */
@Composable
internal fun rememberSetupPosters(
    state: HomeState,
    arrival: HomeArrival?,
    artwork: (Artwork, Int, Int) -> String?,
): List<List<String>> =
    remember(state, arrival) {
        if (arrival?.setup != true || state !is HomeState.Hubs) return@remember emptyList()
        state.hubs.map { hub -> hub.titles.mapNotNull { it.thumbnail(false, artwork) } }
    }

@Composable
private fun serverHome(
    model: HomeViewModel,
    server: PlexServer?,
    source: PlexSource?,
    includeWatchlist: Boolean,
    includeSuggested: Boolean,
    retry: Int,
    save: (PlexServer, HomeSnapshot) -> Unit,
): HomeState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, server, lifecycle, retry) {
        model.beginVisit()
        if (server == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.load(server, source, save)
                delay(120_000)
            }
        }
    }
    val home by model.state.collectAsStateWithLifecycle()
    if (server == null) return home
    // A title marked watched here, or a bookmark sent late, changes what Continue Watching holds.
    LaunchedEffect(model, server) {
        server.viewingProgressChanges.collect { model.load(server, source, save) }
    }
    val suggested = suggestedModel(server.storageId)
    if (includeSuggested) {
        // The shelves come first. Suggestions follow once they are on screen.
        LaunchedEffect(suggested, home is HomeState.Hubs, retry) {
            if (home is HomeState.Hubs) suggested.refresh(server.tastes())
        }
    }
    val state = home.withSuggested(suggested.hub.takeIf { includeSuggested })
    if (!includeWatchlist || (state !is HomeState.Hubs && state != HomeState.Empty)) return state
    val revision by server.watchlist.changes.collectAsStateWithLifecycle()
    LaunchedEffect(model, server, revision, retry) {
        withFrameNanos { }
        model.loadWatchlist(server)
    }
    val watchlist = model.watchlist
    return when {
        watchlist is HomeState.Hubs -> HomeState.Hubs((state as? HomeState.Hubs)?.hubs.orEmpty() + watchlist.hubs)
        state == HomeState.Empty -> watchlist
        else -> state
    }
}

/** The screenshot library has local artwork and no server or navigation stack. */
@Composable
fun DemoHome(
    hubs: List<Hub>,
    destinations: List<NavDestination>,
    modifier: Modifier = Modifier,
) {
    HomeScreen(
        state = HomeState.Hubs(hubs),
        destinations = destinations,
        selected = 0,
        onSelect = {},
        onRetry = {},
        restore = null,
        artwork = { art, _, _ -> art.path },
        onOpenTitle = { _, _ -> },
        onResume = { _, _ -> },
        modifier = modifier,
    )
}

@OptIn(ExperimentalCoilApi::class)
@Composable
internal fun HomeScreen(
    state: HomeState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onRetry: () -> Unit,
    restore: ShelfPosition?,
    artwork: (Artwork, Int, Int) -> String?,
    onOpenTitle: (Title, ShelfPosition) -> Unit,
    onResume: (Title, ShelfPosition) -> Unit,
    modifier: Modifier = Modifier,
    cacheOnly: Boolean = false,
    onCardDraw: () -> Unit = {},
    onSwitchServer: (() -> Unit)? = null,
    layout: HomeLayout = HomeLayout(),
    emptyMessage: String? = null,
    /** Show one shelf as a page of posters. */
    grid: Boolean = false,
    onNearEnd: (() -> Unit)? = null,
    onSeeAll: ((Hub, ShelfPosition) -> Unit)? = null,
    firstFrame: FirstFrame? = null,
    provider: String = "Plex",
    servers: ServerFilter? = null,
    live: LiveShelf? = null,
    onWatch: (LiveChannel<*>, ShelfPosition) -> Unit = { _, _ -> },
    removal: Removal? = null,
    onSeries: (Title, ShelfPosition) -> Unit = { _, _ -> },
    /** See all opens over Home, so Back returns there. */
    opened: Boolean = false,
) {
    val hubs = (state as? HomeState.Hubs)?.hubs.orEmpty()
    var poster by remember(hubs.isEmpty()) { mutableStateOf<ImageBitmap?>(null) }
    CompositionLocalProvider(
        LocalAsyncImageModelEqualityDelegate provides AsyncImageModelEqualityDelegate.AllProperties,
    ) {
        CatalogFrame(destinations, selected, onSelect, poster, modifier, servers, opened) {
            when (state) {
                HomeState.Loading -> {
                    CatalogLoading()
                }

                HomeState.Error -> {
                    CatalogStatus(
                        "Can’t reach $provider",
                        PlayerIcons.Offline,
                        actions = listOf(ButtonAction("Try again", onRetry, primary = true)),
                    )
                }

                HomeState.Empty -> {
                    CatalogStatus(
                        emptyMessage ?: "Nothing to watch on this server yet",
                        PlayerIcons.Library,
                        actions =
                            listOfNotNull(
                                ButtonAction("Refresh", onRetry, primary = true),
                                onSwitchServer?.let { ButtonAction("Switch server", it) },
                            ),
                    )
                }

                is HomeState.Hubs -> {
                    if (grid) {
                        val hub = hubs.single()
                        val titles = hub.titles
                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                PlayerText(hub.name, Modifier.weight(1f, false), PlayerTheme.type.headline)
                                val detail = if (hub.id == WATCHLIST) "${titles.size} saved" else hub.order
                                if (detail != null) PlayerText(detail, color = PlayerTheme.colors.onSurfaceVariant)
                            }
                            PosterGrid(
                                items = titles,
                                id = Title::cardId,
                                title = Title::heading,
                                subtitle = Title::meta,
                                poster = { it.thumbnail(false, artwork) },
                                dimmed = { !it.available },
                                focus = titles[restore?.indexIn(titles) ?: 0].cardId,
                                onPoster = { poster = it },
                                onOpen = { onOpenTitle(it, ShelfPosition(hub.id, it.cardId, titles.indexOf(it))) },
                                onHold = { holdMenu(it) },
                                onNearEnd = onNearEnd,
                            )
                        }
                    } else {
                        Rows(
                            hubs = hubs,
                            layout = layout,
                            restore = restore,
                            artwork = artwork,
                            cacheOnly = cacheOnly,
                            onCardDraw = onCardDraw,
                            onPoster = { poster = it },
                            onOpenTitle = onOpenTitle,
                            onSeries = onSeries,
                            onResume = onResume,
                            onSeeAll = onSeeAll,
                            firstFrame = firstFrame,
                            live = live,
                            onWatch = onWatch,
                            removal = removal,
                        )
                    }
                }
            }
        }
    }
}

internal fun Title.heading() =
    when (val kind = kind) {
        is TitleKind.Episode -> kind.show.takeIf { it.isNotBlank() }
        is TitleKind.Season -> kind.show.takeIf { it.isNotBlank() }
        else -> null
    } ?: name

/** Year, episode number and running time, whichever the title has. */
internal fun Title.meta(): String {
    fun count(size: Int) = if (size == 1) "1 title" else "$size titles"

    val info =
        when (val kind = kind) {
            is TitleKind.Movie -> kind.year?.toString()
            is TitleKind.Show -> kind.year?.toString()
            is TitleKind.Episode -> kind.number?.let { "$it · $name" } ?: name
            is TitleKind.Season -> name
            is TitleKind.Collection -> count(kind.size)
            is TitleKind.Playlist -> count(kind.size)
            TitleKind.Other -> null
        }
    if (!available) return caption(listOfNotNull(info, "Unavailable").joinToString(" · "))
    if (durationMs <= 0) return caption(info)
    return caption(listOfNotNull(info, duration(durationMs.coerceAtLeast(60_000))).joinToString(" · "))
}

private fun Title.remaining(): String? {
    if (offsetMs !in 1 until durationMs) return null
    val left = "${time(durationMs - offsetMs + 999)} left"
    val number = (kind as? TitleKind.Episode)?.number ?: return caption(left)
    return caption("$number · $left")
}

private val WideWidth = 246.dp

internal fun Title.thumbnail(
    wide: Boolean,
    artwork: (Artwork, Int, Int) -> String?,
) = if (wide) {
    (still ?: backdrop ?: poster)?.let { artwork(it, 448, 252) }
} else {
    (poster ?: still ?: backdrop.takeIf { kind is TitleKind.Episode })?.let { artwork(it, 288, 432) }
}

private fun List<Hub>.hubIndex(position: ShelfPosition) = indexOfFirst { it.id == position.hubId }.coerceAtLeast(0)

@Composable
private fun Rows(
    hubs: List<Hub>,
    layout: HomeLayout,
    restore: ShelfPosition?,
    artwork: (Artwork, Int, Int) -> String?,
    cacheOnly: Boolean,
    onCardDraw: () -> Unit,
    onPoster: (ImageBitmap?) -> Unit,
    onOpenTitle: (Title, ShelfPosition) -> Unit,
    onSeries: (Title, ShelfPosition) -> Unit,
    onResume: (Title, ShelfPosition) -> Unit,
    onSeeAll: ((Hub, ShelfPosition) -> Unit)?,
    firstFrame: FirstFrame?,
    live: LiveShelf?,
    onWatch: (LiveChannel<*>, ShelfPosition) -> Unit,
    removal: Removal?,
) {
    val hasContinueWatching = firstFrame != null && hubs.any { it.id == CONTINUE_WATCHING }
    var focused by remember { mutableStateOf<ShelfPosition?>(null) }
    var rowsHaveFocus by remember { mutableStateOf(false) }
    // Capture focus before a resize or a refresh can dispose the card.
    val window = LocalWindowInfo.current.containerSize
    val column = rememberLazyListState(initialFirstVisibleItemIndex = restore?.let { hubs.hubIndex(it) } ?: 0)
    // Continue Watching or another server can answer after the first shelves are drawn. Until the viewer moves, stay on
    // the first card.
    val front = hubs.first().let { it.id to it.titles.firstOrNull()?.cardId }
    var opened by remember { mutableStateOf(front) }
    var moved by remember { mutableStateOf(restore != null) }
    val late =
        remember(window, hubs) {
            opened != front && !moved && Snapshot.withoutReadObservation { column.firstVisibleItemIndex } == 0
        }
    SideEffect {
        if (opened == front) return@SideEffect
        opened = front
        // The list follows its old first shelf, which would leave a new one above the screen.
        if (late) column.requestScrollToItem(0)
    }
    val current = remember(window, hubs) { focused.takeIf { rowsHaveFocus && !late } }
    val target = current ?: restore
    val targetHub = if (target == null) 0 else hubs.hubIndex(target)
    val entry = remember(window) { mutableStateOf(focused != null && current == null) }
    // A Watchlist removal can arrive after Back. Only replace focus if the active card disappeared.
    val placement =
        remember(window, hubs) {
            val hub = hubs[targetHub]
            if ((late && rowsHaveFocus) || (current != null && (hub.id != current.hubId || !current.isIn(hub)))) {
                mutableStateOf(false)
            } else {
                entry
            }
        }
    var placed by placement
    LaunchedEffect(targetHub, placement) {
        // A poster can stay visible through landscape playback with its shelf heading above the viewport.
        if (!placed && column.layoutInfo.visibleItemsInfo.none { it.index == targetHub && it.offset >= 0 }) {
            column.scrollToItem(targetHub)
        }
    }
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    val posters = posterWidth
    val cardWidth = { id: String -> if (layout.shelf(id).wide) (WideWidth * scale).coerceAtMost(300.dp) else posters }
    if (!cacheOnly) {
        PrefetchShelves(
            column,
            { shelf -> hubs.getOrNull(shelf)?.let { cardWidth(it.id) } ?: posters },
        ) { shelf, index ->
            hubs.getOrNull(shelf)?.let { hub ->
                hub.titles.getOrNull(index)?.thumbnail(layout.shelf(hub.id).wide, artwork)
            }
        }
    }
    LazyColumn(
        state = column,
        modifier =
            Modifier
                .fillMaxSize()
                .frostedEdges(column, vertical = true, overPoster = true)
                .onFocusChanged { rowsHaveFocus = it.hasFocus }
                // Letting go of the press that opened the app isn't a move.
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown) moved = true
                    false
                }.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        moved = true
                    }
                }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(hubs, key = { _, hub -> hub.id }) { hubIndex, original ->
            val continuing = original.id == CONTINUE_WATCHING
            val wide = layout.shelf(original.id).wide
            var budget by rememberSaveable { mutableStateOf<Long?>(null) }
            val hub =
                remember(original, budget) {
                    budget?.let { limit ->
                        original.copy(titles = original.titles.filter { it.fits(limit) })
                    } ?: original
                }
            val position = target?.takeIf { it.hubId == hub.id }
            val width = cardWidth(original.id)
            val rowPadding = if (wide) 9.dp else 14.dp
            val cardBottom =
                with(LocalDensity.current) {
                    rowPadding.roundToPx() + (if (wide) width * 9 / 16 else width * 3 / 2).roundToPx()
                }
            Column {
                var headingHeight by remember { mutableIntStateOf(0) }
                // The viewport can clip every thumbnail yet leave a strip of orphaned captions.
                val showCards by remember(column, hubIndex, cardBottom) {
                    derivedStateOf {
                        column.firstVisibleItemIndex != hubIndex ||
                            column.firstVisibleItemScrollOffset < headingHeight + cardBottom
                    }
                }
                val heading = Modifier.onSizeChanged { headingHeight = it.height }
                if (continuing) {
                    TimeHeading(original, budget, heading) { budget = it }
                    if (hub.titles.isEmpty()) {
                        CatalogMessage("Nothing fits $budget min")
                        return@Column
                    }
                    if (wide) {
                        val active by remember(hubs, targetHub) {
                            derivedStateOf { (focused?.hubId ?: hubs[targetHub].id) == CONTINUE_WATCHING }
                        }
                        ContinueWatching(
                            titles = hub.titles,
                            restore = position,
                            cacheOnly = cacheOnly,
                            artwork = artwork,
                            firstFrame = firstFrame,
                            onOpen = { onOpenTitle(it, ShelfPosition(hub.id, it.cardId, hub.titles.indexOf(it))) },
                            onSeries = { onSeries(it, ShelfPosition(hub.id, it.cardId, hub.titles.indexOf(it))) },
                            onResume = { onResume(it, ShelfPosition(hub.id, it.cardId, hub.titles.indexOf(it))) },
                            onSelection = { id, image ->
                                focused = ShelfPosition(hub.id, id, hub.titles.indexOfFirst { it.cardId == id })
                                onPoster(image)
                            },
                            active = active,
                            modifier =
                                Modifier.drawWithContent {
                                    drawContent()
                                    onCardDraw()
                                },
                            requestFocus = if (hubIndex == targetHub && !placed) ({ placed = true }) else null,
                            removal = removal,
                        )
                        return@Column
                    }
                } else {
                    FlowRow(
                        heading,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        itemVerticalAlignment = Alignment.Bottom,
                    ) {
                        PlayerText(hub.name, style = PlayerTheme.type.shelf, maxLines = 2)
                        hub.order?.let {
                            PlayerText(it, Modifier.padding(bottom = 2.dp), color = PlayerTheme.colors.onSurfaceVariant)
                        }
                    }
                }
                val targetIndex = position?.indexIn(hub) ?: 0
                val row = rememberLazyListState(initialFirstVisibleItemIndex = targetIndex)
                val front = hub.titles.firstOrNull()?.cardId
                var opened by remember { mutableStateOf(front) }
                SideEffect {
                    if (opened == front) return@SideEffect
                    opened = front
                    // The row follows its old first card, which would leave a new one off its edge.
                    if (!row.canScrollBackward) row.requestScrollToItem(0)
                }
                if (!cacheOnly) {
                    PrefetchArtwork(row) { hub.titles.getOrNull(it)?.thumbnail(wide, artwork) }
                }
                if (hubIndex == targetHub) {
                    LaunchedEffect(targetIndex, placement) {
                        if (!placed && row.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }) {
                            row.scrollToItem(targetIndex)
                        }
                    }
                }
                // Leave room for the wide card's 10% focus lift and border at both ends. The row widens by as much, so
                // its first card still starts under the heading.
                val bleed = rowBleed + if (wide && focusRoom > 0.dp) 15.dp else focusRoom
                LazyRow(
                    state = row,
                    modifier =
                        Modifier
                            .bleed(bleed)
                            .frostedEdges(row, overPoster = true)
                            .drawWithContent {
                                if (showCards) drawContent()
                            },
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding =
                        PaddingValues(
                            start = bleed,
                            end = bleed,
                            bottom = if (wide) 7.dp else rowPadding,
                        ),
                ) {
                    itemsIndexed(hub.titles, key = { _, title -> title.cardId }) { index, title ->
                        val isTarget = hubIndex == targetHub && index == targetIndex
                        val requester = if (isTarget || (continuing && touch())) remember { FocusRequester() } else null
                        val card = remember(hub.id, title.cardId, index) { ShelfPosition(hub.id, title.cardId, index) }
                        if (hub.id == LIVE_TV && live != null) {
                            ChannelCard(
                                channel = live.channel(title.id),
                                show = live.airing(title.id),
                                now = live.now(),
                                width = width,
                                onOpen = { onWatch(live.channel(title.id), card) },
                                onFocus = {
                                    focused = card
                                    onPoster(null)
                                },
                                modifier = Modifier.padding(top = rowPadding),
                                focusModifier = if (requester != null) Modifier.focusRequester(requester) else Modifier,
                            )
                            if (requester != null) {
                                LaunchedEffect(placement) { if (!placed) placed = requester.requestFocus() }
                            }
                            return@itemsIndexed
                        }
                        val url = remember(title, wide, artwork) { title.thumbnail(wide, artwork) }
                        val candidate =
                            firstFrame?.takeIf {
                                if (hasContinueWatching) {
                                    continuing && index == 0
                                } else {
                                    title.kind is TitleKind.Movie || title.kind is TitleKind.Show
                                }
                            }
                        TitleCard(
                            title = title,
                            wide = wide,
                            width = width,
                            url = url,
                            firstFrame = candidate,
                            onOpen = { onOpenTitle(title, card) },
                            onResume =
                                if (continuing &&
                                    (title.kind is TitleKind.Movie || title.kind is TitleKind.Episode)
                                ) {
                                    {
                                        // A tap can open a separate player activity without moving focus on Home.
                                        requester?.requestFocus()
                                        onResume(title, card)
                                    }
                                } else {
                                    null
                                },
                            cacheOnly = cacheOnly,
                            modifier =
                                Modifier.padding(top = rowPadding).drawWithContent {
                                    drawContent()
                                    onCardDraw()
                                },
                            onFocus = {
                                val tag = "PlayerFocus"
                                if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, "home")
                                focused = card
                                onPoster(it)
                            },
                            onImage = {
                                if (focused == card || (focused == null && isTarget)) onPoster(it)
                            },
                            focusModifier = if (requester != null) Modifier.focusRequester(requester) else Modifier,
                        )
                        if (isTarget && requester != null) {
                            LaunchedEffect(placement) { if (!placed) placed = requester.requestFocus() }
                        }
                    }
                    if (hub.more && !continuing && onSeeAll != null) {
                        item(key = SEE_ALL) {
                            val index = hub.titles.size
                            val isTarget = hubIndex == targetHub && index == targetIndex
                            val requester = if (isTarget) remember { FocusRequester() } else null
                            val card = remember(hub.id, index) { ShelfPosition(hub.id, SEE_ALL, index) }
                            SeeAllCard(
                                name = hub.name,
                                wide = wide,
                                width = width,
                                onOpen = { onSeeAll(hub, card) },
                                onFocus = { focused = card },
                                modifier = Modifier.padding(top = rowPadding),
                                focusModifier = if (requester != null) Modifier.focusRequester(requester) else Modifier,
                            )
                            if (requester != null) {
                                LaunchedEffect(placement) { if (!placed) placed = requester.requestFocus() }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Brings a focused card's lift and both caption lines into view as one unit. */
@Composable
internal fun CardColumn(
    focused: Boolean,
    wide: Boolean,
    width: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reveal = remember { BringIntoViewRequester() }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    if (focused && !wide) {
        // The focus scale and border draw outside the poster's measured width.
        val room = with(LocalDensity.current) { focusRoom.toPx() }
        LaunchedEffect(bounds, room) {
            reveal.bringIntoView(Rect(-room, 0f, bounds.width + room, bounds.height.toFloat()))
        }
    }
    // TV aligns the requested top edge. Exclude row padding so the poster and caption request agree.
    Column(
        modifier
            .bringIntoViewRequester(reveal)
            .onSizeChanged { bounds = it }
            .width(width),
        content = content,
    )
}

@Composable
private fun SeeAllCard(
    name: String,
    wide: Boolean,
    width: Dp,
    onOpen: () -> Unit,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    CardColumn(focused, wide, width, modifier) {
        MediaCard(
            onClick = onOpen,
            modifier =
                focusModifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "See all $name" }
                    .onFocusChanged {
                        focused = it.isFocused
                        if (focused) onFocus()
                    },
            aspectRatio = if (wide) 16f / 9f else 2f / 3f,
        ) {
            Column(
                Modifier.fillMaxSize().clearAndSetSemantics {},
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    PlayerIcons.Chevron,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    colorFilter = ColorFilter.tint(PlayerTheme.colors.onSurface),
                )
                PlayerText("See all", style = PlayerTheme.type.label)
            }
        }
        // As tall as a title's caption, so focus here scrolls the shelf as far as its other cards do.
        Column(Modifier.padding(top = if (wide) 6.5.dp else 8.dp).clearAndSetSemantics {}) {
            PlayerText("", style = PlayerTheme.type.label)
            PlayerText("", style = PlayerTheme.type.caption)
        }
    }
}

/** Format is independent of the Continue Watching play action. */
@Composable
private fun TitleCard(
    title: Title,
    wide: Boolean,
    width: Dp,
    url: String?,
    firstFrame: FirstFrame?,
    onOpen: () -> Unit,
    onResume: (() -> Unit)?,
    onFocus: (ImageBitmap?) -> Unit,
    onImage: (ImageBitmap) -> Unit,
    cacheOnly: Boolean,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
) {
    var image by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    val heading = title.heading()
    val resumable = onResume != null
    val caption = remember(title, resumable) { if (resumable) title.remaining() ?: title.meta() else title.meta() }
    val hold = holdMenu(title)
    val details = resumable && touch()
    val more = if (hold == null) "Details for" else "More actions for"
    var focused by remember { mutableStateOf(false) }
    // The focus target is just the image.
    CardColumn(focused, wide, width, modifier) {
        Box {
            MediaCard(
                onClick = onResume ?: onOpen,
                onLongClick = hold,
                modifier =
                    focusModifier
                        .fillMaxWidth()
                        .semantics {
                            val action = if (onResume == null) "" else "Play, "
                            contentDescription = "$action$heading, $caption"
                        }.onFocusChanged {
                            focused = it.isFocused
                            if (focused) onFocus(image)
                        },
                aspectRatio = if (wide) 16f / 9f else 2f / 3f,
            ) {
                Box(Modifier.fillMaxSize()) {
                    // Opaque art covers the entire fallback. Skip its fill and lettering without relaying out the row.
                    val fallback =
                        Modifier.matchParentSize().drawWithContent {
                            val opaque = image?.hasAlpha == false
                            if (!opaque) drawContent()
                        }
                    Box(fallback.background(PlayerTheme.colors.primaryContainer)) {
                        PlayerText(
                            heading,
                            Modifier.padding(10.dp).clearAndSetSemantics {},
                            // A single word wider than the card breaks at a syllable instead of its last letter.
                            style = PlayerTheme.type.label.copy(hyphens = Hyphens.Auto),
                            color = PlayerTheme.colors.onPrimaryContainer,
                            maxLines = 3,
                        )
                    }
                    CatalogThumbnail(
                        url,
                        {
                            image = it
                            onImage(it)
                        },
                        Modifier.openingArtwork(firstFrame, title.cardId) { image },
                        cacheOnly = cacheOnly,
                    )
                    if (onResume != null) {
                        Image(
                            PlayerIcons.Play,
                            contentDescription = null,
                            modifier =
                                Modifier
                                    .align(
                                        Alignment.Center,
                                    ).size(40.dp)
                                    .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                                    .padding(6.dp),
                            colorFilter = ColorFilter.tint(Color.White),
                        )
                    }
                    if (onResume != null && title.durationMs > 0 && title.offsetMs > 0) {
                        MediaProgress(
                            title.offsetMs.toFloat() / title.durationMs,
                            Modifier.align(Alignment.BottomCenter).padding(10.dp),
                        )
                    }
                }
            }
            if (details && !wide) {
                ToolbarButton(
                    if (hold == null) PlayerIcons.Info else PlayerIcons.More,
                    label = null,
                    onClick = hold ?: onOpen,
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                            .semantics { contentDescription = "$more $heading, $caption" },
                )
            }
        }
        val lines = if ((touch() && !details) || (resumable && !wide && !touch())) 2 else 1
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .padding(
                        top = if (wide) 6.5.dp else 8.dp,
                        end = if (details && wide) 48.dp else 0.dp,
                    ).clearAndSetSemantics {},
            ) {
                PlayerText(heading, style = PlayerTheme.type.label, maxLines = lines)
                PlayerText(
                    caption,
                    style = PlayerTheme.type.caption,
                    color = PlayerTheme.colors.onSurfaceVariant,
                    maxLines = lines,
                )
            }
            if (details && wide) {
                ToolbarButton(
                    if (hold == null) PlayerIcons.Info else PlayerIcons.More,
                    label = null,
                    onClick = hold ?: onOpen,
                    modifier =
                        Modifier.align(if (wide) Alignment.TopEnd else Alignment.BottomStart).semantics {
                            contentDescription = "$more $heading, $caption"
                        },
                )
            }
        }
    }
}
