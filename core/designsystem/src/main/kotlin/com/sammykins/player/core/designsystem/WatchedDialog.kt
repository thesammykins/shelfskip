package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class WatchState { Ready, Saving, Failed }

@Composable
fun WatchedDialog(
    name: String,
    watched: Boolean,
    group: Boolean,
    onDismiss: () -> Unit,
    onChange: suspend (Boolean) -> Unit,
    onSeasons: (() -> Unit)? = null,
) {
    var state by remember { mutableStateOf(WatchState.Ready) }
    val scope = rememberCoroutineScope()
    Dialog({ if (state != WatchState.Saving) onDismiss() }) {
        WatchedChoices(name, watched, group, state, onDismiss, onSeasons) { value ->
            if (state != WatchState.Saving) {
                state = WatchState.Saving
                scope.launch {
                    try {
                        onChange(value)
                        onDismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        state = WatchState.Failed
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchedChoices(
    name: String,
    watched: Boolean,
    group: Boolean,
    state: WatchState,
    onDismiss: () -> Unit,
    onSeasons: (() -> Unit)?,
    select: (Boolean) -> Unit,
) {
    Panel(Modifier.widthIn(max = 380.dp)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlayerText(name, style = PlayerTheme.type.title, maxLines = 2)
            if (state == WatchState.Saving) {
                Loading()
            } else {
                if (state == WatchState.Failed) PlayerText("Plex couldn’t update the watched status.")
                val focus = remember { FocusRequester() }
                val target = if (group) "all episodes " else ""
                val first = Modifier.fillMaxWidth().focusRequester(focus)
                if (onSeasons != null) WideRow(onSeasons, first) { PlayerText("Choose season") }
                WideRow({ select(!watched) }, if (onSeasons == null) first else Modifier.fillMaxWidth()) {
                    PlayerText(if (watched) "Mark ${target}unwatched" else "Mark ${target}watched")
                }
                if (group && !watched) {
                    WideRow({ select(false) }, Modifier.fillMaxWidth()) { PlayerText("Mark all episodes unwatched") }
                }
                PlayerButton(ButtonAction("Cancel", onDismiss))
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }
}

@Preview(widthDp = 360, heightDp = 400)
@Composable
private fun WatchedPreview() =
    PlayerTheme {
        WatchedChoices("Night Current", false, true, WatchState.Ready, {}, {}, {})
    }

@Preview(widthDp = 360, heightDp = 320)
@Composable
private fun WatchedErrorPreview() =
    PlayerTheme {
        WatchedChoices("Night Current", true, false, WatchState.Failed, {}, null, {})
    }
