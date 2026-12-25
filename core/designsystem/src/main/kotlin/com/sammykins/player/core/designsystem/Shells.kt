package com.sammykins.player.core.designsystem

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositeShader
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Home, Library and Search always lead the catalogue, and pinned destinations follow them. Keep the provider's
// original indices for routing.
private const val MORE_INDEX = 3
private val More = NavDestination("More", PlayerIcons.More)

@Composable
fun ScreenShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectedFocus: FocusRequester = remember { FocusRequester() },
    /** Sits beside the name in the Backdrop layout's bar. */
    leading: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Back from there goes Home.
    var leaving by rememberSaveable { mutableStateOf(false) }
    val bar = remember(destinations) { destinations.indices.filter { it < MORE_INDEX || destinations[it].pinned } }
    val tabs =
        remember(destinations) {
            bar.map(destinations::get) + listOfNotNull(More.takeIf { destinations.size > MORE_INDEX })
        }
    val current = bar.indexOf(selected).takeIf { it >= 0 } ?: tabs.lastIndex
    BackHandler(enabled = !touch() && destinations.getOrNull(selected)?.backToMore == true) {
        leaving = true
        expanded = true
    }
    NavigationShell(tabs, current, { index ->
        if (index in bar.indices) {
            onSelect(bar[index])
        } else {
            leaving = false
            expanded = true
        }
    }, selectedFocus, modifier, leading, content)
    if (expanded && destinations.size > MORE_INDEX) {
        MoreMenu(
            destinations.drop(MORE_INDEX),
            selected - MORE_INDEX,
            onDismiss = {
                expanded = false
                if (leaving) onSelect(0)
            },
            onSelect = {
                expanded = false
                onSelect(it + MORE_INDEX)
            },
        )
    }
}

@Composable
private fun NavigationShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    selectedFocus: FocusRequester,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (touch()) {
        PlayerBackground(modifier) { TouchScreenShell(destinations, selected, onSelect, content = content) }
        return
    }
    // Focus entering the navigation lands on the current tab. A page opened from a tab with nothing of its
    // own to focus, such as an empty Downloads, keeps focus there instead of on the first tab.
    var navFocused by remember { mutableStateOf(false) }
    var currentFocused by remember { mutableStateOf(false) }
    val navModifier = Modifier.onFocusChanged { navFocused = it.hasFocus }.focusRestorer(selectedFocus)
    LaunchedEffect(Unit) {
        // Focus that first arrives here by D-pad comes through the restorer, so it is already on the current
        // tab; anything else is the page's default focus.
        snapshotFlow { navFocused }.first { it }
        if (!currentFocused) selectedFocus.requestFocus()
    }
    // The rail names the focused destination beside itself, so it tracks which one that is and where it sits.
    var focusedNav by remember { mutableStateOf<String?>(null) }
    val navPlaces = remember { mutableMapOf<String, LayoutCoordinates>() }
    val nav: @Composable (Boolean) -> Unit = { labelled ->
        destinations.forEachIndexed { index, destination ->
            val label = destination.label
            // Pinning adds an item before More. More keeps the focus it had.
            key(label) {
                NavItem(
                    destination,
                    selected = index == selected,
                    onClick = { onSelect(index) },
                    labelled = labelled,
                    modifier =
                        (
                            if (index == selected) {
                                Modifier.focusRequester(selectedFocus).onFocusChanged { currentFocused = it.isFocused }
                            } else {
                                Modifier
                            }
                        ).onFocusChanged {
                            if (it.isFocused) {
                                focusedNav = label
                            } else if (focusedNav == label) {
                                focusedNav = null
                            }
                        }.onPlaced { navPlaces[label] = it },
                )
            }
        }
    }
    val rail: @Composable () -> Unit = {
        NavRail(
            focused =
                focusedNav?.let { label -> navPlaces[label]?.let { label to it } },
            modifier = navModifier,
        ) { nav(false) }
    }
    // Preserve scroll and selection when Settings changes layout in place.
    val currentPage by rememberUpdatedState(content)
    val page = remember { movableContentOf { currentPage() } }
    val source =
        when {
            !LocalGlass.current -> {
                null
            }

            LocalLayout.current == Layout.TonalRail -> {
                if (LocalLiveBlur.current) {
                    val state = rememberHazeState()
                    remember(state) { GlassSource.Live(state) }
                } else {
                    null
                }
            }

            else -> {
                val layer = rememberGraphicsLayer()
                remember(layer) { GlassSource.Still(layer) }
            }
        }
    CompositionLocalProvider(LocalGlassSource provides source) {
        PlayerBackground(modifier) {
            when (LocalLayout.current) {
                Layout.Backdrop -> {
                    BackdropShell(page, destinations.size, leading) { labelled ->
                        Row(
                            navModifier.actionScroll().padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) { nav(labelled) }
                    }
                }

                Layout.TonalRail -> {
                    RailShell(rail, false, page)
                }

                Layout.Floating -> {
                    RailShell(rail, true, page)
                }
            }
        }
    }
}

