@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlin.math.roundToInt

/** Measure against the available window, including when it shrinks for the keyboard. */
@Composable
fun Modifier.popoverSize(): Modifier {
    if (touch()) return catalogInsets().widthIn(max = 640.dp)
    return layout { measurable, constraints ->
        val width = constraints.constrainWidth((constraints.maxWidth * 0.7f).roundToInt())
        val height = (constraints.maxHeight * 0.88f).roundToInt().coerceAtLeast(constraints.minHeight)
        val child = measurable.measure(constraints.copy(maxWidth = width, maxHeight = height))
        layout(child.width, child.height) { child.place(0, 0) }
    }
}

@Composable
fun Popover(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier.popoverSize(), propagateMinConstraints = true) {
        // Scale controls, spacing and type together, independently of the user's text size.
        val scale = if (touch()) 1f else (maxWidth / 672.dp).coerceIn(0.9f, 1.25f)
        val base = LocalDensity.current
        val density = remember(base, scale) { Density(base.density * scale, base.fontScale) }
        CompositionLocalProvider(
            LocalPopover provides true,
            LocalRowShape provides null,
            LocalDensity provides density,
            content = content,
        )
    }
}

/** Reserve room for the label before the user starts typing. Never resize with each keystroke. */
@Composable
fun Modifier.popoverFieldWidth(): Modifier {
    val size = PlayerTheme.type.label.fontSize
    val label = with(LocalDensity.current) { size.toDp() }
    return width((label * 26 + 48.dp).coerceAtLeast(360.dp))
}

/** Include off-screen labels so scrolling never changes the list width. */
@Composable
fun Modifier.popoverListWidth(labels: List<String>): Modifier {
    val measurer = rememberTextMeasurer()
    val style = PlayerTheme.type.title
    val longest =
        remember(measurer, style, labels) {
            labels.maxOfOrNull { measurer.measure(it, style, softWrap = false).size.width } ?: 0
        }
    // Outer gutters, row padding and an icon with a gap at each end of a server row.
    val preferred = with(LocalDensity.current) { longest.toDp() } + 144.dp
    return width(preferred.coerceAtLeast(if (touch()) 272.dp else 352.dp))
}

/** Keep actions together when they fit, otherwise give each its own full-width row. */
@Composable
fun PopoverActions(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { actions, constraints ->
        val gap = 12.dp.roundToPx()
        val gaps = gap * (actions.size - 1).coerceAtLeast(0)
        val width = actions.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } + gaps
        val stack = width > constraints.maxWidth
        val bounds = if (stack) constraints.copy(minWidth = constraints.maxWidth) else constraints.copy(minWidth = 0)
        val buttons = actions.map { it.measure(bounds) }
        val height = if (stack) buttons.sumOf { it.height } + gaps else buttons.maxOfOrNull { it.height } ?: 0
        layout(constraints.constrainWidth(width), height) {
            var offset = 0
            buttons.forEach { button ->
                if (stack) {
                    button.placeRelative(0, offset)
                    offset += button.height + gap
                } else {
                    button.placeRelative(offset, (height - button.height) / 2)
                    offset += button.width + gap
                }
            }
        }
    }
}

/** True where a corner or sheet already draws the surface, so the first panel inside it draws none. */
internal val LocalPanelHost = compositionLocalOf { false }

/** A pop-up's surface in a bottom corner, or its contents across a phone's sheet. */
@Composable
internal fun PopoverPanel(
    sheet: Boolean,
    content: @Composable () -> Unit,
) {
    val profile = LocalDisplayProfile.current
    val isTouch = touch()
    val hosted = @Composable {
        CompositionLocalProvider(
            LocalPanelHost provides true,
            LocalPopover provides true,
            LocalRowShape provides null,
            content = content,
        )
    }
    when {
        sheet -> {
            Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { hosted() }
        }

        isTouch -> {
            Panel(Modifier.widthIn(min = 380.dp, max = 640.dp), content = hosted)
        }

        // The surface reaches the screen's edge. Its contents keep to the safe margins, counting their own 24 dp.
        else -> {
            Panel(Modifier.widthIn(min = 380.dp)) {
                Box(
                    Modifier.padding(end = profile.safeHorizontal - 24.dp, bottom = profile.safeVertical - 24.dp),
                    propagateMinConstraints = true,
                ) { Popover(content = hosted) }
            }
        }
    }
}

/**
 * A question or a list of values, in the bottom corner or a phone's sheet. One the viewer types in or scans is
 * [centred]. Dialogs have a separate Android view and focus manager, but share the activity's voice.
 */
