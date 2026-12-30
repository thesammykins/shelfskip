package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun CatalogFrame(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    poster: ImageBitmap?,
    modifier: Modifier = Modifier,
    servers: ServerFilter? = null,
    /** A page opened from another, such as See all, rather than from the menu. */
    opened: Boolean = false,
    content: @Composable () -> Unit,
) {
    CatalogTheme(poster) {
        // The top bar has room beside the name. Elsewhere the picker leads the page.
        val inBar = !touch() && LocalLayout.current == Layout.Backdrop
        val picker: (@Composable () -> Unit)? = if (inBar && servers != null) ({ ServerMenu(servers) }) else null
        val showAll = servers?.takeIf { it.selected != null }?.let { filter -> { filter.onSelect(null) } }
        ScreenShell(
            destinations,
            selected,
            onSelect,
            modifier,
            leading = picker,
            opened = opened,
            onLeave = showAll,
        ) {
            Column(Modifier.fillMaxSize()) {
                if (servers != null) ServerPicker(servers, menu = !inBar)
                if (servers == null || servers.hasResults) {
                    content()
                } else if (servers.connecting) {
                    CatalogLoading()
                }
            }
        }
    }
}

/** A page with nothing to browse: what happened, and what to do next. The first action takes focus. */
@Composable
fun CatalogStatus(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    actions: List<ButtonAction> = emptyList(),
    takeFocus: Boolean = true,
) {
    val colors = PlayerTheme.colors
    val focus = remember { FocusRequester() }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.panelScroll().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Box(
                Modifier.size(104.dp).background(colors.secondaryContainer, avatarShape(0)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(44.dp), tint = colors.onSecondaryContainer) }
            PlayerText(text, style = PlayerTheme.type.headline.copy(textAlign = TextAlign.Center))
            // Three buttons don't fit across a phone.
            val rows = if (touch() && actions.size > 2) listOf(actions.take(1), actions.drop(1)) else listOf(actions)
            if (actions.isNotEmpty()) {
                Column(
                    Modifier.focusRequester(focus),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { rows.forEach { ButtonGroup(it) } }
            }
        }
    }
    if (takeFocus && actions.isNotEmpty()) LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Loading belongs in the middle of the space the content will fill. */
@Composable
fun CatalogLoading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading(Modifier.size(64.dp)) }
}

@Composable
fun CatalogMessage(
    text: String,
    modifier: Modifier = Modifier,
    retry: (() -> Unit)? = null,
) {
    Column(modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PlayerText(text, style = PlayerTheme.type.bodyLarge)
        if (retry != null) PlayerButton(ButtonAction("Try again", onClick = retry))
    }
}

@Composable
fun CatalogQueryField(
    query: String,
    onQueryChange: (String) -> Unit,
    editing: Boolean,
    onStartEditing: () -> Unit,
    onDoneEditing: () -> Unit,
    focusRequester: FocusRequester,
    prompt: String,
    modifier: Modifier = Modifier,
    /** The keyboard's [action] key. [onDoneEditing] also runs when the viewer only moves away. */
    onSearch: () -> Unit = onDoneEditing,
    action: ImeAction = ImeAction.Search,
    /** Higher than the panel it sits on, so its edges show. */
    level: PanelLevel = PanelLevel.Default,
    maxWidth: Dp = 400.dp,
) {
    // Down from the text field ends editing and moves on to the results, once the field has turned back
    // into its row.
    var downRepeats by remember { mutableStateOf<Int?>(null) }
    val focusManager = LocalFocusManager.current
    val feedback = PlayerTheme.feedback
    if (editing) {
        Panel(modifier.widthIn(max = maxWidth).fillMaxWidth(), level = level, shape = PanelShape.Pill) {
            val color = PlayerTheme.colors.onSurface
            Row(Modifier.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(PlayerIcons.Search, null, Modifier.size(22.dp), tint = PlayerTheme.colors.onSurfaceVariant)
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier =
                        Modifier
                            .focusRequester(
                                focusRequester,
                            ).fillMaxWidth()
                            .padding(start = 12.dp, end = 20.dp, top = 14.dp, bottom = 14.dp)
                            .onPreviewKeyEvent {
                                if (it.key != Key.DirectionDown) return@onPreviewKeyEvent false
                                if (it.type == KeyEventType.KeyDown) {
                                    downRepeats = it.nativeKeyEvent.repeatCount
                                    onDoneEditing()
                                }
                                true
                            }.semantics {
                                contentDescription =
                                    prompt
                            },
                    textStyle = PlayerTheme.type.bodyLarge.copy(color = color),
                    cursorBrush = SolidColor(color),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = action),
                    keyboardActions = KeyboardActions { onSearch() },
                    decorationBox = { textField ->
                        Box {
                            if (query.isEmpty()) {
                                PlayerText(
                                    prompt,
                                    color = PlayerTheme.colors.onSurfaceVariant,
                                    style = PlayerTheme.type.bodyLarge,
                                    maxLines = 1,
                                )
                            }
                            textField()
                        }
                    },
                )
            }
        }
    } else {
        LaunchedEffect(Unit) {
            val repeats = downRepeats ?: return@LaunchedEffect
            downRepeats = null
            // Let the screen's own focus request for the row land first.
            withFrameNanos {}
            focusRequester.requestFocus()
            if (focusManager.moveFocus(FocusDirection.Down) && repeats == 0) feedback.play(Cue.Move)
        }
        WideRow(
            onClick = onStartEditing,
            modifier =
                modifier.focusRequester(focusRequester).widthIn(max = maxWidth).fillMaxWidth().semantics {
                    contentDescription =
                        prompt
                },
            shape = Pill,
            horizontalPadding = 18.dp,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(PlayerIcons.Search, null, Modifier.size(22.dp))
                PlayerText(query.ifBlank { prompt }, style = PlayerTheme.type.bodyLarge, maxLines = 1)
            }
        }
    }
}
