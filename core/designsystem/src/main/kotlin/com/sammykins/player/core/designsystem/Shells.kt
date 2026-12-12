package com.sammykins.player.core.designsystem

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

/*
 * A shell decides where navigation sits and how a screen's pieces are arranged. Every layout has the
 * same slots, so the layout can change while the app runs without the screen losing its state.
 */

/**
 * A screen under the top navigation: the focused title's [artwork], its [hero] details, and [rows].
 * Backdrop puts the art full-bleed behind a tab capsule; Tonal rail turns it into ambient colour
 * beside a rail; Floating makes it one panel with the navigation and rows as orbiters. A page such
 * as Downloads or Settings fills [hero] and has no [rows].
 */
@Composable
fun ScreenShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    artwork: @Composable () -> Unit,
    hero: @Composable () -> Unit,
    rows: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (touch()) {
        TouchScreenShell(destinations, selected, onSelect, hero, rows, modifier)
        return
    }
    // Focus entering the navigation lands on the current tab. A page opened from a tab with nothing of its
    // own to focus, such as an empty Downloads, keeps focus there instead of on the first tab.
    val current = remember { FocusRequester() }
    var navFocused by remember { mutableStateOf(false) }
    var currentFocused by remember { mutableStateOf(false) }
    val navModifier = Modifier.onFocusChanged { navFocused = it.hasFocus }.focusRestorer(current)
    LaunchedEffect(Unit) {
        // Focus that first arrives here by D-pad comes through the restorer, so it is already on the current
        // tab; anything else is the page's default focus.
        snapshotFlow { navFocused }.first { it }
        if (!currentFocused) current.requestFocus()
    }
    // The rail names the focused destination beside itself, so it tracks which one that is and where it sits.
    var focusedNav by remember { mutableStateOf<Int?>(null) }
    val navPlaces = remember(destinations.size) { arrayOfNulls<LayoutCoordinates>(destinations.size) }
    val nav: @Composable (Boolean) -> Unit = { labelled ->
        destinations.forEachIndexed { index, destination ->
            NavItem(
                destination,
                selected = index == selected,
                onClick = { onSelect(index) },
                labelled = labelled,
                modifier =
                    (
                        if (index == selected) {
                            Modifier.focusRequester(current).onFocusChanged { currentFocused = it.isFocused }
                        } else {
                            Modifier
                        }
                    ).onFocusChanged {
                        if (it.isFocused) {
                            focusedNav = index
                        } else if (focusedNav == index) {
                            focusedNav = null
                        }
                    }.onPlaced { navPlaces[index] = it },
            )
        }
    }
    val rail: @Composable () -> Unit = {
        NavRail(
            focused = focusedNav?.let { index -> navPlaces[index]?.let { destinations[index].label to it } },
            modifier = navModifier,
        ) { nav(false) }
    }
    // Movable, so the screen's pieces keep their state when the layout changes while the app runs. Each
    // calls the latest slot, so a screen's new state recomposes its piece instead of replacing it.
    val currentArtwork by rememberUpdatedState(artwork)
    val currentHero by rememberUpdatedState(hero)
    val currentRows by rememberUpdatedState(rows)
    val movableArtwork = remember { movableContentOf { currentArtwork() } }
    val movableHero = remember { movableContentOf { currentHero() } }
    val movableRows = remember { movableContentOf { currentRows?.invoke() } }.takeIf { rows != null }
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
    CompositionLocalProvider(
        LocalGlassSource provides source,
        LocalContentColor provides MaterialTheme.colorScheme.onBackground,
    ) {
        when (LocalLayout.current) {
            Layout.Backdrop -> {
                BackdropShell(
                    { nav(true) },
                    movableArtwork,
                    movableHero,
                    movableRows,
                    modifier,
                    navModifier,
                )
            }

            Layout.TonalRail -> {
                TonalRailShell(rail, movableArtwork, movableHero, movableRows, modifier)
            }

            Layout.Floating -> {
                FloatingShell(rail, movableArtwork, movableHero, movableRows, modifier)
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
 * [onTouchClose] adds a close button to the touch controls.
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
    overlay: (@Composable () -> Unit)? = null,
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
        )
        return
    }
    Box(modifier.fillMaxSize()) {
        movableVideo()
        AnimatedVisibility(
            visible = dockVisible,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            enter = slideInVertically(PlayerTheme.defaultSpatial()) { it / 4 } + fadeIn(PlayerTheme.effects()),
            exit = slideOutVertically(PlayerTheme.defaultSpatial()) { it / 4 } + fadeOut(PlayerTheme.effects()),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.4f to Scrim.copy(alpha = 0.55f),
                            1f to Scrim,
                        ),
                    ).padding(
                        start = profile.safeHorizontal,
                        end = profile.safeHorizontal,
                        bottom = profile.safeVertical,
                        top = 96.dp,
                    ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    Box(if (floating) Modifier.widthIn(max = FloatingDockWidth) else Modifier.fillMaxWidth()) { dock() }
                }
            }
        }
        if (sheet != null) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical),
            ) { sheet() }
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical),
        ) { corner() }
        if (notice != null) Box(Modifier.align(Alignment.Center)) { notice() }
    }
}

