package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
fun CatalogFrame(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    backdrop: String?,
    seed: Color?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    PosterTheme(seed) {
        ScreenShell(
            destinations = destinations,
            selected = selected,
            onSelect = onSelect,
            modifier = modifier,
            artwork = { CatalogBackdrop(backdrop) },
            hero = {},
            rows = {
                // Floating keeps some of its panel's art in view, but leaves a full row of posters with labels.
                val height = if (LocalLayout.current == Layout.Floating) 400.dp else 460.dp
                Box(
                    if (touch()) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = height),
                ) { content() }
            },
        )
    }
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
    modifier: Modifier = Modifier,
) {
    val prompt = "Search Plex library"
    // Down from the text field ends editing and moves on to the results, once the field has turned back
    // into its row.
    var leaveDown by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    if (editing) {
        Panel(modifier.widthIn(max = 400.dp).fillMaxWidth(), shape = PanelShape.Pill) {
            val color = PlayerTheme.colors.onSurface
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier =
                    Modifier
                        .focusRequester(
                            focusRequester,
                        ).fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .onPreviewKeyEvent {
                            if (it.key != Key.DirectionDown) return@onPreviewKeyEvent false
                            if (it.type == KeyEventType.KeyDown) {
                                leaveDown = true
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
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onDoneEditing() }),
                decorationBox = { textField ->
                    Box {
                        if (query.isEmpty()) {
                            PlayerText(
                                prompt,
                                color = PlayerTheme.colors.onSurfaceVariant,
                                style = PlayerTheme.type.bodyLarge,
                            )
                        }
                        textField()
                    }
                },
            )
        }
    } else {
        LaunchedEffect(Unit) {
            if (leaveDown) {
                leaveDown = false
                // Let the screen's own focus request for the row land first.
                withFrameNanos {}
                focusRequester.requestFocus()
                focusManager.moveFocus(FocusDirection.Down)
            }
        }
        WideRow(
            onClick = onStartEditing,
            modifier =
                modifier.focusRequester(focusRequester).widthIn(max = 400.dp).fillMaxWidth().semantics {
                    contentDescription =
                        prompt
                },
        ) {
            PlayerText(query.ifBlank { prompt }, style = PlayerTheme.type.bodyLarge, maxLines = 1)
        }
    }
}