/**
 * The player: [video] with a [dock] of controls shown while [dockVisible], and an optional [sheet],
 * such as audio and subtitle tracks, at the trailing edge. The dock sits on a scrim that fades the
 * bottom of the picture, so no slab covers the film; the dock's own toolbar is its only surface.
 * Floating, for glasses, keeps the video filling the display and narrows the dock to the centre.
 * [corner] sits in the bottom trailing corner over the film, such as a skip button. A [notice],
 * such as why playback failed, sits centred over the film, above everything else.
 * [onTouchClose] adds a close button to the touch controls. [hiddenControls] takes focus while the
 * dock is hidden. It sits under every button, because Compose drops covered nodes from accessibility.
 */
@Composable
fun PlayerShell(
    dockVisible: Boolean,
    video: @Composable () -> Unit,
    dock: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    sheet: (@Composable () -> Unit)? = null,
    corner: @Composable () -> Unit = {},
    gestures: PlayerGestures? = null,
    notice: (@Composable () -> Unit)? = null,
    onTouchClose: (() -> Unit)? = null,
    videoOnly: Boolean = false,
    touchLocked: Boolean = false,
    onTouchLockChange: ((Boolean) -> Unit)? = null,
    onCast: (() -> Unit)? = null,
    overlay: (@Composable () -> Unit)? = null,
    onPictureInPicture: (() -> Unit)? = null,
    hiddenControls: (@Composable () -> Unit)? = null,
    skipTimeline: @Composable () -> Unit = {},
    /** A touch screen stays on, except while the player waits for someone who may have left. */
    keepAwake: Boolean = true,
) {
    val profile = LocalDisplayProfile.current
    val floating = LocalLayout.current == Layout.Floating
    // Movable, so the video surface survives a layout change instead of being recreated.
    val currentOverlay by rememberUpdatedState(overlay)
    val movableVideo =
        remember(video) {
            movableContentOf {
                video()
                currentOverlay?.let { content ->
                    val padding =
                        if (touch()) {
                            Modifier
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .padding(16.dp)
                                .padding(start = if (dockPinned()) 56.dp else 0.dp)
                        } else {
                            val display = LocalDisplayProfile.current
                            Modifier.padding(display.safeHorizontal, display.safeVertical)
                        }
                    Box(Modifier.fillMaxSize().then(padding)) { content() }
                }
            }
        }
    if (touch()) {
        TouchPlayerShell(
            dockVisible,
            movableVideo,
            dock,
            modifier,
            sheet,
            corner,
            gestures,
            notice,
            onTouchClose,
            videoOnly,
            touchLocked,
            onTouchLockChange,
            onCast,
            onPictureInPicture,
            hiddenControls,
            keepAwake,
        )
        return
    }
    Box(modifier.fillMaxSize()) {
        movableVideo()
        hiddenControls?.invoke()
        if (gestures != null && !videoOnly) {
            SkipOverlay(gestures.skips, skipTimeline, timelineVisible = !dockVisible)
        }
        AnimatedVisibility(
            visible = dockVisible,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            enter = slideInVertically(PlayerTheme.defaultSpatial()) { it / 4 } + fadeInFocused(),
            exit = slideOutVertically(PlayerTheme.defaultSpatial()) { it / 4 } + fadeOut(PlayerTheme.effects()),
        ) {
            DockScrim(floating, dock)
        }
        if (sheet != null) {
            Popover(Modifier.align(Alignment.CenterEnd).offset(x = -profile.safeHorizontal), sheet)
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical),
        ) { corner() }
        if (notice != null) Popover(Modifier.align(Alignment.Center), notice)
    }
}