private val FloatingDockWidth = 720.dp
internal val Scrim = Color.Black.copy(alpha = 0.8f)

@Composable
private fun DimmedArtwork(
    artwork: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val brightness = LocalDisplayProfile.current.backdropBrightness
    Box(modifier.fillMaxSize().artworkSource()) {
        artwork()
        if (brightness < 1f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - brightness)))
    }
}

/**
 * Title detail has no navigation chrome. Keep its art and safe area on the same profile as Home.
 * On a touch screen the page is [touchContent], when given, with [actions] floating at the bottom end
 * under a right thumb. Under a remote the page is [content], which lays out its own buttons.
 */
@Composable
fun DetailShell(
    artwork: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    actions: List<ButtonAction> = emptyList(),
    touchContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (touch()) {
        TouchDetailShell(artwork, actions, modifier, touchContent ?: content)
        return
    }
    val layer = rememberGraphicsLayer()
    val source = if (LocalGlass.current) remember(layer) { GlassSource.Still(layer) } else null
    val profile = LocalDisplayProfile.current
    val base = PlayerTheme.colors.surface
    CompositionLocalProvider(LocalGlassSource provides source) {
        Box(modifier.fillMaxSize()) {
            DimmedArtwork(artwork)
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(listOf(base, base.copy(alpha = 0.85f), Color.Transparent)),
                ),
            )
            Box(
                Modifier.fillMaxSize().padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical),
            ) { content() }
        }
    }
}

@Composable
private fun BackdropShell(
    nav: @Composable () -> Unit,
    artwork: @Composable () -> Unit,
    hero: @Composable () -> Unit,
    rows: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    navModifier: Modifier = Modifier,
) {
    val profile = LocalDisplayProfile.current
    val background = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxSize().background(background)) {
        DimmedArtwork(artwork)
        // Keeps text over the art at contrast: the lower and left parts fade into the scheme's background.
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0.35f to Color.Transparent,
                    0.75f to background.copy(alpha = 0.9f),
                    1f to background,
                ),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to background.copy(alpha = 0.8f),
                    0.52f to background.copy(alpha = 0.64f),
                    0.85f to Color.Transparent,
                ),
            ),
        )
        Column(
            Modifier.fillMaxSize().padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical),
        ) {
            Panel(Modifier.align(Alignment.CenterHorizontally), level = PanelLevel.High, shape = PanelShape.Pill) {
                Row(navModifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) { nav() }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(top = 20.dp),
                contentAlignment = Alignment.BottomStart,
            ) { hero() }
            if (rows != null) Box(Modifier.padding(top = 20.dp)) { rows() }
        }
    }
}

/** Material's floating toolbar is 64 dp across, and the Tonal rail's content starts this far past it. */
private val RailWidth = 64.dp
private val RailGap = 24.dp

@Composable
private fun TonalRailShell(
    rail: @Composable () -> Unit,
    artwork: @Composable () -> Unit,
    hero: @Composable () -> Unit,
    rows: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val profile = LocalDisplayProfile.current
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize().background(colors.background)) {
        // Ambient colour: the art blurred past recognition under the scheme's background.
        Box(Modifier.fillMaxSize().artworkSource()) {
            CompositionLocalProvider(LocalGlassSource provides null) {
                DimmedArtwork(artwork, Modifier.blur(80.dp))
                Box(Modifier.fillMaxSize().background(colors.background.copy(alpha = 0.72f)))
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(
                            start = profile.safeHorizontal / 2 + RailWidth + RailGap,
                            end = profile.safeHorizontal,
                            top = profile.safeVertical,
                            bottom = profile.safeVertical,
                        ),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    hero()
                    if (rows != null) Box(Modifier.weight(1f)) { rows() }
                }
            }
        }
        Box(Modifier.align(Alignment.CenterStart).padding(start = profile.safeHorizontal / 2)) { rail() }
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

