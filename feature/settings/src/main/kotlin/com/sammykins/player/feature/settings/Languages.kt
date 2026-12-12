package com.sammykins.player.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.SubtitleMode
import java.util.Locale

@Composable
internal fun LanguageSection(
    value: LanguageDefaults,
    change: (LanguageDefaults) -> Unit,
) {
    Picker("Audio language", value.audio, ::languages, ::languageName) { change(value.copy(audio = it)) }
    Picker("Subtitles", value.mode, { SubtitleMode.entries }, {
        if (it == SubtitleMode.Foreign) "Foreign audio only" else it.name
    }) { change(value.copy(mode = it)) }
    Picker("Subtitle language", value.subtitles, ::languages, ::languageName) { change(value.copy(subtitles = it)) }
}

private fun languageName(code: String?) = code?.let { Locale.forLanguageTag(it).displayLanguage } ?: "Automatic"

private fun languages(): List<String?> {
    val first = listOf(null, Locale.getDefault().language, "en").distinct()
    return first + (LanguagePreferences.languages - first.toSet()).sortedBy(::languageName)
}

@Composable
private fun <T> Picker(
    title: String,
    selected: T,
    options: () -> List<T>,
    name: (T) -> String,
    choose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Labelled(title) { PlayerButton(ButtonAction(name(selected), { open = true }), Modifier.padding(start = 8.dp)) }
    if (open) {
        Dialog(onDismissRequest = { open = false }) {
            val choices = remember { options() }
            val focus = remember { FocusRequester() }
            Panel(Modifier.width(360.dp)) {
                Column(Modifier.padding(16.dp)) {
                    PlayerText(title, Modifier.padding(12.dp), style = PlayerTheme.type.title)
                    LazyColumn(
                        Modifier.heightIn(max = 360.dp),
                        state = rememberLazyListState(choices.indexOf(selected)),
                    ) {
                        items(choices) { option ->
                            ChoiceRow(name(option), null, option == selected, {
                                choose(option)
                                open = false
                            }, if (option == selected) Modifier.focusRequester(focus) else Modifier)
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}
