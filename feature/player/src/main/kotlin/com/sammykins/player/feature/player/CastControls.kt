package com.sammykins.player.feature.player

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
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
import com.sammykins.player.feature.player.CastState.Failure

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
        val cancel = { sender.leave(true) }
        if (picking && state is CastState.Choosing) {
            QualityDialog(sender) { picking = false }
        } else {
            PlayerDialog(cancel) {
                CastChoices(state, cancel, {
                    cancel()
                    open()
                    picking = state == Failure.Unsupported
                }, sender.quality) { picking = true }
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
    DialogPanel("Cast quality") {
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
    changeQuality: () -> Unit,
) {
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
            else -> return
        }
    DialogPanel(title) {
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
                    ChoiceRow(it.name, null, false, if (supported) it.select else changeQuality)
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
        }
        if (empty || state is Failure) {
            val retryLabel =
                when {
                    empty -> "Search again"
                    state == Failure.Unsupported -> "Choose another quality"
                    else -> "Try again"
                }
            PlayerButton(ButtonAction(retryLabel, retry, primary = true), Modifier.fillMaxWidth())
        }
        val label = if (state is Failure || empty) "Back to player" else "Cancel"
        PlayerButton(ButtonAction(label, cancel), Modifier.fillMaxWidth())
    }
}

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
                PlayerButton(ButtonAction("Keep watching", dismiss, primary = true), Modifier.fillMaxWidth())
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
    DialogPanel(device) {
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
    DialogPreview(input = Input.Touch) { CastChoices(state, {}, {}, examples.first(), {}) }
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