@Composable
private fun FloatingShell(
    rail: @Composable () -> Unit,
    artwork: @Composable () -> Unit,
    hero: @Composable () -> Unit,
    rows: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val background = MaterialTheme.colorScheme.surfaceContainerLowest
    FloatingArrangement(
        panel = {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().artworkSource()) { artwork() }
                if (rows != null) {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.horizontalGradient(
                                0f to background.copy(alpha = 0.7f),
                                0.55f to background.copy(alpha = 0.6f),
                                0.9f to Color.Transparent,
                            ),
                        ),
                    )
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0.3f to Color.Transparent, 1f to background.copy(alpha = 0.92f)),
                    ),
                )
            }
        },
        inner = hero,
        leading = rail,
        bottom =
            rows?.let {
                {
                    Panel(level = PanelLevel.High) {
                        Box(Modifier.padding(FloatingRowsPadding)) {
                            CompositionLocalProvider(LocalRowBleed provides FloatingRowsPadding) { it() }
                        }
                    }
                }
            },
        // Black emits no light in glasses, so only the panel and its orbiters appear.
        modifier = modifier.background(Color.Black),
    )
}

private val FloatingInnerPadding = 32.dp
private val FloatingOrbiterOffset = 20.dp

private val FloatingRowsPadding = 16.dp

/**
 * How far a scrolling row may reach past the shell's content edge. In Floating the rows' panel has its own
 * padding, so a row that bleeds this far scrolls its cards off at the panel's edge instead of at a line
 * inside it. Add it to the row's content padding and pass it to [bleed].
 */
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

/**
 * Frosts a viewport's ends while cards run off them: the cards there mist over and fade into
 * whatever is behind, in either theme. It's a tint and a fade in a layer as narrow as the frost, not a
 * blur: live blur of moving content is unmeasured on the box (see decision 0004). An end with nothing
 * past it stays sharp. Restoring TV focus can put the selected card right against either edge.
 */
@Composable
fun Modifier.frostedEdges(
    state: ScrollableState,
    vertical: Boolean = false,
): Modifier {
    val remote = !touch()
    val width =
        when {
            state is ScrollState && !vertical -> 12.dp
            !remote -> 32.dp
            vertical -> 8.dp
            else -> 64.dp
        }
    // A row restored to a title starts flush with its focus padding, before the TV pivot takes over.
    val protectFirst by remember(state, remote, vertical) {
        derivedStateOf { remote && !vertical && state is LazyListState && state.firstVisibleItemScrollOffset == 0 }
    }
    val frost = PlayerTheme.colors.onSurface
    val motion = PlayerTheme.effects<Float>()
    val start by animateFloatAsState(
        if (state.canScrollBackward &&
            !protectFirst
        ) {
            1f
        } else {
            0f
        },
        motion,
        label = "frostStart",
    )
    val end by animateFloatAsState(if (state.canScrollForward) 1f else 0f, motion, label = "frostEnd")
    return drawWithContent {
        val length = if (vertical) size.height else size.width
        val strip = width.toPx().coerceAtMost(length / 2)
        if (strip == 0f || (start == 0f && end == 0f)) {
            drawContent()
            return@drawWithContent
        }
        val rtl = !vertical && layoutDirection == LayoutDirection.Rtl
        val leading = if (rtl) end else start
        val trailing = if (rtl) start else end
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

        fun point(position: Float) = if (vertical) Offset(0f, position) else Offset(position, 0f)
        val center = band(if (leading > 0f) strip else 0f, if (trailing > 0f) length - strip else length)
        clipRect(center.left, center.top, center.right, center.bottom) { this@drawWithContent.drawContent() }

        // From the row's outer edge [from] in to [to]: the cards mist over, then thin out towards the edge.
        fun frosted(
            from: Float,
            to: Float,
            strength: Float,
        ) {
            val bounds = band(minOf(from, to), maxOf(from, to))
            drawContext.canvas.saveLayer(bounds, Paint())
            clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) { this@drawWithContent.drawContent() }
            // Over the cards only, so the gaps between them stay clear.
            drawRect(
                Brush.linearGradient(
                    0f to frost.copy(alpha = 0.5f * strength),
                    0.45f to frost.copy(alpha = 0.22f * strength),
                    1f to Color.Transparent,
                    start = point(from),
                    end = point(to),
                ),
                bounds.topLeft,
                bounds.size,
                blendMode = BlendMode.SrcAtop,
            )
            // Eased, so the frost has no visible inner edge.
            drawRect(
                Brush.linearGradient(
                    0f to Color.Black.copy(alpha = 1f - 0.65f * strength),
                    0.4f to Color.Black.copy(alpha = 1f - 0.35f * strength),
                    0.75f to Color.Black.copy(alpha = 1f - 0.1f * strength),
                    1f to Color.Black,
                    start = point(from),
                    end = point(to),
                ),
                bounds.topLeft,
                bounds.size,
                blendMode = BlendMode.DstIn,
            )
            drawContext.canvas.restore()
        }
        if (leading > 0f) frosted(0f, strip, leading)
        if (trailing > 0f) frosted(length, length - strip, trailing)
    }
}

