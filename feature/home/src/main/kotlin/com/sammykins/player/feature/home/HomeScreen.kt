package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImageModelEqualityDelegate
import coil3.compose.LocalAsyncImageModelEqualityDelegate
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogBackdrop
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterTheme
import com.sammykins.player.core.designsystem.ScreenShell
import com.sammykins.player.core.designsystem.bleed
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.rememberPosterSeed
import com.sammykins.player.core.designsystem.rowBleed
import com.sammykins.player.core.designsystem.rowsHeight
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.delay

/** Home can show saved shelves while sign-in reconnects. */
@Composable
fun HomeRoute(
    server: PlexServer?,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpen: (Destination) -> Unit,
    onResume: (Title) -> Unit,
    cached: HomeSnapshot?,
    save: (PlexServer, HomeSnapshot) -> Unit,
    onSwitchServer: (() -> Unit)?,
    modifier: Modifier = Modifier,
    preferences: HomePreferences = rememberHomePreferences(server?.storageId ?: cached?.storageId.orEmpty()),
) {
    val model = viewModel(key = server?.storageId ?: cached?.storageId) { HomeViewModel(cached) }
    val state by model.state.collectAsStateWithLifecycle()
    val restore = remember { model.returnTo.also { model.beginVisit() } }
    val load = { if (server != null) model.load(server, save) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, server, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            load()
            while (true) {
                delay(120_000)
                load()
            }
        }
    }
    val layout = preferences.layout
    LaunchedEffect(preferences, state) {
        (state as? HomeState.Hubs)?.let { preferences.discover(it.hubs) }
    }
    val includeWatchlist = layout.shelf(WATCHLIST).visible
    var retry by remember { mutableIntStateOf(0) }
    if (server != null && includeWatchlist && (state is HomeState.Hubs || state is HomeState.Empty)) {
        val revision by server.watchlist.changes.collectAsStateWithLifecycle()
        LaunchedEffect(model, server, revision, retry) {
            withFrameNanos { }
            model.loadWatchlist(server)
        }
    }
    val display =
        remember(state, model.watchlist, layout) {
            if (state !is HomeState.Hubs && state != HomeState.Empty) return@remember state
            val hubs = (state as? HomeState.Hubs)?.hubs.orEmpty()
            val watchlist = if (includeWatchlist) model.watchlist else HomeState.Empty
            val visible = layout.display(if (watchlist is HomeState.Hubs) hubs + watchlist.hubs else hubs)
            if (visible.isEmpty()) watchlist else HomeState.Hubs(visible)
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
    HomeScreen(
        state = display,
        layout = layout,
        emptyMessage = if (state is HomeState.Hubs) "No shelves to show. Choose shelves in Settings → Home." else null,
        destinations = destinations,
        selected = selected,
        onSelect = onSelect,
        onRetry = {
            retry++
            load()
        },
        onSwitchServer = onSwitchServer,
        restore = restore,
        artwork = { art, width, height ->
            (server?.artworkUrl(art, width, height) ?: cached?.artworkUrl(art, width, height))?.toString()
        },
        onResume = { title ->
            model.returnTo = title.id
            onResume(title)
        },
        onOpenTitle = { title ->
            title.destination?.let {
                model.returnTo = title.id
                onOpen(it)
            }
        },
        modifier = modifier,
        cacheOnly = server == null,
        onCardDraw = onCardDraw,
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
    restore: String?,
    artwork: (Artwork, Int, Int) -> String?,
    onOpenTitle: (Title) -> Unit,
    onResume: (Title) -> Unit,
    modifier: Modifier = Modifier,
    cacheOnly: Boolean = false,
    onCardDraw: () -> Unit = {},
    onSwitchServer: (() -> Unit)? = null,
    layout: HomeLayout = HomeLayout(),
    emptyMessage: String? = null,
) {
    val hubs = (state as? HomeState.Hubs)?.hubs.orEmpty()
    var focused by remember { mutableStateOf<Pair<String, String>?>(null) }
    var poster by remember { mutableStateOf<ImageBitmap?>(null) }
    val current =
        focused?.let { (row, id) -> hubs.firstOrNull { it.id == row }?.titles?.firstOrNull { it.id == id } }
            ?: hubs.firstOrNull()?.titles?.firstOrNull()
    CompositionLocalProvider(
        LocalAsyncImageModelEqualityDelegate provides AsyncImageModelEqualityDelegate.AllProperties,
    ) {
        PosterTheme(rememberPosterSeed(poster)) {
            ScreenShell(
                destinations = destinations,
                selected = selected,
                onSelect = onSelect,
                modifier = modifier,
                artwork = { CatalogBackdrop(current?.backdrop?.let { artwork(it, 1280, 720) }, cacheOnly = cacheOnly) },
                hero = {
                    when (state) {
                        HomeState.Loading -> {
                            Loading()
                        }

                        HomeState.Error -> {
                            CatalogMessage("Can’t reach Plex.", retry = onRetry)
                        }

                        HomeState.Empty -> {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                PlayerText(
                                    emptyMessage ?: "Nothing to watch on this server yet.",
                                    style = PlayerTheme.type.bodyLarge,
                                )
                                ButtonGroup(
                                    listOfNotNull(
                                        ButtonAction("Refresh", onRetry),
                                        onSwitchServer?.let { ButtonAction("Switch server", it) },
                                    ),
                                )
                            }
                        }

                        is HomeState.Hubs -> {
                            current?.let { Hero(it) }
                        }
                    }
                },
                rows =
                    if (hubs.isEmpty()) {
                        null
                    } else {
                        {
                            Rows(
                                hubs = hubs,
                                layout = layout,
                                restore = restore,
                                artwork = artwork,
                                cacheOnly = cacheOnly,
                                onCardDraw = onCardDraw,
                                onFocus = { key, image ->
                                    focused = key
                                    poster = image
                                },
                                onOpenTitle = onOpenTitle,
                                onResume = onResume,
                            )
                        }
                    },
            )
        }
    }
}

