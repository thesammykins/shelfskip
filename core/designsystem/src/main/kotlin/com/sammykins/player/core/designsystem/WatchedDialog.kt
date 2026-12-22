package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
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
    PlayerDialog(onDismiss.takeUnless { state == WatchState.Saving }) {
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
    DialogPanel(name, Modifier.width(IntrinsicSize.Max)) {
        if (state == WatchState.Saving) {
            Loading()
        } else {
            if (state == WatchState.Failed) {
                val message =
                    if (group) {
                        "Couldn’t update all episodes. Some may have changed."
                    } else {
                        "Couldn’t update the watched status."
                    }
                PlayerText(message)
            }
            val focus = remember { FocusRequester() }
            val target = if (group) "all episodes " else ""
            val first = Modifier.fillMaxWidth().focusRequester(focus)
            if (onSeasons != null) WideRow(onSeasons, first, cue = Cue.Open) { PlayerText("Choose season") }
            WideRow({ select(!watched) }, if (onSeasons == null) first else Modifier.fillMaxWidth()) {
                PlayerText(if (watched) "Mark ${target}unwatched" else "Mark ${target}watched")
            }
            if (group && !watched) {
                WideRow({ select(false) }, Modifier.fillMaxWidth()) { PlayerText("Mark all episodes unwatched") }
            }
            PlayerButton(ButtonAction("Cancel", onDismiss, cue = Cue.Back))
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

@Preview(widthDp = 360, heightDp = 400)
@Composable
private fun WatchedPreview() =
    DialogPreview {
        WatchedChoices("Night Current", false, true, WatchState.Ready, {}, {}, {})
    }

@Preview(widthDp = 360, heightDp = 320)
@Composable
private fun WatchedErrorPreview() =
    DialogPreview {
        WatchedChoices("Night Current", true, false, WatchState.Failed, {}, null, {})
    }

@Preview(widthDp = 320, heightDp = 600, fontScale = 1.6f)
@Composable
private fun WatchedSeasonErrorPreview() =
    DialogPreview(input = Input.Touch) {
        WatchedChoices("Night Current · Season 1", false, true, WatchState.Failed, {}, null, {})
    }
