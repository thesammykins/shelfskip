package com.sammykins.player.core.designsystem

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    BoxWithConstraints(modifier.popoverSize()) {
        // Scale controls, spacing and type together, independently of the user's text size.
        val scale = if (touch()) 1f else (maxWidth / 672.dp).coerceIn(0.9f, 1.25f)
        val base = LocalDensity.current
        val density = remember(base, scale) { Density(base.density * scale, base.fontScale) }
        CompositionLocalProvider(LocalPopover provides true, LocalDensity provides density, content = content)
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

/** Dialogs have a separate Android view and focus manager, but share the activity's voice. */
@Composable
fun PlayerDialog(
    onDismissRequest: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val feedback = PlayerTheme.feedback
    val dismiss = {
        if (onDismissRequest != null) {
            feedback.play(Cue.Back)
            onDismissRequest()
        }
    }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        FeedbackWindow {
            Box(contentAlignment = Alignment.Center) {
                // The safe margins are inside the dialog window, outside the panel.
                if (touch() && onDismissRequest != null) {
                    Box(Modifier.matchParentSize().pointerInput(dismiss) { detectTapGestures { dismiss() } })
                }
                Popover(content = content)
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
        LaunchedEffect(Unit) { if (choices.isNotEmpty()) focus.requestFocus() }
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
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
                selectedContainerColor = colors.secondaryContainer,
                selectedContentColor = colors.onSurface,
                focusedSelectedContainerColor = colors.inverseSurface,
                focusedSelectedContentColor = colors.inverseOnSurface,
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