/** What an arrow key skipped, at the side of the film, with where that landed on a [timeline] at its foot. */
@Composable
fun SkipOverlay(
    skips: SkipSignal,
    timeline: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    timelineVisible: Boolean = true,
) {
    Box(modifier.fillMaxSize()) {
        SkipAmount(skips, 1_500)
        AnimatedVisibility(
            visible = timelineVisible && skips.current != null,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            enter = fadeIn(PlayerTheme.effects()),
            exit = fadeOut(PlayerTheme.effects()),
        ) {
            DockScrim(LocalLayout.current == Layout.Floating, timeline)
        }
    }
}

/** Darkens the foot of the film behind the dock or the skip timeline, inside the safe area. */
@Composable
private fun DockScrim(
    floating: Boolean,
    content: @Composable () -> Unit,
) {
    val profile = LocalDisplayProfile.current
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                ScrimGradient,
            ).padding(
                start = profile.safeHorizontal,
                end = profile.safeHorizontal,
                bottom = profile.safeVertical,
                top = 96.dp,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Box(if (floating) Modifier.widthIn(max = FloatingDockWidth) else Modifier.fillMaxWidth()) { content() }
        }
    }
}

private val FloatingDockWidth = 720.dp
private val Scrim = Color.Black.copy(alpha = 0.8f)
internal val ScrimGradient =
    Brush.verticalGradient(
        0f to Color.Transparent,
        0.4f to Scrim.copy(alpha = 0.55f),
        1f to Scrim,
    )

/** Room added to the page's own margins at the sides and top of the hero, where its edge colours show. */
private val heroBorder
    @Composable get(): Dp =
        when {
            // Black around the picture, so a wider margin would only shrink it.
            LocalDisplayProfile.current == DisplayProfile.Glasses -> 0.dp

            !touch() -> 24.dp

            compactWidth() -> 12.dp

            else -> 20.dp
        }

/** Where a title's rows start on a TV: under the hero's words, the only edge there is to line up with. */
val detailInset: Dp
    @Composable get() = if (touch()) 12.dp else heroBorder + 22.dp

/**
 * Tall enough to show the picture above the words, but the next row still peeks in below. The border comes out of
 * the picture, so that row stays put.
 */
private val heroHeight
    @Composable get(): Dp {
        val window = LocalWindowInfo.current.containerDpSize.height
        val room =
            when {
                LocalDisplayProfile.current == DisplayProfile.Glasses -> 350.dp
                !touch() -> 420.dp.coerceAtMost(window * 0.78f).coerceAtLeast(260.dp)
                else -> (if (compactWidth()) 560.dp else 470.dp).coerceAtMost(window * 0.62f).coerceAtLeast(326.dp)
            }
        return room - heroBorder
    }

/** The window's width by the hero's usual height, known before a title's details have loaded. */
@Composable
internal fun heroPixels(): IntSize {
    val height = with(LocalDensity.current) { heroHeight.roundToPx() }
    return IntSize(LocalWindowInfo.current.containerSize.width, height)
}

/**
 * The still belongs to the title block. It scrolls away before the cast and related shelves. [top] sits in its
 * top corner and [content] at its foot. Inside a [DetailShell], the background takes its colours from the edges.
 */
