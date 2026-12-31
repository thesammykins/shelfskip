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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CastPlayer
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.Popover
import com.sammykins.player.core.designsystem.popoverFieldWidth
import com.sammykins.player.feature.player.CastState.Failure
import com.sammykins.player.model.PlaybackCues
import kotlinx.coroutines.flow.first

@Composable
internal fun castPicker(
    sender: CastPlayback,
    prepare: () -> Unit,
): (() -> Unit)? {
    val context = LocalContext.current
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) sender.discover() else sender.state = Failure.Permission
        }
    // Android 17 lets the app look only once allowed. Until then the button stays, to ask.
    val allowed =
        Build.VERSION.SDK_INT < 37 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    val open = {
        sender.target = null
        if (!allowed) {
            permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            sender.discover()
        }
    }
    val state = sender.state
    var found by remember(sender) { mutableStateOf(false) }
    // The picker does its own looking, so this one stops while it is open.
    if (allowed && state == CastState.Local) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(sender, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { sender.watch { found = it } }
        }
    }
    if (state != CastState.Local) {
        val target = sender.target
        val cancel = { sender.leave(true) }
        when {
            target != null && (state == Failure.Unsupported || state == Failure.Conversion) -> {
                LaunchedEffect(sender, state) { sender.retryQuality() }
            }

            state is CastState.Choosing && target != null -> {
                QualityDialog(sender, target, state) { sender.target = null }
            }

            state is CastState.Code -> {
                PlayerDialog(cancel, centred = true) { CastCode(state, cancel) }
            }

            state is CastState.Password -> {
                PlayerDialog(cancel, centred = true) { CastPassword(state, cancel) }
            }

            else -> {
                PlayerDialog(cancel) {
                    CastChoices(state, cancel, {
                        cancel()
                        open()
                    }, target?.name) { sender.target = CastTarget(it) }
                }
            }
        }
    }
    val pick = {
        prepare()
        open()
    }
    return pick.takeIf { !allowed || found }
}

@Composable
private fun QualityDialog(
    sender: CastPlayback,
    target: CastTarget,
    discovery: CastState.Choosing?,
    close: () -> Unit,
) {
    PlayerDialog(close) {
        val current = sender.quality.takeIf { discovery == null }
        val missing = discovery != null && target.find(discovery) == null
        val status =
            when {
                !missing -> null
                discovery?.searching == true -> "Looking for ${target.name}…"
                else -> "This receiver is no longer available."
            }
        QualityChoices(target, sender.qualities, current, status, close) {
            sender.confirm(target, it)
            if (current != null) close()
        }
    }
}

@Composable
private fun QualityChoices(
    target: CastTarget,
    qualities: List<CastQuality>,
    current: CastQuality?,
    status: String?,
    cancel: () -> Unit,
    choose: (CastQuality) -> Unit,
) {
    var selected by remember(target, current, target.rejected) {
        mutableStateOf(current ?: target.initial(qualities.first()))
    }
    DialogPanel(target.name, Modifier.width(IntrinsicSize.Max)) {
        if (status != null) PlayerText(status)
        if (current == null && selected == null) {
            target.error?.let { PlayerText(it, color = PlayerTheme.colors.error) }
        }
        qualities.forEach { option ->
            val reason = target.unavailable(option)
            if (reason != null) {
                PlayerText(
                    "${option.label} · $reason",
                    Modifier.semantics { disabled() },
                    color = PlayerTheme.colors.onSurfaceVariant,
                )
            } else {
                ChoiceRow(option.label, option.detail, option === selected, { selected = option })
            }
        }
        val action = if (current == null) "Cast" else "Change quality"
        val choice = selected
        if (choice != null && choice !== current && status == null) {
            PlayerButton(ButtonAction(action, { choose(choice) }, primary = true), Modifier.fillMaxWidth())
        } else {
            val ink = PlayerTheme.colors.onSurface
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(
                        min = 48.dp,
                    ).background(ink.copy(alpha = 0.12f), RoundedCornerShape(50))
                    .semantics(mergeDescendants = true) { disabled() },
                contentAlignment = Alignment.Center,
            ) {
                PlayerText(action, style = PlayerTheme.type.label, color = ink.copy(alpha = 0.38f))
            }
        }
        PlayerButton(ButtonAction(if (current == null) "Back" else "Cancel", cancel), Modifier.fillMaxWidth())
    }
}

