package com.sammykins.player.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.popoverFieldWidth
import com.sammykins.player.model.SubtitleProvider

@Composable
internal fun SubtitleProviderRow(
    provider: SubtitleProvider,
    choose: (SubtitleProvider) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val name = if (provider.browser) "Plex + ${provider.label}" else provider.label
    PreferenceRow("Subtitle provider", name, { open = true })
    if (open) {
        val cancel = { open = false }
        PlayerDialog(cancel, centred = true) {
            ProviderEditor(provider.address, cancel) {
                choose(it)
                open = false
            }
        }
    }
}

@Composable
private fun ProviderEditor(
    initial: String,
    cancel: () -> Unit,
    save: (SubtitleProvider) -> Unit,
) {
    // Keep pasted text out of Android saved state. Only a recognized provider can be persisted.
    val field = remember { TextFieldState(initial) }
    val text = field.text.toString()
    val selected = SubtitleProvider.fromUrl(text)
    val start = remember { FocusRequester() }
    val colors = PlayerTheme.colors
    var focused by remember { mutableStateOf(false) }
    DialogPanel("Subtitle provider", Modifier.popoverFieldWidth()) {
        PlayerText("Provider URL", style = PlayerTheme.type.caption)
        BasicTextField(
            state = field,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Provider URL" }
                    .onFocusChanged { focused = it.isFocused }
                    .background(
                        if (focused) colors.primaryContainer else colors.surfaceContainerHigh,
                        RoundedCornerShape(16.dp),
                    ).padding(14.dp),
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle =
                PlayerTheme.type.body.copy(
                    color = if (focused) colors.onPrimaryContainer else colors.onSurface,
                ),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        val message =
            when (selected) {
                null -> {
                    if (listOf("subdl.com", "subsource.net", "opensubtitles.com").any { text.contains(it, true) }) {
                        "This service needs an API key. Choose a provider below."
                    } else {
                        "Unsupported URL. Choose a site below or clear the field for Plex."
                    }
                }

                SubtitleProvider.Plex -> {
                    "Plex searches OpenSubtitles."
                }

                SubtitleProvider.Stremio -> {
                    "Stremio receives the IMDb ID and episode number."
                }

                else -> {
                    "${selected.label} opens in a browser. Plex stays in the player."
                }
            }
        PlayerText(
            message,
            style = PlayerTheme.type.caption,
            color = if (selected == null) colors.error else colors.onSurfaceVariant,
        )
        SubtitleProvider.entries.forEach { option ->
            ChoiceRow(
                option.label,
                if (option.browser) "Browser only" else "In player",
                option == selected,
                { field.setTextAndPlaceCursorAtEnd(option.address) },
                if (option == selected) Modifier.focusRequester(start) else Modifier,
            )
        }
        ButtonGroup(
            buildList {
                add(ButtonAction("Cancel", cancel))
                if (selected != null) add(ButtonAction("Save", { save(selected) }, primary = true))
            },
        )
    }
    LaunchedEffect(Unit) { if (SubtitleProvider.fromUrl(initial) != null) start.requestFocus() }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ProviderPreview() = DialogPreview { ProviderEditor(SubtitleProvider.SubtitleCat.address, {}) {} }

@Preview(widthDp = 360, heightDp = 740)
@Composable
private fun InvalidProviderPreview() =
    DialogPreview(input = Input.Touch) {
        ProviderEditor("https://example.org", {}) {}
    }