/** The library strip under a hero: one row of wide cards with its heading, so the art keeps the panel. */
private val FloatingStripHeight = 244.dp

/**
 * Android XR's spatial panel drawn flat: one [panel] with 32 dp corners filling the safe area, with
 * the [leading] navigation beside it, clear of its edge by an orbiter's 20 dp offset, and a [bottom]
 * orbiter that overlaps the panel's lower edge by 40% of its height. [inner] sits in the panel's
 * lower left, clear of the bottom orbiter. Under an [inner] the bottom orbiter is one strip tall at
 * most, and shrinks before it covers [inner]; without one it takes the height its content asks for.
 */
@Composable
private fun FloatingArrangement(
    panel: @Composable () -> Unit,
    inner: @Composable () -> Unit,
    leading: @Composable () -> Unit,
    bottom: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val profile = LocalDisplayProfile.current
    val shape = PanelShape.Floating.toShape()
    Layout(
        contents =
            listOf(
                { Box(Modifier.clip(shape)) { panel() } },
                inner,
                leading,
                { if (bottom != null) Box(Modifier.fillMaxWidth()) { bottom() } },
            ),
        modifier = modifier.fillMaxSize(),
    ) { (panelMeasurables, innerMeasurables, leadingMeasurables, bottomMeasurables), constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val safeX = profile.safeHorizontal.roundToPx()
        val safeY = profile.safeVertical.roundToPx()
        val pad = FloatingInnerPadding.roundToPx()
        val usable = height - 2 * safeY
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lead = leadingMeasurables.firstOrNull()?.measure(loose)
        val panelLeft = safeX + (lead?.let { it.width + FloatingOrbiterOffset.roundToPx() } ?: 0)
        val panelWidth = width - safeX - panelLeft
        val innerLeft = panelLeft + pad
        val content =
            innerMeasurables.firstOrNull()?.measure(
                Constraints(
                    maxWidth = (panelLeft + panelWidth - pad - innerLeft).coerceAtLeast(0),
                    maxHeight = (usable - 2 * pad).coerceAtLeast(0),
                ),
            )
        val innerHeight = content?.height ?: 0
        // The dock's top sits usable − dock height below the panel's top; the inner content needs its
        // height and 1.5 paddings of that.
        val dockMax =
            if (innerHeight > 0) {
                minOf(FloatingStripHeight.roundToPx(), usable - innerHeight - pad * 3 / 2)
            } else {
                usable - 2 * pad
            }.coerceAtLeast(0)
        val dockInset = 48.dp.roundToPx()
        val dock =
            bottomMeasurables.firstOrNull()?.measure(
                Constraints(maxWidth = panelWidth - 2 * dockInset, maxHeight = dockMax),
            )
        val dockOutside = dock?.let { (it.height * 0.6f).roundToInt() } ?: 0
        val panelHeight = usable - dockOutside
        val main = panelMeasurables.first().measure(Constraints.fixed(panelWidth, panelHeight))
        val dockTop = safeY + panelHeight - (dock?.height ?: 0) + dockOutside
        val innerBottom = if (dock == null) safeY + panelHeight - pad else dockTop - pad / 2
        layout(width, height) {
            main.place(panelLeft, safeY)
            content?.place(innerLeft, innerBottom - innerHeight)
            dock?.place(panelLeft + (panelWidth - dock.width) / 2, dockTop)
            // Centred in the safe area, and placed last so the focused destination's name draws over the panels.
            lead?.place(safeX, (safeY + (usable - lead.height) / 2).coerceAtLeast(safeY))
        }
    }
}
