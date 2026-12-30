package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Shells for phones, tablets and foldables. Every screen fills the same slots as on a TV; only the
 * arrangement changes. Navigation is Material's short bar on a compact window and the wide rail from 600 dp.
 */

/** Google's medium width breakpoint: below it a phone in portrait, above it a tablet, a fold or landscape. */
private const val MEDIUM_WIDTH_DP = 600

@Composable
internal fun compactWidth(): Boolean = LocalWindowInfo.current.containerDpSize.width < MEDIUM_WIDTH_DP.dp

private val RailItemSpace = 96.dp

/** A rail item with its name, and the gap before the next. */
private val RailItemHeight = 72.dp
private val RailMargin = 48.dp

internal fun useBottomBar(
    width: Dp,
    height: Dp,
) = width < MEDIUM_WIDTH_DP.dp || height < 480.dp

/** Whether this layout's menu has room for the viewer's libraries. A phone's bar doesn't. */
@Composable
fun menuHoldsLibraries(): Boolean {
    val window = LocalWindowInfo.current.containerDpSize
    return !touch() || !useBottomBar(window.width, window.height)
}

/** Whether a list and what it chooses fit side by side, as on an open fold. Large text needs the whole width. */
@Composable
fun showsPanes(): Boolean {
    val window = LocalWindowInfo.current.containerDpSize
    return touch() && !useBottomBar(window.width, window.height) &&
        window.width >= PANES_WIDTH_DP.dp * LocalDensity.current.fontScale
}

private const val PANES_WIDTH_DP = 700

private val TouchGutter = 16.dp

@Composable
internal fun TouchScreenShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onHold: (NavDestination) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val feedback = PlayerTheme.feedback

    fun select(index: Int) {
        if (index != selected) feedback.play(Cue.Open)
        onSelect(index)
    }

    // Movable, so turning or unfolding the device swaps bar and rail without losing the page's scroll.
    val currentPage by rememberUpdatedState(content)
    val body =
        remember {
            movableContentOf {
                // Rows scroll their cards off at the screen's edge, not at the gutter.
                CompositionLocalProvider(LocalRowBleed provides TouchGutter) { currentPage() }
            }
        }
    val page: @Composable (Modifier) -> Unit = { pageModifier ->
        Box(pageModifier.padding(TouchGutter)) {
            body()
        }
    }
    CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
        // Both siblings need the system bars cleared, even when the rail sits beside the page.
        val frame = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        if (destinations.isEmpty()) {
            page(frame)
            return@CompositionLocalProvider
        }
        BoxWithConstraints(frame) {
            // A taskbar or Quest's Now Playing strip can leave less room than the window reports.
            val compact = useBottomBar(maxWidth, maxHeight)
            // A phone's bar has no room for the viewer's libraries, and a short rail only for the first of them.
            val others = destinations.count { it.library == null }
            val room = if (compact) 0 else ((maxHeight - RailMargin) / RailItemHeight).toInt() - others
            var libraries = 0
            val shown = destinations.indices.filter { destinations[it].library == null || libraries++ < room }
            // Library comes straight after them, and stands for one that isn't shown.
            val current = shown.firstOrNull { it >= selected } ?: selected
            val requesters = remember { mutableMapOf<String, FocusRequester>() }
            var focused by remember { mutableStateOf<String?>(null) }
            // Capture focus before the old bar or rail leaves composition. The page keeps its own focus.
            val restore = remember(compact) { focused }
            LaunchedEffect(compact) { restore?.let { requesters[it]?.requestFocus() } }

            fun navigationFocus(label: String) =
                Modifier.focusRequester(requesters.getOrPut(label) { FocusRequester() }).onFocusChanged {
                    if (it.isFocused) {
                        focused = label
                    } else if (focused == label) {
                        focused = null
                    }
                }
            val style = MaterialTheme.typography.labelMedium
            val measurer = rememberTextMeasurer()
            val slot = if (compact) maxWidth / shown.size else RailItemSpace
            val textWidth = with(LocalDensity.current) { (slot - 16.dp).roundToPx() }
            val iconsOnly = shown.any { measurer.measure(destinations[it].label, style).size.width > textWidth }

            fun label(text: String): (@Composable () -> Unit)? =
                if (iconsOnly) null else ({ PlayerText(text, style = style, maxLines = 1) })

            if (compact) {
                Column(Modifier.fillMaxSize()) {
                    page(Modifier.weight(1f).fillMaxWidth())
                    ShortNavigationBar(containerColor = Color.Transparent) {
                        shown.forEach { index ->
                            val destination = destinations[index]
                            key(destination.key) {
                                ShortNavigationBarItem(
                                    modifier = navigationFocus(destination.key),
                                    selected = index == current,
                                    onClick = { select(index) },
                                    icon = {
                                        Icon(
                                            destination.icon,
                                            contentDescription = if (iconsOnly) destination.label else null,
                                        )
                                    },
                                    label = label(destination.label),
                                )
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    WideNavigationRail(colors = WideNavigationRailDefaults.colors(containerColor = Color.Transparent)) {
                        shown.forEach { index ->
                            val destination = destinations[index]
                            key(destination.key) {
                                val hold = { onHold(destination) }.takeIf { destination.actions.isNotEmpty() }
                                WideNavigationRailItem(
                                    modifier = navigationFocus(destination.key).holdFirst(hold),
                                    selected = index == current,
                                    onClick = { select(index) },
                                    icon = { Icon(destination.icon, if (iconsOnly) destination.label else null) },
                                    label = label(destination.label),
                                    railExpanded = false,
                                )
                            }
                        }
                    }
                    page(Modifier.weight(1f).fillMaxSize())
                }
            }
        }
    }
}

/** The banner scrolls in the same lazy list as the body. */
typealias TouchDetailContent = @Composable (
    scroll: LazyListState,
    padding: PaddingValues,
) -> Unit

/**
 * Title detail on a touch screen: a full page at every width with the art as a banner above the
 * content, which scrolls. [actions] float in a toolbar at the bottom end, where a right thumb rests,
 * with the primary action last and labelled and the rest as icons before it.
 */
@Composable
internal fun TouchDetailShell(
    actions: List<ButtonAction>,
    modifier: Modifier = Modifier,
    content: TouchDetailContent,
) {
    val insets = WindowInsets.safeDrawing
    val compact = compactWidth()
    val gutter = if (compact) TouchGutter else WideGutter
    val padding =
        insets
            .only(
                WindowInsetsSides.Horizontal,
            ).add(WindowInsets(gutter, 0.dp, gutter, 24.dp))
            .asPaddingValues()
    Column(modifier.fillMaxSize().windowInsetsPadding(insets.only(WindowInsetsSides.Vertical))) {
        val scroll = rememberLazyListState()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            content(scroll, padding)
        }
        val fade by fadeWhenReady(actions.isNotEmpty())
        if (actions.isNotEmpty()) {
            DetailActions(
                actions,
                Modifier
                    .graphicsLayer { alpha = fade }
                    .align(Alignment.End)
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = TouchGutter, vertical = 8.dp),
            )
        }
    }
}

