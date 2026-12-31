package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogStill
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.FirstFrame
import com.sammykins.player.core.designsystem.LocalTitleMenu
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.RatingButton
import com.sammykins.player.core.designsystem.ResumeLine
import com.sammykins.player.core.designsystem.TitleHold
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.frostedEnd
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.holdable
import com.sammykins.player.core.designsystem.openingArtwork
import com.sammykins.player.core.designsystem.rememberCatalogStill
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.ceil

private val Title.timeLeft get() = durationMs - offsetMs.coerceAtLeast(0)

internal fun Title.fits(minutes: Long) = timeLeft in 1..minutes * 60_000

/** Each press admits at least one more title. Derive the steps from this shelf, not rounded runtime labels. */
@Composable
internal fun TimeHeading(
    hub: Hub,
    minutes: Long?,
    modifier: Modifier = Modifier,
    change: (Long?) -> Unit,
) {
    val steps =
        remember(hub) {
            hub.titles
                .map { it.timeLeft }
                .filter { it > 0 }
                .map { (it - 1) / 60_000 + 1 }
                .distinct()
                .sorted()
        }
    val length = if (minutes == null) "Any length" else "Up to $minutes min"
    // Until there's a limit the clock stands alone. A remote resting on it names it.
    var focused by remember { mutableStateOf(false) }
    val named = minutes != null || (focused && !touch())
    // Large text moves the button to its own line before a word in the name can break.
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerText(hub.name, Modifier.padding(end = 12.dp), style = PlayerTheme.type.shelf, maxLines = 2)
        if (steps.isNotEmpty() || minutes != null) {
            var choosing by remember { mutableStateOf(false) }
            FilterChip(
                length.takeIf { named },
                minutes != null,
                { choosing = true },
                Modifier.onFocusChanged { focused = it.isFocused },
                spokenLabel = length,
                icon = PlayerIcons.Clock,
                cue = Cue.Open,
                opens = true,
            )
            if (choosing) {
                PlayerDialog({ choosing = false }) {
                    ChoiceMenu("Time to watch", listOf(null) + steps, minutes, {
                        if (it == null) "Any length" else "Up to $it min"
                    }) {
                        choosing = false
                        change(it)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContinueWatching(
    titles: List<Title>,
    restore: ShelfPosition?,
    active: Boolean,
    cacheOnly: Boolean,
    artwork: (Artwork, Int, Int) -> String?,
    onOpen: (Title) -> Unit,
    onSeries: (Title) -> Unit,
    onResume: (Title) -> Unit,
    onSelection: (String, ImageBitmap?) -> Unit,
    modifier: Modifier = Modifier,
    firstFrame: FirstFrame? = null,
    requestFocus: (() -> Unit)? = null,
    removal: Removal? = null,
) {
    var picked by rememberSaveable { mutableStateOf(restore?.titleId) }
    val index = titles.indexOfFirst { it.cardId == picked }.takeIf { it >= 0 } ?: restore?.indexIn(titles) ?: 0
    val isTouch = touch()
    val density = LocalDensity.current
    val large = density.fontScale > 1.3f
    val select by rememberUpdatedState(onSelection)
    val placed by rememberUpdatedState(requestFocus)
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val narrow = maxWidth < 560.dp
        val shape = RoundedCornerShape(topStart = 32.dp, bottomStart = 32.dp, topEnd = 16.dp, bottomEnd = 16.dp)
        if (isTouch && narrow) {
            val pager = rememberPagerState(initialPage = index) { titles.size }
            val height = if (large) 350.dp else 296.dp
            val peek = if (large || titles.size == 1) 0.dp else maxWidth * 0.09f
            val width = maxWidth - peek
            LaunchedEffect(requestFocus != null) {
                if (placed != null && restore != null && pager.currentPage != index) pager.scrollToPage(index)
                placed?.invoke()
            }
            // The film just played joins in front of the first card. Turn to it unless the viewer has swiped on.
            val front = titles.first().cardId
            var opened by remember { mutableStateOf(front) }
            LaunchedEffect(front) {
                val old = titles.indexOfFirst { it.cardId == opened }
                opened = front
                if (old > 0 && pager.currentPage == old) pager.animateScrollToPage(0)
            }
            // The card leaves once the swipe settles. Any earlier and the pager lands one card too far.
            val cards by rememberUpdatedState(titles)
            LaunchedEffect(pager, removal) {
                snapshotFlow { pager.settledPage.takeUnless { pager.isScrollInProgress } }.collect { page ->
                    val leaving = removal?.title ?: return@collect
                    if (page != null && cards.getOrNull(page)?.cardId != leaving.cardId) removal.finish()
                }
            }
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxWidth().height(height),
                contentPadding = PaddingValues(end = peek),
                pageSpacing = 8.dp,
                key = { titles[it].cardId },
                flingBehavior =
                    PagerDefaults.flingBehavior(
                        pager,
                        pagerSnapDistance = PagerSnapDistance.atMost(titles.size),
                    ),
            ) { page ->
                val title = titles[page]
                val source = remember(title, artwork) { title.thumbnail(true, artwork) }
                var bitmap by remember(source) { mutableStateOf<ImageBitmap?>(null) }
                val selected = pager.currentPage == page
                val settled by remember(pager, page) {
                    derivedStateOf { !pager.isScrollInProgress && pager.settledPage == page }
                }
                if (selected) {
                    LaunchedEffect(title.cardId, source, active, page) {
                        if (pager.currentPage != page) return@LaunchedEffect
                        if (picked != title.cardId) {
                            if (picked != null || active) select(title.cardId, null)
                            picked = title.cardId
                        }
                        if (active) {
                            snapshotFlow { bitmap }.collect {
                                if (pager.currentPage == page) select(title.cardId, it)
                            }
                        }
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .background(PlayerTheme.colors.primaryContainer)
                        .holdable(continueMenu(title, removal).takeIf { settled }),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    CatalogThumbnail(
                        source,
                        { bitmap = it },
                        Modifier.openingArtwork(
                            firstFrame.takeIf { selected },
                            title.cardId,
                            expanded = true,
                        ) { bitmap },
                        cacheOnly = cacheOnly,
                    )
                    ContinueOverlay(
                        title,
                        width,
                        height,
                        onOpen = { if (settled) onOpen(it) },
                        onSeries = { if (settled) onSeries(it) },
                        onResume = { if (settled) onResume(it) },
                        settled = settled,
                        removal = removal,
                    ) { _ ->
                        Modifier.focusProperties { canFocus = settled }.graphicsLayer {
                            val distance = abs(pager.getOffsetDistanceInPages(page)).coerceAtMost(1f)
                            alpha = 1f - distance
                            scaleX = 1f - 0.35f * distance
                            scaleY = scaleX
                        }
                    }
                }
            }
            return@BoxWithConstraints
        }
        val current = titles[index]
        val playable = current.kind is TitleKind.Movie || current.kind is TitleKind.Episode
        var returnToInfo by rememberSaveable { mutableStateOf<String?>(null) }
        val hasMenu = continueMenu(current, removal) != null
        val play = remember { FocusRequester() }
        val info = remember { FocusRequester() }
        val more = remember { FocusRequester() }
        val feedback = PlayerTheme.feedback
        val owner = LocalWindowInfo.current
        val window = owner.containerSize
        val reveal = remember { BringIntoViewRequester() }
        var focused by remember { mutableStateOf(false) }
        var infoFocused by remember { mutableStateOf(false) }
        var moreFocused by remember { mutableStateOf(false) }
        // The TV pivot follows the button on Down. Reveal the same full card as on Back.
        LaunchedEffect(focused, infoFocused, window) { if (focused) reveal.bringIntoView() }
        LaunchedEffect(focused, current.cardId) {
            if (focused) {
                val tag = "PlayerFocus"
                if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, "home")
            }
        }

        fun choose(
            title: Title,
            image: ImageBitmap? = null,
        ) {
            // Undo sits where Resume does on the next card.
            if (title.cardId != removal?.title?.cardId) removal?.finish()
            picked = title.cardId
            select(title.cardId, image)
        }

        fun neighbour(direction: Int) = titles[(index + direction + titles.size) % titles.size]

        val gestures =
            if (isTouch && titles.size > 1) {
                var drag by remember { mutableFloatStateOf(0f) }
                val distance = with(density) { 36.dp.toPx() }
                Modifier.draggable(
                    state = rememberDraggableState { drag += it },
                    orientation = Orientation.Horizontal,
                    onDragStarted = { drag = 0f },
                    onDragStopped = {
                        if (kotlin.math.abs(drag) > distance) {
                            choose(neighbour(if (drag < 0) 1 else -1))
                            feedback.play(Cue.Move)
                        }
                    },
                )
            } else {
                Modifier
            }
        val queue = remember(titles, index) { titles.drop(index + 1) + titles.take(index) }
        LaunchedEffect(requestFocus != null, window) {
            val markPlaced = placed ?: return@LaunchedEffect
            val target = if (playable && returnToInfo == current.cardId) info else play
            // Try immediately, but don't spend the entry request before the window owns focus.
            val granted = target.requestFocus()
            if (!granted || !owner.isWindowFocused) {
                snapshotFlow { owner.isWindowFocused }.first { it }
                withFrameNanos { }
            }
            if (focused || target.requestFocus()) {
                returnToInfo = null
                markPlaced()
            }
        }
        val book =
            isTouch && !large && maxWidth >= 630.dp &&
                window.height >= window.width * 0.92f && queue.isNotEmpty()
        val height =
            when {
                book -> 330.dp
                narrow -> 296.dp
                !isTouch -> if (maxWidth < 760.dp) 210.dp else 248.dp
                else -> (maxWidth * 0.31f).coerceIn(242.dp, 320.dp)
            } + if (large) 54.dp else 0.dp
        val width =
            when {
                book -> maxWidth * 0.425f
                narrow -> maxWidth * if (queue.isEmpty() || large) 1f else 0.91f
                large -> maxWidth * 0.73f
                else -> maxWidth * 0.58f
            }
        val edge = if (focused && !isTouch) Modifier.border(3.dp, PlayerTheme.colors.primary, shape) else Modifier
        val cardWidth = height * 0.7f
        val slots = (maxWidth - width) / (cardWidth + 8.dp)
        val visible = ceil(slots).toInt().coerceAtMost(queue.size)
        val motion = PlayerTheme.motionEnabled
        // Refill one position on either side when the poster colours settle. During rapid
        // repeats outside that window, prepare just the visible cards instead of a new batch.
        val settled =
            if (!isTouch && !motion && active && !cacheOnly && visible > 0) {
                val latestIndex = rememberUpdatedState(index)
                remember(titles, PlayerTheme.colors, latestIndex) { latestIndex.value }
                    .takeIf { abs(index - it) <= 1 }
            } else {
                null
            }
        val anchor = settled?.let { maxOf(0, it - 1) } ?: index
        val last = if (settled != null) settled + visible + 1 else index + visible
        val pool =
            remember(titles, anchor, last) {
                List(minOf(titles.size, last - anchor + 1)) { titles[(anchor + it) % titles.size] }
            }
        // The hero and the previews use the same still. Keep the request with the title while it's visible.
        val stills =
            if (isTouch || motion) {
                emptyMap()
            } else {
                val size = with(density) { IntSize(maxOf(width, cardWidth).roundToPx(), height.roundToPx()) }
                pool.associate { title ->
                    key(title.cardId) {
                        val source = remember(title, artwork) { title.thumbnail(true, artwork) }
                        title.cardId to rememberCatalogStill(source, size, cacheOnly)
                    }
                }
            }
        val hero = stills[current.cardId]
        Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .width(width)
                    .fillMaxHeight()
                    .bringIntoViewRequester(reveal)
                    .then(edge)
                    .clip(shape)
                    .stillBackground(hero)
                    .then(gestures)
                    .holdable(continueMenu(current, removal))
                    .onFocusChanged {
                        if (focused && !it.hasFocus && !isTouch && removal?.title != null) {
                            // The shelf stays beside the card that left for when the remote comes back.
                            choose(neighbour(1))
                            removal.finish()
                        }
                        focused = it.hasFocus
                    }.focusGroup()
                    .onPreviewKeyEvent {
                        val step =
                            when (it.key) {
                                Key.DirectionLeft -> -1
                                Key.DirectionRight -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                        // More is beside Series, so the arrows reach it from there. Down would add a press on every
                        // trip past this shelf.
                        val beside =
                            when {
                                step > 0 && infoFocused && hasMenu -> more
                                step < 0 && moreFocused -> info
                                else -> null
                            }
                        if (beside != null) {
                            if (it.type == KeyEventType.KeyDown) {
                                beside.requestFocus()
                                feedback.move(it)
                            }
                            return@onPreviewKeyEvent true
                        }
                        // At the first title Left must still be able to reach a navigation rail.
                        if (queue.isEmpty() || (step < 0 && index == 0)) return@onPreviewKeyEvent false
                        if (it.type == KeyEventType.KeyDown) {
                            val title = neighbour(step)
                            choose(title, stills[title.cardId]?.image)
                            feedback.move(it)
                        }
                        true
                    },
                contentAlignment = Alignment.BottomStart,
            ) {
                if (hero != null) {
                    if (active || focused) {
                        LaunchedEffect(current.cardId, hero) {
                            snapshotFlow { hero.image }.collect { select(current.cardId, it) }
                        }
                    }
                    CatalogThumbnail(
                        hero,
                        Modifier.openingArtwork(firstFrame, current.cardId, expanded = true) { hero.image },
                    )
                } else {
                    val url = remember(current, artwork) { current.thumbnail(true, artwork) }
                    val still: @Composable (String?) -> Unit = { source ->
                        // Reversing a crossfade reuses the outgoing picture without another Coil callback.
                        var image by remember(source) { mutableStateOf<ImageBitmap?>(null) }
                        val selected = source == url
                        if (selected && (active || focused)) {
                            LaunchedEffect(current.cardId, source) {
                                snapshotFlow { image }.collect { select(current.cardId, it) }
                            }
                        }
                        val frame = if (selected) firstFrame else null
                        CatalogThumbnail(
                            source,
                            { image = it },
                            Modifier.openingArtwork(frame, current.cardId, expanded = true) { image },
                            cacheOnly = cacheOnly,
                        )
                    }
                    if (motion) {
                        Crossfade(
                            url,
                            animationSpec = PlayerTheme.effects(),
                            label = "Continue Watching",
                            content = still,
                        )
                    } else {
                        still(url)
                    }
                }
                ContinueOverlay(
                    current,
                    width,
                    height,
                    onOpen = {
                        returnToInfo = it.cardId
                        onOpen(it)
                    },
                    onSeries = {
                        returnToInfo = it.cardId
                        onSeries(it)
                    },
                    onResume = onResume,
                    // Undo takes this button's place.
                    beforeRemove = { play.requestFocus() },
                    removal = removal,
                ) { button ->
                    when (button) {
                        CardButton.Primary -> {
                            Modifier.focusRequester(play).focusProperties {
                                if (playable && removal?.title == null) down = info
                            }
                        }

                        CardButton.Link -> {
                            Modifier
                                .focusRequester(info)
                                .onFocusChanged { infoFocused = it.isFocused }
                                .focusProperties { up = play }
                        }

                        CardButton.More -> {
                            Modifier
                                .focusRequester(more)
                                .onFocusChanged { moreFocused = it.isFocused }
                                .focusProperties { up = play }
                        }
                    }
                }
            }
            if (book) {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = index)
                LaunchedEffect(index) { list.animateScrollToItem((index - 1).coerceAtLeast(0)) }
                LazyColumn(
                    Modifier.weight(1f).frostedEdges(list, vertical = true),
                    state = list,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(titles, key = Title::cardId) { title ->
                        val here = title.cardId == current.cardId
                        val ring =
                            if (here) {
                                Modifier.border(2.dp, PlayerTheme.colors.primary, RoundedCornerShape(16.dp))
                            } else {
                                Modifier
                            }
                        WideRow(
                            onClick = { if (!here) choose(title) },
                            modifier = ring,
                            onLongClick = continueMenu(title, removal) { choose(title) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.width(86.dp).height(54.dp).clip(RoundedCornerShape(12.dp))) {
                                    CatalogThumbnail(title.thumbnail(true, artwork), {}, cacheOnly = cacheOnly)
                                }
                                QueueLabel(title)
                            }
                        }
                    }
                }
            } else if (queue.isNotEmpty() && width < this@BoxWithConstraints.maxWidth) {
                val picture: @Composable (Title, CatalogStill?) -> Unit = { title, still ->
                    Box(
                        Modifier.fillMaxSize().stillBackground(still),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        if (still != null) {
                            CatalogThumbnail(still)
                        } else {
                            val thumbnail = remember(title, artwork) { title.thumbnail(true, artwork) }
                            CatalogThumbnail(thumbnail, {}, cacheOnly = cacheOnly)
                        }
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.95f)),
                                ),
                            ),
                        )
                        QueueLabel(title, Modifier.padding(14.dp), Color.White)
                    }
                }
                if (isTouch) {
                    val row = rememberLazyListState()
                    LaunchedEffect(current.cardId) { row.scrollToItem(0) }
                    if (!cacheOnly) {
                        PrefetchArtwork(
                            row,
                            aspectRatio = 0.7f,
                        ) { queue.getOrNull(it)?.thumbnail(true, artwork) }
                    }
                    LazyRow(
                        Modifier.weight(1f).frostedEdges(row),
                        state = row,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(queue, key = Title::cardId) { title ->
                            MediaCard(
                                onClick = { choose(title) },
                                onLongClick = continueMenu(title, removal) { choose(title) },
                                modifier = Modifier.width(cardWidth),
                                aspectRatio = 0.7f,
                                cue = Cue.Move,
                            ) { picture(title, null) }
                        }
                    }
                } else {
                    // Measure the reserve, but place only visible cards so hidden previews can't be selected.
                    val previews = if (settled != null) pool else queue.take(visible)
                    val first = if (settled != null) index - anchor + 1 else 0
                    val crop = if (queue.size > slots) Modifier.frostedEnd() else Modifier
                    Layout(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clipToBounds()
                                .then(crop),
                        content = {
                            previews.forEach { title ->
                                key(title.cardId) {
                                    val still = stills[title.cardId]
                                    Box(
                                        Modifier
                                            .width(cardWidth)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(12.dp))
                                            .semantics(mergeDescendants = true) {
                                                onClick {
                                                    choose(title, still?.image)
                                                    feedback.play(Cue.Move)
                                                    true
                                                }
                                            },
                                    ) { picture(title, still) }
                                }
                            }
                        },
                    ) { children, constraints ->
                        val sizes = constraints.copy(minWidth = 0, maxWidth = Int.MAX_VALUE)
                        val cells = children.map { it.measure(sizes) }
                        val step = cardWidth.roundToPx() + 8.dp.roundToPx()
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            repeat(visible) { cells[(first + it) % cells.size].placeRelative(it * step, 0) }
                        }
                    }
                }
            }
        }
    }
}