@Composable
fun PlayerDialog(
    onDismissRequest: (() -> Unit)?,
    centred: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (!centred) {
        CornerWindow(onDismissRequest) { sheet -> PopoverPanel(sheet, content) }
        return
    }
    val feedback = PlayerTheme.feedback
    val dismiss = {
        if (onDismissRequest != null) {
            feedback.play(Cue.Back)
            onDismissRequest()
        }
    }
    val isTouch = touch()
    val page = LocalView.current
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = !isTouch),
    ) {
        if (isTouch) KeepBarsHidden(page)
        FeedbackWindow {
            // Fills a touch screen, because Compose closes a smaller window on any drag that ends outside it.
            Box(if (isTouch) Modifier.fillMaxSize() else Modifier, contentAlignment = Alignment.Center) {
                if (isTouch) Box(Modifier.matchParentSize().closeOnTap(dismiss) { dismiss() })
                Popover(if (isTouch) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier, content)
            }
        }
    }
}

/** A short question or set of actions. Even the title can scroll away to leave room for large text. */
@Composable
fun DialogPanel(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Panel(modifier) {
        Column(
            Modifier.panelScroll().padding(horizontal = 24.dp, vertical = if (touch()) 16.dp else 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PlayerText(title, style = PlayerTheme.type.headline)
            content()
        }
    }
}

/** What a title, a season or a menu item offers. Choosing one closes the menu first. */
@Composable
fun ActionMenu(
    title: String,
    choices: List<ButtonAction>,
    detail: String? = null,
    close: () -> Unit,
) = SideMenu(close) { ActionRows(title, choices, detail = detail, close = close) }

/** The contents of an [ActionMenu]. */
@Composable
fun ActionRows(
    title: String,
    choices: List<ButtonAction>,
    modifier: Modifier = Modifier,
    detail: String? = null,
    close: () -> Unit,
) = CompositionLocalProvider(LocalPopover provides true) {
    val first = remember { FocusRequester() }
    val profile = LocalDisplayProfile.current
    val isTouch = touch()
    val window = LocalWindowInfo.current.containerDpSize
    val vertical =
        when {
            !isTouch -> profile.safeVertical
            useBottomBar(window.width, window.height) -> 12.dp
            else -> 24.dp
        }
    Column(
        modifier
            .semantics { paneTitle = title }
            .panelScroll()
            .padding(
                start = if (isTouch) 16.dp else 24.dp,
                end = if (isTouch) 16.dp else profile.safeHorizontal,
                top = vertical,
                bottom = vertical,
            ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            PlayerText(title, style = if (isTouch) PlayerTheme.type.title else PlayerTheme.type.shelf, maxLines = 2)
            if (detail != null) {
                PlayerText(detail, color = PlayerTheme.colors.onSurfaceVariant, maxLines = 2)
            }
        }
        choices.forEachIndexed { index, choice ->
            ActionRow(choice, close, if (index == 0) Modifier.focusRequester(first) else Modifier)
        }
    }
    // In touch mode a forced focus leaves a ripple under the first label without the keyboard highlight.
    val focusOnOpen = showsFocus()
    LaunchedEffect(Unit) { if (focusOnOpen) first.requestFocus() }
}

@Composable
private fun ActionRow(
    action: ButtonAction,
    close: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    ClickSurface(
        onClick = {
            close()
            action.onClick()
        },
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { role = Role.Button },
        cue = action.cue,
        shape = clickShape(MenuDefaults.selectedItemShape),
        colors = clickColors(containerColor = Color.Transparent, contentColor = colors.onSurface),
        scale = clickScale(FocusScale.ROW),
        glow = clickGlow(focusGlow()),
    ) {
        Bridged {
            Row(
                Modifier.align(Alignment.CenterStart).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                action.icon?.let { Icon(it, null, Modifier.size(22.dp)) } ?: Spacer(Modifier.size(22.dp))
                PlayerText(action.label, style = PlayerTheme.type.label)
            }
        }
    }
}

/** A title the viewer is holding, or whose More button they pressed. */
@Immutable
class TitleHold(
    val title: Title,
    /** Whether Series or Details already has a button beside this one. */
    val linked: Boolean = false,
    /** Plays an episode held on its own series page, where Go to series would lead nowhere. */
    val play: (() -> Unit)? = null,
    /** Takes the title off Continue Watching. */
    val remove: (() -> Unit)? = null,
    /** The colour of the page it is held on. [CatalogTheme] fills it in. */
    internal val seed: Color? = null,
) {
    internal fun on(seed: Color?) = TitleHold(title, linked, play, remove, seed)
}

/** Colours what [hold] opens like the page behind it, because the app draws it outside that page. */
@Composable
fun HoldTheme(
    hold: TitleHold,
    content: @Composable () -> Unit,
) = PosterTheme(hold.seed, content)

/** Opens the menu for a held title. The app provides it, because its actions need a server and the back stack. */
val LocalTitleMenu = staticCompositionLocalOf<((TitleHold) -> Unit)?> { null }

/** What holding [title] does, or null where the app has no menu for it. */
@Composable
fun holdMenu(title: Title): (() -> Unit)? {
    val menu = LocalTitleMenu.current ?: return null
    val playable = title.kind is TitleKind.Movie || title.kind is TitleKind.Episode
    if (!title.available || (!playable && title.kind !is TitleKind.Show)) return null
    return { menu(TitleHold(title)) }
}

/** A picker keeps its title and any actions in place while the list scrolls. */
@Composable
fun MenuPanel(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Panel(modifier) {
        Column(Modifier.padding(if (touch()) 16.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayerText(
                title,
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                if (touch()) PlayerTheme.type.title else PlayerTheme.type.shelf,
                maxLines = 2,
            )
            content()
        }
    }
}

/** The stored value can fall outside the current options, for example after a locale change. */
@Composable
fun <T> ChoiceMenu(
    title: String,
    choices: List<T>,
    selected: T,
    name: (T) -> String,
    modifier: Modifier = Modifier,
    choose: (T) -> Unit,
) {
    val initial = choices.indexOf(selected).coerceAtLeast(0)
    // Leave a glimpse of the previous item so the edge fade doesn't shade the selected row.
    val peek = with(LocalDensity.current) { 32.dp.roundToPx() }
    val list = rememberLazyListState(initial, if (initial > 0) -peek else 0)
    val focus = remember { FocusRequester() }
    val labels = choices.map(name)
    MenuPanel(title, modifier.popoverListWidth(labels + title)) {
        LazyColumn(
            Modifier.frostedEdges(list, vertical = true),
            state = list,
            contentPadding = PaddingValues(vertical = focusRoom),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(choices) { index, option ->
                ChoiceRow(
                    labels[index],
                    null,
                    option == selected,
                    { choose(option) },
                    if (index == initial) Modifier.focusRequester(focus) else Modifier,
                )
            }
        }
        LaunchedEffect(Unit) { if (choices.isNotEmpty()) focus.requestAnnouncedFocus() }
    }
}

/** The value moves below the label before either one needs to truncate. */
@Composable
fun PreferenceRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val isTouch = touch()
    WideRow(
        onClick,
        modifier.fillMaxWidth().heightIn(min = if (isTouch) 48.dp else 40.dp).onFocusChanged { focused = it.isFocused },
        verticalPadding = if (isTouch) 14.dp else 8.dp,
        cue = Cue.Open,
    ) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(label, Modifier.padding(end = 12.dp), style = PlayerTheme.type.bodyLarge)
            val ink =
                if (focused &&
                    showsFocus()
                ) {
                    MaterialTheme.colorScheme.inverseOnSurface
                } else {
                    PlayerTheme.colors.primary
                }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayerText(value, Modifier.weight(1f, fill = false), style = PlayerTheme.type.title, color = ink)
                if (LocalDensity.current.fontScale < 1.4f) {
                    Icon(PlayerIcons.Chevron, null, Modifier.size(18.dp), tint = ink)
                }
            }
        }
    }
}