@Composable
fun DetailHero(
    artwork: @Composable () -> Unit,
    top: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val profile = LocalDisplayProfile.current
    val compact = touch() && compactWidth()
    val border = heroBorder
    val edges = LocalHeroEdges.current ?: remember { HeroEdges() }
    val whole = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    // A remote scrolls just far enough to show the focused button, which would leave the picture cut off.
    if (focused && !touch()) LaunchedEffect(whole) { whole.bringIntoView() }
    Box(
        modifier
            .fillMaxWidth()
            .bringIntoViewRequester(whole)
            .padding(start = border, top = border, end = border)
            .onFocusChanged { focused = it.hasFocus }
            .onGloballyPositioned(edges::place),
    ) {
        // One layer, so the rounded corners blend once. Clipping each part leaves a thin line around them.
        Box(
            Modifier.matchParentSize().graphicsLayer {
                shape = RoundedCornerShape(HeroCorner)
                clip = true
                compositingStrategy = CompositingStrategy.Offscreen
            },
        ) {
            Box(Modifier.matchParentSize().background(PlayerTheme.colors.surface))
            Box(Modifier.matchParentSize().artworkSource()) { artwork() }
            Box(Modifier.matchParentSize().drawBehind { heroShade(edges.words.toDp(), compact, profile) })
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = heroHeight)
                // A phone has no width to spare, so the border comes out of this and the words keep their lines.
                .padding(horizontal = if (compact) 22.dp - border else 22.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            top()
            Box(Modifier.onSizeChanged { edges.words = it.height }.padding(top = 12.dp)) { content() }
        }
    }
}

/**
 * Title detail has no navigation chrome. Keep its art and safe area on the same profile as Home.
 * On a touch screen the page is [touchContent], when given, with [actions] floating at the bottom end
 * under a right thumb. Under a remote the page is [content], which lays out its own buttons.
 */
@Composable
fun DetailShell(
    actions: List<ButtonAction>,
    touchContent: TouchDetailContent,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val source = if (LocalGlass.current) remember(layer) { GlassSource.Still(layer) } else null
    val edges = remember { HeroEdges() }
    CompositionLocalProvider(
        LocalGlassSource provides source,
        LocalHeroEdges provides edges,
        // The page's background isn't still once the hero's colours scroll over it.
        LocalStillPoster provides null,
    ) {
        Box(
            modifier.fillMaxSize().onPlaced {
                edges.page = it
                edges.pageWidth = it.size.width
            },
        ) {
            HeroHalo(edges)
            if (touch()) {
                TouchDetailShell(actions, content = touchContent)
            } else {
                Box(Modifier.fillMaxSize().catalogInsets()) { content() }
            }
        }
    }
}

@Composable
fun ShelfskipMark(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(PlayerIcons.Shelfskip, null, Modifier.size(30.dp), tint = PlayerTheme.colors.primary)
        PlayerText("Shelfskip", style = PlayerTheme.type.title)
    }
}

@Composable
private fun BackdropShell(
    page: @Composable () -> Unit,
    count: Int,
    leading: (@Composable () -> Unit)?,
    tabs: @Composable (Boolean) -> Unit,
) {
    val profile = LocalDisplayProfile.current
    Column(Modifier.fillMaxSize().padding(profile.safeHorizontal, profile.safeVertical)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val labelled = maxWidth >= (66.dp + 60.dp * scale) * count
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val room = maxWidth
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        val mark = 54.dp + 82.dp * scale + if (leading == null) 0.dp else 140.dp * scale
                        if (labelled && room >= mark) ShelfskipMark()
                        leading?.invoke()
                    }
                }
                Panel(level = PanelLevel.High, shape = PanelShape.Pill) { tabs(labelled) }
                if (!labelled) Spacer(Modifier.weight(1f))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) { page() }
    }
}

@Composable
private fun RailShell(
    rail: @Composable () -> Unit,
    floating: Boolean,
    page: @Composable () -> Unit,
) {
    val profile = LocalDisplayProfile.current
    val inset = if (floating) profile.safeHorizontal else profile.safeHorizontal / 2
    val start = inset + 64.dp + if (floating) 20.dp else 24.dp
    val source = LocalGlassSource.current
    val layer = if (source is GlassSource.Live) Modifier.artworkSource() else Modifier
    Box(Modifier.fillMaxSize().padding(vertical = profile.safeVertical)) {
        Box(Modifier.fillMaxSize().padding(start = start, end = profile.safeHorizontal).then(layer)) {
            CompositionLocalProvider(LocalGlassSource provides (source as? GlassSource.Still), content = page)
        }
        Box(Modifier.align(Alignment.CenterStart).padding(start = inset)) { rail() }
    }
}