private enum class CardButton { Primary, Link, More }

/** The menu for a card on Continue Watching, or null while it is leaving or where the app has no menu. */
@Composable
internal fun continueMenu(
    title: Title,
    removal: Removal?,
    linked: Boolean = false,
    beforeRemove: () -> Unit = {},
): (() -> Unit)? {
    val menu = LocalTitleMenu.current ?: return null
    if (removal?.title?.cardId == title.cardId || holdMenu(title) == null) return null
    val remove =
        removal?.let {
            {
                beforeRemove()
                it.start(title)
            }
        }
    return { menu(TitleHold(title, linked, remove = remove)) }
}

@Composable
private fun ContinueOverlay(
    current: Title,
    width: Dp,
    height: Dp,
    onOpen: (Title) -> Unit,
    onSeries: (Title) -> Unit,
    onResume: (Title) -> Unit,
    settled: Boolean = true,
    beforeRemove: () -> Unit = {},
    removal: Removal? = null,
    actionModifier: (CardButton) -> Modifier,
) {
    val removed = removal != null && removal.title?.cardId == current.cardId
    val isTouch = touch()
    val large = LocalDensity.current.fontScale > 1.3f
    // The focused button can stay put across titles. Read its target on click and in accessibility.
    val target by rememberUpdatedState(current)
    val open by rememberUpdatedState(onOpen)
    val series by rememberUpdatedState(onSeries)
    val hold by rememberUpdatedState(continueMenu(current, removal, beforeRemove = beforeRemove))
    val more by rememberUpdatedState(continueMenu(current, removal, linked = true, beforeRemove = beforeRemove))
    val hasMenu = hold != null
    val playable = current.kind is TitleKind.Movie || current.kind is TitleKind.Episode
    val hasSeries = (current.kind as? TitleKind.Episode)?.showTitleId != null
    // An open fold's card has no room for three buttons with an icon on each.
    val narrow = isTouch && width < 320.dp
    val label =
        when {
            removed -> "Undo"
            !playable -> "Details"
            current.offsetMs in 1 until current.durationMs -> "Resume"
            else -> "Play"
        }
    val primary =
        remember(label, playable, hasMenu, onResume, removal) {
            if (removed) {
                return@remember ButtonAction(label, { removal.undo() }, PlayerIcons.Undo, primary = true)
            }
            ButtonAction(
                label,
                { if (playable) onResume(target) else open(target) },
                if (playable) PlayerIcons.Play else PlayerIcons.Info,
                primary = true,
                onLongClick = if (hasMenu) ({ hold?.invoke() }) else null,
                cue = if (playable) Cue.Tap else Cue.Open,
            )
        }
    val primaryFocus =
        remember(label, playable, actionModifier) {
            actionModifier(CardButton.Primary).semantics {
                contentDescription =
                    if (removed) {
                        "Undo, removed ${target.heading()} from Continue Watching"
                    } else {
                        "$label ${target.heading()}, ${target.meta()}"
                    }
            }
        }
    val linkFocus =
        remember(actionModifier, hasSeries) {
            actionModifier(CardButton.Link).semantics {
                contentDescription =
                    if (hasSeries) "Go to series, ${target.heading()}" else "Details for ${target.heading()}"
            }
        }
    val moreFocus =
        remember(actionModifier) {
            actionModifier(CardButton.More).semantics {
                contentDescription = "More actions for ${target.heading()}"
            }
        }
    val actions =
        remember(primary, isTouch, narrow, hasMenu, hasSeries) {
            if (!playable || removed) return@remember listOf(primary)
            val link =
                if (hasSeries) {
                    ButtonAction("Series", { series(target) }, PlayerIcons.List.takeUnless { narrow }, cue = Cue.Open)
                } else {
                    ButtonAction("Details", { open(target) }, PlayerIcons.Info.takeUnless { narrow }, cue = Cue.Open)
                }
            val menu =
                if (hasMenu) {
                    ButtonAction("More", { more?.invoke() }, PlayerIcons.More, iconOnly = true, cue = Cue.Open)
                } else {
                    null
                }
            if (isTouch) listOfNotNull(menu, link, primary) else listOfNotNull(primary, link, menu)
        }
    val bottom = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))
    val side = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.67f), Color.Transparent))
    val compact = width < 410.dp || height < 230.dp
    val padding = if (compact || large) 16.dp else 24.dp
    Column(
        Modifier
            .fillMaxSize()
            .background(bottom)
            .background(side)
            .then(if (removed) Modifier.background(Color.Black.copy(alpha = 0.5f)) else Modifier)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val meta =
                when {
                    removed -> "Removed"
                    removal != null && removal.failed == current.cardId -> "Couldn’t remove this"
                    else -> current.meta()
                }
            PlayerText(meta, style = PlayerTheme.type.label, maxLines = 1, color = Color.White)
            val style =
                when {
                    large -> PlayerTheme.type.headline
                    compact -> PlayerTheme.type.hero
                    else -> PlayerTheme.type.feature
                }
            PlayerText(current.heading(), style = style, color = Color.White, maxLines = 2)
        }
        if (!removed) {
            ResumeLine(current.offsetMs, current.durationMs, Modifier.widthIn(max = 326.dp).padding(vertical = 6.dp))
        }
        val controls = if (settled) Modifier else Modifier.clearAndSetSemantics {}
        ButtonGroup(actions, controls.align(if (isTouch) Alignment.End else Alignment.Start), tight = isTouch) { i ->
            when {
                actions[i].primary -> primaryFocus
                actions[i].iconOnly -> moreFocus
                else -> linkFocus
            }
        }
    }
}

@Composable
private fun Modifier.stillBackground(still: CatalogStill?): Modifier {
    val colour = PlayerTheme.colors.primaryContainer
    if (still == null) return background(colour)
    return drawBehind { if (still.image?.hasAlpha != false) drawRect(colour) }
}

@Composable
private fun QueueLabel(
    title: Title,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        PlayerText(title.heading(), style = PlayerTheme.type.title, color = color, maxLines = 2)
        val remaining =
            if (title.offsetMs in
                1 until title.durationMs
            ) {
                title.caption("${time(title.timeLeft + 999)} left")
            } else {
                title.meta()
            }
        PlayerText(remaining, style = PlayerTheme.type.caption, color = color, maxLines = 2)
        if (title.offsetMs in 1 until title.durationMs) MediaProgress(title.offsetMs.toFloat() / title.durationMs)
    }
}
