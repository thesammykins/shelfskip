package com.sammykins.player.core.designsystem

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Shells for phones, tablets and foldables. Every screen fills the same slots as on a TV; only the
 * arrangement changes. Home is a shelf: rows from the top with no hero, as Infuse does on iPhone and
 * iPad. Navigation is Material's short bar on a compact window and the wide rail from 600 dp.
 */

/** Google's medium width breakpoint: below it a phone in portrait, above it a tablet, a fold or landscape. */
private const val MEDIUM_WIDTH_DP = 600

@Composable
internal fun compactWidth(): Boolean =
    with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.width
            .toDp()
    } < MEDIUM_WIDTH_DP.dp

private val RailItemSpace = 96.dp

private val TouchGutter = 16.dp

@Composable
internal fun TouchScreenShell(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    hero: @Composable () -> Unit,
    rows: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // Movable, so turning or unfolding the device swaps bar and rail without losing the page's scroll.
    val currentHero by rememberUpdatedState(hero)
    val currentRows by rememberUpdatedState(rows)
    val body =
        remember {
            movableContentOf {
                // Rows scroll their cards off at the screen's edge, not at the gutter.
                CompositionLocalProvider(LocalRowBleed provides TouchGutter) { currentRows?.invoke() ?: currentHero() }
            }
        }
    val page: @Composable (Modifier) -> Unit = { pageModifier ->
        Box(pageModifier.padding(TouchGutter)) {
            body()
        }
    }
    CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
        // Both siblings need the system bars cleared, even when the rail sits beside the page.
        val frame = modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing)
        BoxWithConstraints(frame) {
            // A taskbar or Quest's Now Playing strip can leave less room than the window reports.
            val compact = maxWidth < MEDIUM_WIDTH_DP.dp || maxHeight < maxOf(480.dp, RailItemSpace * destinations.size)
            val requesters = remember(destinations.size) { List(destinations.size) { FocusRequester() } }
            var focused by remember { mutableStateOf<Int?>(null) }
            // Capture focus before the old bar or rail leaves composition. The page keeps its own focus.
            val restore = remember(compact) { focused }
            LaunchedEffect(compact) { restore?.let { requesters.getOrNull(it)?.requestFocus() } }

            fun navigationFocus(index: Int) =
                Modifier.focusRequester(requesters[index]).onFocusChanged {
                    if (it.isFocused) {
                        focused = index
                    } else if (focused == index) {
                        focused = null
                    }
                }
            if (compact) {
                val iconsOnly = destinations.size > 5 && maxWidth < MEDIUM_WIDTH_DP.dp
                Column(Modifier.fillMaxSize()) {
                    page(Modifier.weight(1f).fillMaxWidth())
                    ShortNavigationBar {
                        destinations.forEachIndexed { index, destination ->
                            ShortNavigationBarItem(
                                modifier = navigationFocus(index),
                                selected = index == selected,
                                onClick = { onSelect(index) },
                                icon = {
                                    Icon(
                                        destination.icon,
                                        contentDescription = if (iconsOnly) destination.label else null,
                                    )
                                },
                                label = if (iconsOnly) null else ({ PlayerText(destination.label, marquee = true) }),
                            )
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    WideNavigationRail {
                        destinations.forEachIndexed { index, destination ->
                            WideNavigationRailItem(
                                modifier = navigationFocus(index),
                                selected = index == selected,
                                onClick = { onSelect(index) },
                                icon = { Icon(destination.icon, contentDescription = null) },
                                label = { PlayerText(destination.label, marquee = true) },
                                railExpanded = false,
                            )
                        }
                    }
                    page(Modifier.weight(1f).fillMaxSize())
                }
            }
        }
    }
}

/**
 * Title detail on a touch screen: a full page at every width with the art as a banner above the
 * content, which scrolls. [actions] float in a toolbar at the bottom end, where a right thumb rests,
 * with the primary action last and labelled and the rest as icons before it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TouchDetailShell(
    artwork: @Composable () -> Unit,
    actions: List<ButtonAction>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val base = PlayerTheme.colors.surface
    val insets = WindowInsets.safeDrawing
    // Movable, so folding or turning the device keeps the page's state instead of rebuilding it.
    val currentArtwork by rememberUpdatedState(artwork)
    val currentContent by rememberUpdatedState(content)
    val art = remember { movableContentOf { currentArtwork() } }
    val page = remember { movableContentOf { currentContent() } }
    val compact = compactWidth()
    val windowHeight =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        }
    Column(modifier.fillMaxSize().background(base).windowInsetsPadding(insets.only(WindowInsetsSides.Bottom))) {
        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .frostedEdges(scroll, vertical = true)
                .verticalScroll(scroll),
        ) {
            // A wide window is short for its width, so a 16:9 banner would fill it; it takes a share of the height.
            Box(
                if (compact) {
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                } else {
                    Modifier.fillMaxWidth().height(windowHeight * WIDE_BANNER_SHARE)
                },
            ) {
                art()
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to base)))
            }
            Box(
                Modifier
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal))
                    .padding(
                        start = if (compact) TouchGutter else WideGutter,
                        end = if (compact) TouchGutter else WideGutter,
                        bottom = 24.dp,
                    ),
            ) { page() }
        }
        if (actions.isNotEmpty()) {
            DetailActions(
                actions,
                Modifier
                    .align(Alignment.End)
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = TouchGutter, vertical = 8.dp),
            )
        }
    }
}

private const val WIDE_BANNER_SHARE = 0.42f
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
                Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                                iconOnly = true,
                                progress = action.progress,
                            )
                        },
                    )
                }
            }
            primary.forEach { PlayerButton(it, Modifier.widthIn(max = buttonWidth).padding(start = 4.dp)) }
        }
    }
}

/**
 * A description that shows [collapsedLines] and opens to its full length when tapped, with More or
 * Less under it. Text that already fits is plain.
 */
@Composable
fun ExpandableText(
    text: String,
    modifier: Modifier = Modifier,
    collapsedLines: Int = 4,
) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column(
        modifier
            .animateContentSize()
            .clickable(enabled = overflows || expanded, onClickLabel = if (expanded) "Show less" else "Show more") {
                expanded = !expanded
            },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text,
            style = PlayerTheme.type.body,
            color = LocalContentColor.current,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
        )
        if (overflows || expanded) {
            PlayerText(
                if (expanded) "Less" else "More",
                style = PlayerTheme.type.label,
                color = PlayerTheme.colors.primary,
            )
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

/**
 * The height a screen's rows take: [tv] under a remote, where they share the screen with the hero,
 * and all the room there is on a touch screen, where they scroll on their own.
 */
@Composable
fun Modifier.rowsHeight(tv: Dp): Modifier = if (touch()) fillMaxSize() else fillMaxWidth().height(tv)