/**
 * A check and a tonal fill identify the current choice even while the remote is pointing elsewhere. An [icon] for
 * every choice replaces the check.
 */
@Composable
fun ChoiceRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = PlayerIcons.Check.takeIf { selected },
) {
    val colors = MaterialTheme.colorScheme
    val shape = MenuDefaults.selectedItemShape
    SelectSurface(
        selected,
        onClick,
        modifier.fillMaxWidth().heightIn(min = if (touch()) 48.dp else 64.dp),
        shape = selectShape(shape),
        colors =
            selectColors(
                containerColor = Color.Transparent,
                contentColor = colors.onSurface,
                selectedContentColor = colors.onSurface,
            ),
        scale = selectScale(FocusScale.ROW),
        glow = selectGlow(focusGlow()),
    ) {
        Bridged {
            Row(
                Modifier.align(Alignment.CenterStart).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (icon != null) Icon(icon, null, Modifier.size(20.dp)) else Spacer(Modifier.size(20.dp))
                FlowRow(
                    Modifier.weight(1f),
                    maxItemsInEachRow = if (touch()) 1 else 2,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    val gap = if (detail == null || touch()) 0.dp else 12.dp
                    PlayerText(label, Modifier.padding(end = gap), PlayerTheme.type.label)
                    if (detail != null) PlayerText(detail, style = PlayerTheme.type.caption)
                }
            }
        }
    }
}