/**
 * The Tonal rail and Floating navigation: Material's vertical floating toolbar of round icon buttons,
 * thin whatever has focus. The [focused] destination's name shows in a pill beside the toolbar,
 * level with its button, over whatever is to the right, and goes when focus leaves the rail.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NavRail(
    focused: Pair<String, LayoutCoordinates>?,
    modifier: Modifier = Modifier,
    items: @Composable () -> Unit,
) {
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val fade = PlayerTheme.effects<Float>()
    Box(modifier.onPlaced { place = it }) {
        Panel(level = PanelLevel.High, shape = PanelShape.Pill) {
            VerticalFloatingToolbar(
                expanded = true,
                colors = FloatingToolbarDefaults.standardFloatingToolbarColors(Color.Transparent),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { items() }
            }
        }
        AnimatedContent(
            targetState = focused,
            // Placement follows the current button. Keeping the outgoing caption paints it on the new row.
            transitionSpec = { fadeIn(fade) togetherWith ExitTransition.None },
            contentKey = { it?.first },
            modifier =
                Modifier.layout { measurable, constraints ->
                    // Takes no room, so the rail stays as thin as its toolbar.
                    val label = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
                    layout(0, 0) {
                        val anchor = focused?.second?.takeIf { it.isAttached }
                        val rail = place?.takeIf { it.isAttached }
                        if (anchor != null && rail != null) {
                            val top = rail.localBoundingBoxOf(anchor)
                            label.place(
                                rail.size.width + RailLabelGap.roundToPx(),
                                (top.center.y - label.height / 2f).roundToInt(),
                            )
                        }
                    }
                },
        ) { target ->
            if (target != null) {
                val colors = MaterialTheme.colorScheme
                Box(
                    Modifier
                        .height(48.dp)
                        .background(colors.inverseSurface, Pill)
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerText(
                        target.first,
                        style = PlayerTheme.type.label,
                        color = colors.inverseOnSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private val RailLabelGap = 12.dp

/** Add this to the row's content padding and pass it to [bleed] to scroll to the window edge. */
val rowBleed: Dp
    @Composable get() = LocalRowBleed.current

/** Widens a row by [horizontal] on each side, past its parent's padding. */
fun Modifier.bleed(horizontal: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = horizontal.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = 2 * extra))
        layout(constraints.constrainWidth(placeable.width - 2 * extra), placeable.height) {
            placeable.place(-extra, 0)
        }
    }

@Composable
fun Modifier.panelScroll(state: ScrollState = rememberScrollState()): Modifier =
    frostedEdges(state, vertical = true).verticalScroll(state)

/** Up and Down on this control move [page] by half its height, for a page that can't take focus. */
@Composable
fun Modifier.remoteScroll(page: ScrollState): Modifier {
    val scope = rememberCoroutineScope()
    return onPreviewKeyEvent {
        val direction =
            when (it.key) {
                Key.DirectionDown -> if (page.canScrollForward) 1 else return@onPreviewKeyEvent false
                Key.DirectionUp -> if (page.canScrollBackward) -1 else return@onPreviewKeyEvent false
                else -> return@onPreviewKeyEvent false
            }
        if (it.type == KeyEventType.KeyDown) scope.launch { page.scrollBy(direction * page.viewportSize / 2f) }
        true
    }
}

@Composable
internal fun Modifier.actionScroll(): Modifier {
    val state = rememberScrollState()
    return frostedEdges(state).horizontalScroll(state)
}

/** Use [overPoster] only for shelves directly on the page background, never over a panel or video. */
@Composable
fun Modifier.frostedEdges(
    state: ScrollableState,
    vertical: Boolean = false,
    overPoster: Boolean = false,
): Modifier {
    val remote = !touch()
    val width =
        when {
            state is ScrollState && !vertical -> 12.dp
            state is ScrollState && !remote -> 20.dp
            !remote -> 32.dp
            vertical -> 12.dp
            else -> 48.dp
        }
    // A row restored to a title starts flush with its focus padding, before the TV pivot takes over.
    val protectFirst by remember(state, remote, vertical) {
        derivedStateOf { remote && !vertical && state is LazyListState && state.firstVisibleItemScrollOffset == 0 }
    }
    val motion = PlayerTheme.effects<Float>()
    val fadeStart = state.canScrollBackward && !protectFirst
    val start by animateFloatAsState(if (fadeStart) 1f else 0f, motion, label = "fadeStart")
    val end by animateFloatAsState(if (state.canScrollForward) 1f else 0f, motion, label = "fadeEnd")
    return fadeEdges(vertical, width, { start }, { end }, if (overPoster) LocalStillPoster.current else null)
}

