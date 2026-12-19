package com.sammykins.player.feature.player

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.then
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CastPlayer
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.feature.player.CastState.Failure
import kotlinx.coroutines.flow.first

@Composable
internal fun castPicker(sender: CastPlayback): () -> Unit {
    val context = LocalContext.current
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) sender.discover() else sender.state = Failure.Permission
        }
    val open = {
        if (Build.VERSION.SDK_INT >= 37 &&
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            sender.discover()
        }
    }
    val state = sender.state
    if (state != CastState.Local) {
        var picking by remember(sender) { mutableStateOf(false) }
        // A failure names no receiver, so its message names the one that was being connected.
        var name by remember(sender) { mutableStateOf<String?>(null) }
        when (state) {
            is CastState.Connecting -> name = state.name
            is CastState.Code -> name = state.name
            else -> Unit
        }
        val cancel = { sender.leave(true) }
        if (picking && state is CastState.Choosing) {
            QualityDialog(sender) { picking = false }
        } else {
            PlayerDialog(cancel) {
                if (state is CastState.Code) {
                    CastCode(state, cancel)
                } else {
                    CastChoices(state, cancel, {
                        cancel()
                        open()
                        picking = state == Failure.Unsupported
                    }, sender.quality, name) { picking = true }
                }
            }
        }
    }
    return open
}

@Composable
private fun QualityDialog(
    sender: CastPlayback,
    close: () -> Unit,
) {
    PlayerDialog(close) {
        QualityChoices(sender.qualities, sender.quality, close) {
            sender.choose(it)
            close()
        }
    }
}

@Composable
private fun QualityChoices(
    qualities: List<CastQuality>,
    selected: CastQuality,
    cancel: () -> Unit,
    choose: (CastQuality) -> Unit,
) {
    DialogPanel("Cast quality", Modifier.width(IntrinsicSize.Max)) {
        qualities.forEach { option ->
            if (option.open == null) {
                PlayerText("${option.label} · ${option.detail}")
            } else {
                ChoiceRow(option.label, option.detail, option === selected, { choose(option) })
            }
        }
        PlayerButton(ButtonAction("Cancel", cancel), Modifier.fillMaxWidth())
    }
}

@Composable
private fun CastChoices(
    state: CastState,
    cancel: () -> Unit,
    retry: () -> Unit,
    quality: CastQuality,
    name: String?,
    changeQuality: () -> Unit,
) {
    val receiver = name ?: "The receiver"
    val empty = state is CastState.Choosing && state.devices.isEmpty() && !state.searching
    val title =
        when (state) {
            is CastState.Choosing -> if (empty) "No devices found" else "Cast to"
            is CastState.Connecting -> "Connecting to ${state.name}…"
            Failure.Unsupported -> "Can’t cast this file"
            Failure.Network -> "Can’t reach the TV"
            Failure.Permission -> "Local network access needed"
            Failure.Lost -> "Casting stopped"
            Failure.Unavailable -> "Cast is unavailable"
            Failure.Refused -> "$receiver didn’t connect"
            Failure.Busy -> "$receiver isn’t taking codes"
            else -> return
        }
    DialogPanel(title, Modifier.width(IntrinsicSize.Max)) {
        when {
            empty || state == Failure.Network -> {
                PlayerText("Check that both devices are on the same Wi-Fi.")
            }

            state is CastState.Choosing -> {
                val supported = quality.open != null
                val label = if (supported) quality.label else "Choose a version"
                ChoiceRow("Quality", label, false, changeQuality)
                if (state.devices.isEmpty()) Loading()
                state.devices.forEach {
                    ChoiceRow(it.name, it.detail, false, if (supported) it.select else changeQuality)
                }
            }

            state is CastState.Connecting -> {
                Loading()
            }

            state == Failure.Unsupported -> {
                PlayerText("Try another quality or keep watching on this device.")
            }

            state == Failure.Permission -> {
                PlayerText("Allow local network access for Shelfskip in Settings to cast.")
            }

            state == Failure.Unavailable -> {
                PlayerText("Check that Google Play services is up to date.")
            }

            state == Failure.Lost -> {
                PlayerText("Playback is paused here at your last TV position.")
            }

            state == Failure.Refused -> {
                PlayerText("Accept the AirPlay request on its screen.")
            }

            state == Failure.Busy -> {
                PlayerText("Try again in a few minutes.")
            }
        }
        // A receiver taking no codes refuses the next try too, so that one offers only the way back.
        if (empty || (state is Failure && state != Failure.Busy)) {
            val retryLabel =
                when {
                    empty -> "Search again"
                    state == Failure.Unsupported -> "Choose another quality"
                    else -> "Try again"
                }
            PlayerButton(ButtonAction(retryLabel, retry, primary = true), Modifier.fillMaxWidth())
        }
        val label = if (state is Failure || empty) "Back to player" else "Cancel"
        PlayerButton(ButtonAction(label, cancel, primary = state == Failure.Busy), Modifier.fillMaxWidth())
    }
}

