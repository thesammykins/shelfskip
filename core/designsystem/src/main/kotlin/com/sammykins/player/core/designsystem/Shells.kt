package com.sammykins.player.core.designsystem

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Home, Library and Search always lead the catalogue, and pinned destinations follow them. Keep the provider's
// original indices for routing.
private const val MORE_INDEX = 3
private val More = NavDestination("More", PlayerIcons.More)

/** Named favourites that fit the top bar at 960 dp. The rest stay in Library. */
private const val TOP_BAR_LIBRARIES = 2

@Composable
fun ScreenShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectedFocus: FocusRequester = remember { FocusRequester() },
    /** Sits beside the name in the Backdrop layout's bar. */
    leading: (@Composable () -> Unit)? = null,
    /** A page opened from another, such as See all. Back from it returns there instead of going to the menu. */
    opened: Boolean = false,
    /** What Back on a TV does from the menu on Home, before the app closes. */
    onLeave: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var held by remember { mutableStateOf<NavDestination?>(null) }
    val topBar = !touch() && LocalLayout.current == Layout.Backdrop
    val bar =
        remember(destinations, topBar) {
            val libraries = destinations.indices.filter { destinations[it].library != null }
            val shown = if (topBar) libraries.take(TOP_BAR_LIBRARIES) else libraries
            val rest = destinations.indices - libraries.toSet()
            rest.take(1) + shown + rest.drop(1).filter { it < MORE_INDEX || destinations[it].pinned }
        }
    val hidden =
        remember(destinations) {
            destinations.indices.filter { it >= MORE_INDEX && destinations[it].library == null }
        }
    val tabs =
        remember(destinations, bar) {
            bar.map(destinations::get) + listOfNotNull(More.takeIf { hidden.isNotEmpty() })
        }
    val current =
        bar.indexOf(selected).takeIf { it >= 0 }
            // A favourite with no room of its own is still part of Library.
            ?: if (selected in hidden) tabs.lastIndex else bar.indexOf(1).coerceAtLeast(0)
    NavigationShell(tabs, current, { index ->
        if (index in bar.indices) onSelect(bar[index]) else expanded = true
    }, { held = it }, selectedFocus, modifier, leading, opened, onLeave, content)
    held?.let { destination ->
        ActionMenu(destination.label, destination.actions) { held = null }
    }
    if (expanded && hidden.isNotEmpty()) {
        MoreMenu(
            hidden.map(destinations::get),
            hidden.indexOf(selected),
            onDismiss = { expanded = false },
            onSelect = {
                expanded = false
                onSelect(hidden[it])
            },
        )
    }
}

@Composable
private fun NavigationShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onHold: (NavDestination) -> Unit,
    selectedFocus: FocusRequester,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    opened: Boolean = false,
    onLeave: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (touch()) {
        PlayerBackground(modifier) { TouchScreenShell(destinations, selected, onSelect, onHold, content = content) }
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
    // Back goes from the page to the menu, then Home, and only then leaves. Registered before the page, so anything
    // the page itself closes on Back comes first.
    val feedback = PlayerTheme.feedback
    BackHandler(!opened && destinations.isNotEmpty() && (!navFocused || selected != 0 || onLeave != null)) {
        feedback.play(Cue.Back)
        when {
            !navFocused && selectedFocus.requestFocus() -> Unit
            selected != 0 -> onSelect(0)
            else -> onLeave?.invoke()
        }
    }
    // Taking a library off the menu takes its item, and the remote with it.
    val keys = destinations.map { it.key }
    var shown by remember { mutableStateOf(keys) }
    var lastFocused by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(keys) {
        val lost = lastFocused in shown && lastFocused !in keys
        shown = keys
        if (lost) selectedFocus.requestFocus()
    }
    val nav: @Composable (Boolean, Modifier) -> Unit = { labelled, itemModifier ->
        destinations.forEachIndexed { index, destination ->
            // Pinning adds an item before More. More keeps the focus it had.
            key(destination.key) {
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
                        ).onFocusChanged { if (it.isFocused) lastFocused = destination.key }.then(itemModifier),
                    onHold = if (destination.actions.isEmpty()) null else ({ onHold(destination) }),
                )
            }
        }
    }
    val rail: @Composable () -> Unit = {
        NavRail(navFocused, navModifier) { nav(navFocused, Modifier.fillMaxWidth()) }
    }
    // Preserve scroll and selection when Settings changes layout in place.
    val currentPage by rememberUpdatedState(content)
    val page = remember { movableContentOf { currentPage() } }
    val source =
        when {
            !LocalGlass.current -> null
            LocalLayout.current != Layout.TonalRail -> remember { GlassSource.Still() }
            LocalLiveBlur.current -> remember { GlassSource.Live() }
            else -> null
        }
    CompositionLocalProvider(LocalGlassSource provides source) {
        PlayerBackground(modifier) {
            when (LocalLayout.current) {
                Layout.Backdrop -> {
                    BackdropShell(page, destinations.size, leading) { labelled ->
                        Row(
                            navModifier.actionScroll().padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) { nav(labelled, Modifier) }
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
 * such as audio and subtitle tracks, in the bottom trailing corner. The dock sits on a scrim that fades the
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
            Popover(
                Modifier.align(Alignment.BottomEnd).offset(-profile.safeHorizontal, -profile.safeVertical),
                sheet,
            )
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
    /** Beside something else, so it is as narrow as on a phone and only tall enough to name the title. */
    half: Boolean = false,
    content: @Composable () -> Unit,
) {
    val profile = LocalDisplayProfile.current
    val compact = touch() && (half || compactWidth())
    // Beside something else it lines up with it, and with the list below.
    val border = if (half) 0.dp else heroBorder
    // A phone has no width to spare, so the border comes out of this and the words keep their lines.
    val sides = if (compact) 22.dp - border else 22.dp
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
                .heightIn(min = if (half) 168.dp else heroHeight)
                .padding(
                    start = sides,
                    top = 20.dp,
                    // The short picture's button lines up with the ones below it.
                    end = if (half) 0.dp else sides,
                    bottom = if (half) 10.dp else 20.dp,
                ),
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
    val source = if (LocalGlass.current) remember { GlassSource.Still() } else null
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
 * The Tonal rail and Floating navigation: Material's vertical floating toolbar. It is as thin as its icons until it
 * has focus. Then every name shows, over whatever is to the right, so two libraries with one icon read apart.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NavRail(
    open: Boolean,
    modifier: Modifier = Modifier,
    items: @Composable () -> Unit,
) {
    // A pill as wide as the names would round off the first and last of them.
    Panel(modifier, level = PanelLevel.High, shape = if (open) PanelShape.Default else PanelShape.Pill) {
        VerticalFloatingToolbar(
            expanded = true,
            // The panel has the shape. The toolbar's own would cut into the first and last names.
            shape = RectangleShape,
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(Color.Transparent),
        ) {
            Column(
                // Room for the focused item to lift, which scrolling would otherwise cut.
                Modifier.width(IntrinsicSize.Max).panelScroll().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { items() }
        }
    }
}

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
internal fun Modifier.actionScroll(state: ScrollState = rememberScrollState()): Modifier =
    frostedEdges(state).horizontalScroll(state)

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