/** The trailing crop of a fixed row of poster previews, with no scroll position of its own. */
@Composable
fun Modifier.frostedEnd(): Modifier = fadeEdges(false, 48.dp, { 0f }, { 1f }, LocalStillPoster.current)

private val edgeColors = listOf(0f, 0.04f, 0.16f, 0.84f, 0.96f, 1f).map { Color.Black.copy(alpha = it) }
private val edgeStops = listOf(0f, 0.125f, 0.25f, 0.75f, 0.875f, 1f)

@Composable
private fun Modifier.fadeEdges(
    vertical: Boolean,
    width: Dp,
    start: () -> Float,
    end: () -> Float,
    poster: StillPoster?,
): Modifier {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val placed = if (poster != null) onGloballyPositioned { origin = it.positionInRoot() } else this
    return placed.drawWithCache {
        val length = if (vertical) size.height else size.width
        val strip = width.toPx().coerceAtMost(length / 2)
        // Grow the strip, not its opacity. The outer pixel stays transparent even during the transition.
        val rtl = !vertical && layoutDirection == LayoutDirection.Rtl
        val leading = (strip * if (rtl) end() else start()).roundToInt().toFloat()
        val trailing = (strip * if (rtl) start() else end()).roundToInt().toFloat()
        if (leading == 0f && trailing == 0f) {
            return@drawWithCache onDrawWithContent { drawContent() }
        }
        // Leave room across the scroll axis for the focus lift and glow.
        val outset = 24.dp.toPx()

        fun band(
            low: Float,
            high: Float,
        ) = if (vertical) {
            Rect(-outset, low, size.width + outset, high)
        } else {
            Rect(low, -outset, high, size.height + outset)
        }

        val edges = mutableListOf<Pair<Rect, ShaderBrush>>()
        val offset = if (poster != null) origin - poster.bounds.topLeft else Offset.Zero

        fun point(position: Float) = offset + if (vertical) Offset(0f, position) else Offset(position, 0f)

        fun edge(
            from: Float,
            to: Float,
        ) {
            val mask = LinearGradientShader(point(from), point(to), edgeColors, edgeStops)
            val bounds = band(minOf(from, to), maxOf(from, to))
            if (poster == null) {
                edges.add(bounds to ShaderBrush(mask))
            } else {
                // Paint the inverse fade in background coordinates. Don't wash over the row's heading.
                val visible = if (vertical) bounds else bounds.intersect(Rect(Offset.Zero, size))
                val fade = CompositeShader(poster.shader, mask, BlendMode.DstOut)
                edges.add(visible.translate(offset) to ShaderBrush(fade))
            }
        }
        if (leading > 0f) edge(0f, leading)
        if (trailing > 0f) edge(length, length - trailing)
        val center = if (poster == null) band(leading, length - trailing) else band(0f, length)
        onDrawWithContent {
            clipRect(center.left, center.top, center.right, center.bottom) { this@onDrawWithContent.drawContent() }
            for ((bounds, brush) in edges) {
                if (poster != null) {
                    translate(-offset.x, -offset.y) { drawRect(brush, bounds.topLeft, bounds.size) }
                } else {
                    // On moving artwork and video, mask the content itself in just the narrow strip.
                    drawContext.canvas.saveLayer(bounds, Paint())
                    clipRect(
                        bounds.left,
                        bounds.top,
                        bounds.right,
                        bounds.bottom,
                    ) { this@onDrawWithContent.drawContent() }
                    drawRect(brush, bounds.topLeft, bounds.size, blendMode = BlendMode.DstIn)
                    drawContext.canvas.restore()
                }
            }
        }
    }
}