/** The fourth digit sends the code: there is nothing else to press. */
@Composable
private fun CastCode(
    state: CastState.Code,
    cancel: () -> Unit,
) {
    DialogPanel("Enter the code on ${state.name}") {
        // A rejected code is asked for again as a new state, which starts an empty field.
        key(state) {
            val typed = rememberTextFieldState()
            val focus = remember { FocusRequester() }
            val colors = PlayerTheme.colors
            BasicTextField(
                state = typed,
                modifier = Modifier.focusRequester(focus).semantics { contentDescription = "Code" },
                inputTransformation =
                    InputTransformation.maxLength(CODE_DIGITS).then {
                        if (!asCharSequence().all(Char::isDigit)) revertAllChanges()
                    },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                lineLimits = TextFieldLineLimits.SingleLine,
                decorator = {
                    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(CODE_DIGITS) { index ->
                            val shape = RoundedCornerShape(14.dp)
                            Box(
                                Modifier
                                    .size(56.dp)
                                    .background(colors.surfaceContainerHigh, shape)
                                    .then(
                                        if (index == typed.text.length) {
                                            Modifier.border(2.dp, colors.primary, shape)
                                        } else {
                                            Modifier
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                PlayerText(
                                    typed.text
                                        .getOrNull(index)
                                        ?.toString()
                                        .orEmpty(),
                                    style = PlayerTheme.type.headline,
                                )
                            }
                        }
                    }
                },
            )
            // A preview has no keyboard to open.
            val live = !LocalInspectionMode.current
            LaunchedEffect(Unit) {
                if (live) focus.requestFocus()
                state.submit(snapshotFlow { typed.text.toString() }.first { it.length == CODE_DIGITS })
            }
        }
        if (state.rejected) {
            PlayerText(
                "That code didn’t match. Enter the code on ${state.name} again.",
                color = PlayerTheme.colors.error,
            )
        }
        PlayerButton(ButtonAction("Cancel", cancel), Modifier.fillMaxWidth())
    }
}

private const val CODE_DIGITS = 4

@Composable
internal fun CastRemote(
    sender: CastPlayback,
    remote: CastState.Remote,
    title: String,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val here = { sender.leave(true) }
    BackHandler { menu = true }
    CastPlayer(
        remote.name,
        title,
        durationMs,
        remote.positionMs,
        remote.playing,
        toggle = { sender.play(!remote.playing) },
        seek = sender.seek,
        playHere = here,
        menu = { menu = true },
        modifier = modifier,
        quality = if (sender.switching) "Switching…" else sender.quality.label,
        changeQuality = { if (!sender.switching) picking = true },
    )
    if (picking) {
        QualityDialog(sender) { picking = false }
    } else if (sender.qualityFailed) {
        val dismiss = { sender.qualityFailed = false }
        PlayerDialog(dismiss) {
            DialogPanel("Can’t switch quality") {
                PlayerButton(ButtonAction("Keep watching", dismiss, primary = true))
            }
        }
    } else if (menu) {
        PlayerDialog({ menu = false }) {
            CastMenu(remote.name, here, { sender.leave(false) }, { menu = false })
        }
    }
}

@Composable
private fun CastMenu(
    device: String,
    here: () -> Unit,
    stop: () -> Unit,
    cancel: () -> Unit,
) {
    DialogPanel(device, Modifier.width(IntrinsicSize.Max)) {
        PlayerButton(ButtonAction("Play here", here, primary = true), Modifier.fillMaxWidth())
        PlayerButton(ButtonAction("Stop casting", stop), Modifier.fillMaxWidth())
        PlayerButton(ButtonAction("Cancel", cancel), Modifier.fillMaxWidth())
    }
}

@Preview(widthDp = 360, heightDp = 380)
@Composable
private fun CastMenuPreview() {
    DialogPreview(input = Input.Touch) { CastMenu("Living room", {}, {}, {}) }
}

@Preview(widthDp = 320, heightDp = 380)
@Composable
private fun CastPausedPreview() {
    DialogPreview(input = Input.Touch) {
        CastPlayer("Living room", "Southern Passage", 6_240_000, 1_927_000, false, {
        }, {}, {}, {}, quality = "Up to 720p", changeQuality = {})
    }
}

private class CastExamples : PreviewParameterProvider<CastState> {
    override val values =
        sequenceOf(
            CastState.Choosing(listOf(CastState.Device("Living room") {}, CastState.Device("Den TV") {}), true),
            CastState.Choosing(
                listOf(
                    CastState.Device("Living room") {},
                    CastState.Device("Living room", "AirPlay") {},
                    CastState.Device("Office Mac", "AirPlay") {},
                ),
                false,
            ),
            CastState.Choosing(emptyList(), true),
            CastState.Choosing(emptyList(), false),
            CastState.Connecting("Living room"),
            *Failure.entries.toTypedArray(),
        )
}

@Preview(widthDp = 360, heightDp = 380)
@Composable
private fun CastPickerPreview(
    @PreviewParameter(CastExamples::class) state: CastState,
) {
    DialogPreview(input = Input.Touch) { CastChoices(state, {}, {}, examples.first(), "Office Mac", {}) }
}

/** The same picker under a remote, where the kind sits beside the name. */
@Preview(widthDp = 560, heightDp = 380)
@Composable
private fun CastKindsRemotePreview() {
    DialogPreview {
        CastChoices(
            CastState.Choosing(
                listOf(
                    CastState.Device("Living room") {},
                    CastState.Device("Living room", "AirPlay") {},
                    CastState.Device("Office Mac", "AirPlay") {},
                ),
                false,
            ),
            {},
            {},
            examples.first(),
            null,
            {},
        )
    }
}

private class CodeExamples : PreviewParameterProvider<Boolean> {
    override val values = sequenceOf(false, true)
}

@Preview(widthDp = 360, heightDp = 380)
@Composable
private fun CastCodePreview(
    @PreviewParameter(CodeExamples::class) rejected: Boolean,
) {
    DialogPreview(input = Input.Touch) { CastCode(CastState.Code("Office Mac", rejected) {}, {}) }
}

private val examples =
    listOf(
        CastQuality("Original", "4K · HDR10 · 24000 kbps") { error("Preview") },
        CastQuality("1080p", "SDR · 6200 kbps") { error("Preview") },
        CastQuality("Up to 1080p", "Convert · 8 Mbps") { error("Preview") },
        CastQuality("Up to 720p", "Convert · 4 Mbps") { error("Preview") },
    )

@Preview(widthDp = 360, heightDp = 458)
@Composable
private fun CastQualityPreview() {
    DialogPreview(input = Input.Touch) { QualityChoices(examples, examples.first(), {}, {}) }
}

@Preview(widthDp = 320, heightDp = 412)
@Composable
private fun CastConversionPreview() {
    val options = listOf(CastQuality("Original", "Not supported on Cast", null)) + examples.drop(1)
    DialogPreview(input = Input.Touch) { QualityChoices(options, options.last(), {}, {}) }
}