private val WideGutter = 32.dp

/** Material's floating toolbar holding a title's actions: icons first, the labelled primary action last. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DetailActions(
    actions: List<ButtonAction>,
    modifier: Modifier = Modifier,
) {
    val (primary, rest) = actions.partition { it.primary }
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterEnd) {
        // Reserve a full secondary action plus the toolbar padding when Resume has a long episode label.
        val buttonWidth = if (rest.isEmpty()) maxWidth else (maxWidth - 84.dp).coerceAtLeast(0.dp)
        HorizontalFloatingToolbar(expanded = true) {
            // More icons than a phone's width scroll under the primary action, which stays at the thumb.
            Row(
                Modifier.weight(1f, fill = false).actionScroll(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rest.forEach { action ->
                    PlayerButton(
                        if (action.icon == null) {
                            action
                        } else {
                            ButtonAction(
                                action.label,
                                action.onClick,
                                action.icon,
                                onLongClick = action.onLongClick,
                                holdLabel = action.holdLabel,
                                iconOnly = true,
                                progress = action.progress,
                                cue = action.cue,
                            )
                        },
                        if (action.icon == null) Modifier else Modifier.width(48.dp),
                    )
                }
            }
            primary.forEach { PlayerButton(it, Modifier.widthIn(max = buttonWidth).padding(start = 4.dp)) }
        }
    }
}

/** For a full-page grid which owns its scroll rather than scrolling inside DetailShell. */
@Composable
fun Modifier.catalogInsets(): Modifier {
    if (touch()) return windowInsetsPadding(WindowInsets.safeDrawing).padding(TouchGutter)
    val profile = LocalDisplayProfile.current
    return padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical)
}