@Composable
private fun CastChoices(
    state: CastState,
    cancel: () -> Unit,
    retry: () -> Unit,
    name: String?,
    pick: (CastState.Device) -> Unit,
) {
    val receiver = name ?: "The receiver"
    val empty = state is CastState.Choosing && state.devices.isEmpty() && !state.searching
    val ownerOnly = (state as? CastState.Choosing)?.ownerOnly.orEmpty()
    val title =
        when (state) {
            is CastState.Choosing -> {
                when {
                    !empty -> "Cast to"
                    ownerOnly.isEmpty() -> "No devices found"
                    else -> "No devices to cast to"
                }
            }

            is CastState.Connecting -> {
                "Connecting to ${state.name}…"
            }

            Failure.Network -> {
                "Can’t reach the TV"
            }

            Failure.Permission -> {
                "Local network access needed"
            }

            Failure.Lost -> {
                "Casting stopped"
            }

            Failure.Unavailable -> {
                "Cast is unavailable"
            }

            Failure.Refused -> {
                "$receiver didn’t connect"
            }

            Failure.Busy -> {
                "$receiver isn’t taking codes"
            }

            else -> {
                return
            }
        }
    DialogPanel(title, Modifier.width(IntrinsicSize.Max)) {
        when {
            empty && ownerOnly.isNotEmpty() -> {
                PlayerText(ownerOnly(ownerOnly))
            }

            empty || state == Failure.Network -> {
                PlayerText("Check that both devices are on the same Wi-Fi.")
            }

            state is CastState.Choosing -> {
                if (state.devices.isEmpty()) Loading()
                state.devices.forEach {
                    ChoiceRow(it.name, it.protocol.label, false, { pick(it) }, icon = PlayerIcons.Cast)
                }
                // Under the rows' names, and only once a row is there: an empty search says it in its own words.
                if (ownerOnly.isNotEmpty() && state.devices.isNotEmpty()) {
                    PlayerText(
                        ownerOnly(ownerOnly),
                        Modifier.padding(start = 48.dp, end = 16.dp),
                        color = PlayerTheme.colors.onSurfaceVariant,
                    )
                }
            }

            state is CastState.Connecting -> {
                Loading()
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
            val retryLabel = if (empty) "Search again" else "Try again"
            PlayerButton(ButtonAction(retryLabel, retry, primary = true), Modifier.fillMaxWidth())
        }
        val label = if (state is Failure || empty) "Back to player" else "Cancel"
        val quiet = state is CastState.Choosing && !empty
        PlayerButton(
            ButtonAction(label, cancel, primary = state == Failure.Busy),
            if (quiet) Modifier else Modifier.fillMaxWidth(),
        )
    }
}

/** Why a Mac that was found is not offered, and the setting on it that changes that. */
private fun ownerOnly(names: List<String>): String {
    val who =
        if (names.size == 1) {
            "${names.single()} takes AirPlay only from its owner’s devices."
        } else {
            "${names.size} Macs take AirPlay only from their owner’s devices."
        }
    return "$who In System Settings, set AirPlay Receiver to Anyone on the Same Network."
}

/** A password has no length to wait for, so Connect or the keyboard's Done sends it. */
@Composable
private fun CastPassword(
    state: CastState.Password,
    cancel: () -> Unit,
) {
    DialogPanel("Enter the AirPlay password for ${state.name}", Modifier.popoverFieldWidth()) {
        // A rejected password is asked for again as a new state, which starts an empty field.
        key(state) {
            // Kept out of Android saved state: it lives only until it is sent.
            val typed = remember { TextFieldState() }
            var shown by remember { mutableStateOf(false) }
            val focus = remember { FocusRequester() }
            val colors = PlayerTheme.colors
            val shape = RoundedCornerShape(14.dp)
            val send = { if (typed.text.isNotEmpty()) state.submit(typed.text.toString()) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceContainerHigh, shape)
                    .border(2.dp, colors.primary, shape)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicSecureTextField(
                    state = typed,
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(vertical = 16.dp)
                            .focusRequester(focus)
                            .semantics { contentDescription = "Password" },
                    textStyle = PlayerTheme.type.body.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    onKeyboardAction = { send() },
                    textObfuscationMode =
                        if (shown) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                )
                PlayerButton(
                    ButtonAction(
                        if (shown) "Hide password" else "Show password",
                        { shown = !shown },
                        if (shown) PlayerIcons.HidePassword else PlayerIcons.ShowPassword,
                        iconOnly = true,
                    ),
                )
            }
            if (state.rejected && typed.text.isEmpty()) {
                PlayerText(
                    "That password didn’t match. Enter the AirPlay password for ${state.name} again.",
                    color = colors.error,
                )
            }
            // A preview has no keyboard to open.
            val live = !LocalInspectionMode.current
            LaunchedEffect(Unit) { if (live) focus.requestFocus() }
            PlayerButton(ButtonAction("Connect", send, primary = true), Modifier.fillMaxWidth())
        }
        PlayerButton(ButtonAction("Cancel", cancel), Modifier.fillMaxWidth())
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
    cues: PlaybackCues,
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
        quality = if (sender.switching) "Switching…" else sender.quality.playing,
        changeQuality = { if (!sender.switching) picking = true },
        skipBack = cues.skipBack.seconds,
        skipForward = cues.skipForward.seconds,
    )
    val target = sender.target
    if (picking && target != null) {
        QualityDialog(sender, target, null) { picking = false }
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
        Column {
            ChoiceRow("Play here", null, false, here, icon = PlayerIcons.Play)
            ChoiceRow("Stop casting", null, false, stop, icon = PlayerIcons.ClosePlayer)
        }
        PlayerButton(ButtonAction("Cancel", cancel))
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

private val livingRoom = CastState.Device("Living room", "tv", CastProtocol.Google) {}
private val receivers =
    listOf(
        livingRoom,
        CastState.Device("Living room", "tv", CastProtocol.AirPlay) {},
        CastState.Device("Office Mac", "mac", CastProtocol.AirPlay) {},
    )

private class CastExamples : PreviewParameterProvider<CastState> {
    override val values =
        sequenceOf(
            CastState.Choosing(listOf(livingRoom), true),
            CastState.Choosing(receivers, false),
            CastState.Choosing(emptyList(), true),
            CastState.Choosing(emptyList(), false),
            CastState.Choosing(receivers.drop(1), false, listOf("MacBook Pro", "Mac mini", "Studio Mac")),
            CastState.Choosing(emptyList(), false, listOf("Office Mac")),
            CastState.Connecting("Living room"),
            *(Failure.entries - setOf(Failure.Unsupported, Failure.Conversion)).toTypedArray(),
        )
}

@Preview(widthDp = 360, heightDp = 500)
@Composable
private fun CastPickerPreview(
    @PreviewParameter(CastExamples::class) state: CastState,
) {
    DialogPreview(input = Input.Touch) { CastChoices(state, {}, {}, "Office Mac", {}) }
}

/** The same picker under a remote, where the kind sits beside the name. */
@Preview(widthDp = 560, heightDp = 480)
@Composable
private fun CastKindsRemotePreview() {
    DialogPreview {
        CastChoices(CastState.Choosing(receivers, false), {}, {}, null, {})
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

@Preview(widthDp = 360, heightDp = 460)
@Composable
private fun CastPasswordPreview(
    @PreviewParameter(CodeExamples::class) rejected: Boolean,
) {
    DialogPreview(input = Input.Touch) { CastPassword(CastState.Password("Living room", rejected) {}, {}) }
}

private val examples =
    listOf(
        CastQuality("Original", "4K · HEVC · Compatibility unknown", CastQuality.Format.Mp4) { error("Preview") },
        CastQuality("Up to 1080p", "Convert · 8 Mbps", CastQuality.Format.Conversion) { error("Preview") },
        CastQuality("Up to 720p", "Convert · 4 Mbps", CastQuality.Format.Conversion) { error("Preview") },
    )

@Preview(widthDp = 360, heightDp = 550)
@Composable
private fun CastQualityPreview() {
    DialogPreview(input = Input.Touch) { QualityChoices(CastTarget(livingRoom), examples, null, null, {}, {}) }
}

@Preview(widthDp = 320, heightDp = 510)
@Composable
private fun CastConversionPreview() {
    val options =
        listOf(
            CastQuality("Original", "MKV · Needs conversion", CastQuality.Format.Unsupported, open = null),
            CastQuality("Direct Stream", "4K · French · AC-3 5.1", CastQuality.Format.Conversion) { error("Preview") },
        ) + examples.drop(1)
    DialogPreview(input = Input.Touch) { QualityChoices(CastTarget(receivers.last()), options, null, null, {}, {}) }
}

@Preview(widthDp = 360, heightDp = 540)
@Preview(widthDp = 320, heightDp = 480, fontScale = 1.6f)
@Composable
private fun CastSubtitlesPreview() {
    val options =
        listOf(
            CastQuality("Original", "MKV · Needs conversion", CastQuality.Format.Unsupported, open = null),
            CastQuality(
                "Up to 720p",
                "Convert · 4 Mbps · English subtitles",
                CastQuality.Format.Conversion,
            ) { error("Preview") },
        )
    DialogPreview(input = Input.Touch) { QualityChoices(CastTarget(livingRoom), options, null, null, {}, {}) }
}

@Preview(widthDp = 360, heightDp = 530)
@Composable
private fun CastRetryPreview() {
    val target =
        CastTarget(livingRoom).apply {
            rejected = setOf(examples.first())
            error = "This receiver couldn’t play Original."
        }
    DialogPreview(input = Input.Touch) { QualityChoices(target, examples, null, null, {}, {}) }
}

@Preview(widthDp = 360, heightDp = 550)
@Composable
private fun CastSwitchPreview() {
    DialogPreview(
        input = Input.Touch,
    ) { QualityChoices(CastTarget(livingRoom), examples, examples.last(), null, {}, {}) }
}

internal class CastDisplays : PreviewParameterProvider<Pair<DisplayProfile, Layout>> {
    override val values =
        DisplayProfile.entries.asSequence().flatMap { profile ->
            Layout.entries.map { profile to it }
        }
}

@Preview(widthDp = 720, heightDp = 540)
@Composable
private fun CastUnavailablePreview(
    @PreviewParameter(CastDisplays::class) display: Pair<DisplayProfile, Layout>,
) {
    PlayerTheme(display.first, display.second, input = Input.Touch) {
        PlayerBackground {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Popover {
                    QualityChoices(
                        CastTarget(livingRoom),
                        examples,
                        null,
                        "This receiver is no longer available.",
                        {},
                        {},
                    )
                }
            }
        }
    }
}