private fun Title.heading() =
    when (val kind = kind) {
        is TitleKind.Episode -> kind.show.takeIf { it.isNotBlank() }
        is TitleKind.Season -> kind.show.takeIf { it.isNotBlank() }
        else -> null
    } ?: name

private fun minutes(ms: Long): String {
    val total = ms / 60_000
    return if (total >= 60) "${total / 60} h ${total % 60} min" else "$total min"
}

/** Year, episode number and running time, whichever the title has. */
private fun Title.meta(): String {
    fun count(size: Int) = if (size == 1) "1 title" else "$size titles"

    fun TitleKind.Episode.caption() = if (season == null || episode == null) name else "S$season E$episode · $name"

    val info =
        when (val kind = kind) {
            is TitleKind.Movie -> kind.year?.toString()
            is TitleKind.Show -> kind.year?.toString()
            is TitleKind.Episode -> kind.caption()
            is TitleKind.Season -> name
            is TitleKind.Collection -> count(kind.size)
            is TitleKind.Playlist -> count(kind.size)
            TitleKind.Other -> null
        }
    if (durationMs <= 0) return info.orEmpty()
    return if (info == null) minutes(durationMs) else "$info · ${minutes(durationMs)}"
}

private fun Title.remaining(): String? =
    if (offsetMs in 1 until durationMs) "${minutes(durationMs - offsetMs)} left" else null

@Composable
private fun Hero(
    title: Title,
    modifier: Modifier = Modifier,
) {
    Column(modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PlayerText(title.heading(), style = PlayerTheme.type.hero, maxLines = 2)
        PlayerText(title.meta(), color = PlayerTheme.colors.onSurfaceVariant, maxLines = 1)
        title.summary?.let {
            PlayerText(it, color = PlayerTheme.colors.onSurfaceVariant, maxLines = 3)
        }
    }
}

