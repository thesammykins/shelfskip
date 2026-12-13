package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Dialogs have a separate Android view and focus manager, but share the activity's voice. */
@Composable
fun PlayerDialog(
    onDismissRequest: (() -> Unit)?,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    val feedback = PlayerTheme.feedback
    Dialog(
        onDismissRequest = {
            if (onDismissRequest != null) {
                feedback.play(Cue.Back)
                onDismissRequest()
            }
        },
        properties = properties,
    ) { FeedbackWindow(content) }
}

/** A short question or set of actions. Even the title can scroll away to leave room for large text. */
@Composable
fun DialogPanel(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Panel(modifier.widthIn(max = 488.dp)) {
        Column(
            Modifier.panelScroll().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
    Panel(modifier.width(380.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayerText(
                title,
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                PlayerTheme.type.title,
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
    MenuPanel(title, modifier) {
        LazyColumn(
            Modifier.heightIn(max = 360.dp).frostedEdges(list, vertical = true),
            state = list,
            contentPadding = PaddingValues(vertical = focusRoom),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(choices) { index, option ->
                ChoiceRow(
                    name(option),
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

/** A check and a tonal fill identify the current choice even while the remote is pointing elsewhere. */
@Composable
fun ChoiceRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MenuDefaults.selectedItemShape
    SelectSurface(
        selected,
        onClick,
        modifier.fillMaxWidth().heightIn(min = 48.dp),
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
                if (selected) Icon(PlayerIcons.Check, null, Modifier.size(20.dp)) else Spacer(Modifier.size(20.dp))
                val stack = touch() || LocalDensity.current.fontScale > 1.3f
                Column(Modifier.weight(1f)) {
                    PlayerText(label, style = PlayerTheme.type.label)
                    if (stack && detail != null) PlayerText(detail, style = PlayerTheme.type.caption)
                }
                if (!stack && detail != null) PlayerText(detail, style = PlayerTheme.type.caption)
            }
        }
    }
}