private val RowsHeight = 250.dp
private val WideWidth = 246.dp
private val PosterWidth = 96.dp

@Composable
private fun Rows(
    hubs: List<Hub>,
    layout: HomeLayout,
    restore: String?,
    artwork: (Artwork, Int, Int) -> String?,
    cacheOnly: Boolean,
    onCardDraw: () -> Unit,
    onFocus: (Pair<String, String>, ImageBitmap?) -> Unit,
    onOpenTitle: (Title) -> Unit,
    onResume: (Title) -> Unit,
) {
    var focused by remember { mutableStateOf<Pair<String, String>?>(null) }
    var rowsHaveFocus by remember { mutableStateOf(false) }
    // A narrower viewport can dispose the focused card before it can request to be revealed.
    val window = LocalWindowInfo.current.containerSize
    val resizeTarget = remember(window) { focused.takeIf { rowsHaveFocus } }
    val (targetHub, target) =
        remember(hubs, restore, resizeTarget) {
            if (resizeTarget != null) {
                val (row, id) = resizeTarget
                val index = hubs.indexOfFirst { hub -> hub.id == row && hub.titles.any { it.id == id } }
                if (index >= 0) return@remember index to id
            }
            if (restore != null) {
                val index = hubs.indexOfFirst { hub -> hub.titles.any { it.id == restore } }
                if (index >= 0) return@remember index to restore
            }
            0 to
                hubs
                    .first()
                    .titles
                    .first()
                    .id
        }
    val requester = remember { FocusRequester() }
    var placed by remember(window) { mutableStateOf(focused != null && resizeTarget == null) }
    // Scroll to restore focus on entry only. Stable keys preserve scroll and focus during refresh.
    val column = rememberLazyListState(initialFirstVisibleItemIndex = targetHub)
    LaunchedEffect(targetHub, window) { if (!placed) column.scrollToItem(targetHub) }
    LazyColumn(
        state = column,
        modifier = Modifier.rowsHeight(RowsHeight).onFocusChanged { rowsHaveFocus = it.hasFocus }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(hubs, key = { _, hub -> hub.id }) { hubIndex, hub ->
            val wide = layout.shelf(hub.id).wide
            val rowPadding = if (wide) 9.dp else 14.dp
            val cardBottom =
                with(LocalDensity.current) {
                    rowPadding.roundToPx() + (if (wide) WideWidth * 9 / 16 else PosterWidth * 3 / 2).roundToPx()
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
                PlayerText(
                    hub.name,
                    Modifier.onSizeChanged { headingHeight = it.height },
                    style = PlayerTheme.type.title,
                    maxLines = 1,
                )
                val targetIndex = if (hubIndex == targetHub) hub.titles.indexOfFirst { it.id == target } else 0
                val row = rememberLazyListState(initialFirstVisibleItemIndex = targetIndex)
                if (hubIndex ==
                    targetHub
                ) {
                    LaunchedEffect(targetIndex, window) { if (!placed) row.scrollToItem(targetIndex) }
                }
                val bleed = rowBleed
                // Leave room for the wide card's 10% focus lift and border at both ends.
                val endPadding = if (wide && focusRoom > 0.dp) 15.dp else focusRoom
                LazyRow(
                    state = row,
                    modifier = Modifier.bleed(bleed).frostedEdges(row).drawWithContent { if (showCards) drawContent() },
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding =
                        PaddingValues(
                            start = endPadding + bleed,
                            end = endPadding + bleed,
                            bottom = if (wide) 7.dp else rowPadding,
                        ),
                ) {
                    itemsIndexed(hub.titles, key = { _, title -> title.id }) { _, title ->
                        val isTarget = hubIndex == targetHub && title.id == target
                        val card = remember(hub.id, title.id) { hub.id to title.id }
                        var image by remember { mutableStateOf<ImageBitmap?>(null) }
                        val art =
                            if (wide) {
                                title.still ?: title.backdrop ?: title.poster
                            } else {
                                title.poster
                                    ?: title.still
                            }
                        TitleCard(
                            title = title,
                            wide = wide,
                            url =
                                remember(art, wide, artwork) {
                                    art?.let { if (wide) artwork(it, 448, 252) else artwork(it, 288, 432) }
                                },
                            onOpen = { onOpenTitle(title) },
                            onResume =
                                if (hub.id == CONTINUE_WATCHING &&
                                    (title.kind is TitleKind.Movie || title.kind is TitleKind.Episode)
                                ) {
                                    { onResume(title) }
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
                                onFocus(card, image)
                            },
                            onImage = {
                                image = it
                                if (focused == card) onFocus(card, it)
                            },
                            focusModifier = if (isTarget) Modifier.focusRequester(requester) else Modifier,
                        )
                        if (isTarget) LaunchedEffect(window) { if (!placed) placed = requester.requestFocus() }
                    }
                }
            }
        }
    }
}

/** Format is independent of the Continue Watching play action. */
@Composable
private fun TitleCard(
    title: Title,
    wide: Boolean,
    url: String?,
    onOpen: () -> Unit,
    onResume: (() -> Unit)?,
    onFocus: () -> Unit,
    onImage: (ImageBitmap) -> Unit,
    cacheOnly: Boolean,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
) {
    val width: Dp = if (wide) WideWidth else PosterWidth
    val heading = title.heading()
    val resumable = onResume != null
    val caption = remember(title, resumable) { if (resumable) title.remaining() ?: title.meta() else title.meta() }
    // The focus target is just the image. Reveal its lift and both caption lines as one unit.
    val reveal = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    if (focused && !wide) {
        // The focus scale and border draw outside the poster's measured width.
        val room = with(LocalDensity.current) { focusRoom.toPx() }
        LaunchedEffect(bounds, room) {
            reveal.bringIntoView(Rect(-room, 0f, bounds.width + room, bounds.height.toFloat()))
        }
    }
    Column(
        Modifier
            .bringIntoViewRequester(reveal)
            .onSizeChanged { bounds = it }
            .then(modifier)
            .width(width),
    ) {
        MediaCard(
            onClick = onResume ?: onOpen,
            onLongClick = if (onResume != null) onOpen else null,
            modifier =
                focusModifier
                    .fillMaxWidth()
                    .semantics {
                        val action = if (onResume == null) "" else "Play, hold for Details, "
                        contentDescription = "$action$heading, $caption"
                    }.onFocusChanged {
                        focused = it.isFocused
                        if (focused) onFocus()
                    },
            aspectRatio = if (wide) 16f / 9f else 2f / 3f,
        ) {
            Box(Modifier.fillMaxSize().background(PlayerTheme.colors.primaryContainer)) {
                PlayerText(
                    heading,
                    Modifier.padding(10.dp).clearAndSetSemantics {},
                    // A single word wider than the card breaks at a syllable instead of its last letter.
                    style = PlayerTheme.type.label.copy(hyphens = Hyphens.Auto),
                    color = PlayerTheme.colors.onPrimaryContainer,
                    maxLines = 3,
                )
                CatalogThumbnail(url, onImage, cacheOnly = cacheOnly)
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
                    Progress(
                        (title.offsetMs.toFloat() / title.durationMs).coerceIn(0f, 1f),
                        Modifier.align(Alignment.BottomCenter).padding(10.dp),
                    )
                }
            }
        }
        PlayerText(
            heading,
            Modifier.padding(top = if (wide) 6.5.dp else 8.dp).clearAndSetSemantics {},
            style = PlayerTheme.type.label,
            maxLines = 1,
        )
        PlayerText(
            caption,
            Modifier.clearAndSetSemantics {},
            style = PlayerTheme.type.caption,
            color = PlayerTheme.colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun Progress(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(PlayerTheme.colors.onSurface.copy(alpha = 0.3f)),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(PlayerTheme.colors.primary))
    }
}
