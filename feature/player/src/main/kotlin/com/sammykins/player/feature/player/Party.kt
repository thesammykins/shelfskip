package com.sammykins.player.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ArrowSkip
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.KeepScreenOn
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PanelOver
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.Popover
import com.sammykins.player.core.designsystem.QrCode
import com.sammykins.player.core.designsystem.SkipOverlay
import com.sammykins.player.core.designsystem.SkipSignal
import com.sammykins.player.core.designsystem.SkipTimeline
import com.sammykins.player.core.designsystem.Timeline
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.requestAnnouncedFocus
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.party.Connection
import com.sammykins.player.party.LocalOriginal
import com.sammykins.player.party.Participation
import com.sammykins.player.party.PartyItem
import com.sammykins.player.party.PartySession
import com.sammykins.player.party.PauseRequest
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import kotlin.math.abs

@Composable
fun rememberParty(
    server: PlexServer?,
    quality: PlaybackQuality,
    open: () -> Unit,
): PartyModel? {
    if (server == null) return null
    val context = LocalContext.current.applicationContext
    var generation by remember(server) { mutableLongStateOf(0L) }
    return key(server, generation) {
        val model =
            viewModel(viewModelStoreOwner = rememberViewModelStoreOwner()) { PartyModel(context, server, quality) }
        model.quality = quality
        LaunchedEffect(model.dismissed) { if (model.dismissed) generation++ }
        val item = model.joined?.state?.index ?: 0
        val showParty by rememberUpdatedState(open)
        LaunchedEffect(item) { if (item > 0 && model.room?.host == false) showParty() }
        model
    }
}

/** Browsing sends nothing to the party. Guests learn the selection only when the host starts it. */
@Composable
fun PartyModel.TitleStatus() {
    if (screen !is PartyState.Lobby) return
    val session = room ?: return
    val text =
        when {
            joined == null -> "Reconnecting…"
            !session.host -> "The host controls playback"
            joined?.connectedCount == 1 -> "Waiting for guests"
            else -> null
        }
    PlayerText(listOfNotNull(label, text).joinToString(" · "), color = PlayerTheme.colors.primary)
}

@Composable
fun PartyRoute(
    model: PartyModel,
    output: PlaybackOutput,
    openLibrary: () -> Unit,
    onExit: () -> Unit,
) {
    val screen = model.screen
    val room = model.room
    val joined = model.joined
    var confirm by remember { mutableStateOf(false) }
    var changing by remember(model) { mutableStateOf(false) }
    val exit = {
        room?.close()
        model.together.close()
        model.dismissed = true
        onExit()
    }
    if (model.mode == null || changing) {
        val cancel = { if (changing) changing = false else exit() }
        BackHandler(onBack = cancel)
        PlayerBackground {
            PartyChoice(model.preference, {
                model.selectMode(it)
                changing = false
            }, cancel)
        }
        return
    }
    if (model.mode == PartyMode.Plex) {
        PlayerBackground {
            TogetherRoute(model, output, { changing = true }, {
                exit()
                openLibrary()
            }, exit)
        }
        return
    }
    val leave = {
        if (room == null || screen is PartyState.Finished || joined == null) exit() else confirm = true
    }
    val browse = {
        model.lobby()
        onExit()
    }
    val feedback = PlayerTheme.feedback
    BackHandler {
        feedback.play(Cue.Back)
        when {
            confirm -> confirm = false
            screen is PartyState.Lobby -> browse()
            else -> leave()
        }
    }
    PlayerBackground {
        if (screen is PartyState.Watching && room != null) {
            key(screen) {
                PartyVideo(model, output, room, screen, joined, confirm, leave)
            }
        } else if (!confirm) {
            PartyLobby(
                screen,
                joined,
                room?.host == true,
                model.address,
                model::connect,
                model::search,
                model::playlists,
                model::pick,
                model::choose,
                model::browse,
                leave,
                model::direct,
                browse,
                change = { changing = true },
                backToPlex = if (model.preference == PartyMode.Plex) ({ model.selectMode(PartyMode.Plex) }) else null,
            )
        }
        if (confirm) {
            val host = room?.host == true
            PartyPanel {
                Heading(if (host) "End the party for everyone?" else "Leave the party?")
                Actions(
                    listOf(
                        ButtonAction("Stay", { confirm = false }, cue = Cue.Back),
                        ButtonAction(if (host) "End party" else "Leave", exit),
                    ),
                )
            }
        }
    }
}

@Composable
internal fun PartyPanel(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Popover {
            Panel(over = PanelOver.Video) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(if (touch()) 18.dp else 32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) { content() }
            }
        }
    }
}

@Composable
internal fun Heading(label: String) {
    PlayerText(label, style = PlayerTheme.type.headline, maxLines = 2)
}

internal enum class PartyMode(
    val label: String,
    val description: String,
) {
    Plex(
        "Plex Watch Together",
        "Invite Plex friends to watch one shared movie or episode. Anyone can pause or seek. No party server needed.",
    ),
    SelfHosted(
        "Self-hosted",
        "Everyone plays their own copy in Shelfskip. The host controls playback across episodes and playlists.",
    ),
}

@Composable
internal fun PartyChoice(
    saved: PartyMode?,
    select: (PartyMode) -> Unit,
    cancel: () -> Unit,
) {
    val initial = remember { FocusRequester() }
    PartyPanel {
        Heading(if (saved == null) "How do you want to watch?" else "Change party preference")
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = if (maxWidth >= 560.dp) (maxWidth - 16.dp) / 2 else maxWidth
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PartyMode.entries.forEach { mode ->
                    val focus = if (mode == (saved ?: PartyMode.Plex)) Modifier.focusRequester(initial) else Modifier
                    WideRow(
                        { select(mode) },
                        Modifier.widthIn(max = width).fillMaxWidth().then(focus),
                        cue = Cue.Open,
                    ) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val icon = if (mode == PartyMode.Plex) PlayerIcons.Party else PlayerIcons.Library
                            PlayerIcon(
                                if (mode ==
                                    saved
                                ) {
                                    PlayerIcons.Check
                                } else {
                                    icon
                                },
                                if (mode == saved) "Selected" else null,
                            )
                            PlayerText(mode.label, style = PlayerTheme.type.title, maxLines = 2)
                            PlayerText(mode.description, maxLines = 8)
                        }
                    }
                }
            }
        }
        if (saved != null) PlayerButton(ButtonAction("Cancel", cancel, cue = Cue.Back))
    }
    if (!touch()) LaunchedEffect(saved) { initial.requestFocus() }
}

@Composable
internal fun Actions(
    actions: List<ButtonAction>,
    focus: Boolean = !touch(),
    first: FocusRequester = remember { FocusRequester() },
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        actions.forEachIndexed { i, action ->
            PlayerButton(action, if (i == 0) Modifier.focusRequester(first) else Modifier)
        }
    }
    if (focus && actions.isNotEmpty()) LaunchedEffect(Unit) { first.requestAnnouncedFocus() }
}

/** Peers in a menu, one per row, with the first under focus on a remote. */
@Composable
internal fun PartyChoices(actions: List<ButtonAction>) {
    val first = remember { FocusRequester() }
    Column(Modifier.width(IntrinsicSize.Max)) {
        actions.forEachIndexed { i, action ->
            ChoiceRow(
                action.label,
                null,
                false,
                action.onClick,
                if (i == 0) Modifier.focusRequester(first) else Modifier,
                action.icon,
            )
        }
    }
    if (!touch()) LaunchedEffect(Unit) { first.requestAnnouncedFocus() }
}

@Composable
private fun MatchChoices(choices: List<ButtonAction>) {
    val first = remember { FocusRequester() }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEachIndexed { i, action ->
            WideRow(action.onClick, if (i == 0) Modifier.focusRequester(first) else Modifier) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PlayerText(action.label, Modifier.weight(1f), style = PlayerTheme.type.title)
                    PlayerIcon(PlayerIcons.Chevron, null)
                }
            }
        }
    }
    if (!touch() && choices.isNotEmpty()) LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun PlayAnyway(
    message: String,
    proceed: () -> Unit,
) {
    var confirming by remember(message) { mutableStateOf(false) }
    PlayerButton(ButtonAction("Play anyway", { confirming = true }, cue = Cue.Open))
    if (confirming) {
        val dismiss = { confirming = false }
        PlayerDialog(onDismissRequest = dismiss) {
            ConfirmPlayback(message, dismiss, {
                dismiss()
                proceed()
            })
        }
    }
}

@Composable
internal fun ConfirmPlayback(
    message: String,
    cancel: () -> Unit,
    proceed: () -> Unit,
) {
    Panel(over = PanelOver.Video) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Heading("Start without everyone ready?")
            PlayerText(message, style = PlayerTheme.type.bodyLarge)
            Actions(listOf(ButtonAction("Keep waiting", cancel, primary = true), ButtonAction("Play anyway", proceed)))
        }
    }
}

@Composable
private fun Field(
    label: String,
    state: TextFieldState,
    submit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = PlayerTheme.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        PlayerText(label, color = if (focused) colors.primary else colors.onSurfaceVariant)
        BasicTextField(
            state = state,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }
                    .background(
                        if (focused) colors.primaryContainer else colors.surfaceContainerHigh,
                        RoundedCornerShape(16.dp),
                    ).padding(16.dp),
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle =
                PlayerTheme.type.title.copy(
                    color = if (focused) colors.onPrimaryContainer else colors.onSurface,
                ),
            cursorBrush = SolidColor(colors.primary),
            onKeyboardAction = { submit() },
        )
    }
}

private fun Title.choice(): String =
    when (val type = kind) {
        is TitleKind.Movie -> listOfNotNull(name, type.year, "Movie").joinToString(" · ")
        is TitleKind.Show -> listOfNotNull(name, type.year, "Series").joinToString(" · ")
        is TitleKind.Episode -> listOfNotNull(type.episode, name).joinToString(" · ")
        else -> name
    }

private fun PartyItem.label() =
    if (series == null) {
        listOfNotNull(name, year).joinToString(" · ")
    } else {
        "$series · S$season E$episode · $name"
    }

@Composable
internal fun PartyLobby(
    screen: PartyState,
    joined: Connection.Joined?,
    host: Boolean,
    address: String,
    connect: (String, String?) -> Unit,
    search: (String) -> Unit,
    playlists: () -> Unit,
    pick: (Title) -> Unit,
    choose: (LocalOriginal) -> Unit,
    browse: () -> Unit,
    leave: () -> Unit,
    direct: (String, String?) -> Unit,
    catalog: () -> Unit,
    change: () -> Unit = {},
    backToPlex: (() -> Unit)? = null,
) {
    val close = ButtonAction(if (host) "End party" else "Leave", leave)
    PartyPanel {
        if (joined != null) {
            PlayerText(
                "Party · ${joined.connectedCount} · ${if (host) "Hosting" else "Joined"}",
                color = PlayerTheme.colors.primary,
            )
            if (!host) {
                joined.state.item?.let { item ->
                    PlayerText(listOfNotNull(item.label(), item.edition, time(item.duration)).joinToString(" · "))
                }
            }
        }
        when (screen) {
            is PartyState.Entry -> {
                var mode by remember { mutableStateOf("") }
                val domain = remember { TextFieldState(address) }
                val code = remember { TextFieldState() }
                Heading("Self-hosted")
                if (mode.isEmpty()) {
                    PartyChoices(
                        listOfNotNull(
                            ButtonAction("Host for two", { direct("", null) }, PlayerIcons.Party),
                            ButtonAction("Host on server", { mode = "host" }, PlayerIcons.Library, cue = Cue.Open),
                            ButtonAction("Join", { mode = "join" }, PlayerIcons.Add, cue = Cue.Open),
                            backToPlex?.let { ButtonAction("Back to Plex", it, PlayerIcons.Back) },
                            ButtonAction("Change preference", change, PlayerIcons.Settings, cue = Cue.Open),
                        ),
                    )
                } else {
                    val joining = mode == "join"
                    val submit = {
                        val value = code.text.toString().trim()
                        when {
                            !joining -> {
                                connect(domain.text.toString(), null)
                            }

                            value.startsWith(
                                "shelfskip:",
                            ) -> {
                                direct(
                                    value.removePrefix("shelfskip:").substringBefore('#'),
                                    value.substringAfter('#', ""),
                                )
                            }

                            else -> {
                                connect(domain.text.toString(), value)
                            }
                        }
                    }
                    val invite = remember { FocusRequester() }
                    val hostname = remember { FocusRequester() }
                    val action = remember { FocusRequester() }
                    val directInvite = joining && code.text.startsWith("shelfskip:")
                    if (joining) {
                        Field(
                            "Direct invite or server code",
                            code,
                            submit,
                            Modifier.focusRequester(invite).onPreviewKeyEvent {
                                if (it.key != Key.DirectionDown) return@onPreviewKeyEvent false
                                if (it.type ==
                                    KeyEventType.KeyDown
                                ) {
                                    (if (directInvite) action else hostname).requestFocus()
                                }
                                true
                            },
                        )
                        if (!touch()) LaunchedEffect(Unit) { invite.requestFocus() }
                    }
                    if (!directInvite) {
                        Field(
                            "Party server hostname",
                            domain,
                            submit,
                            Modifier.focusRequester(hostname).onPreviewKeyEvent {
                                val target =
                                    when (it.key) {
                                        Key.DirectionUp if joining -> invite
                                        Key.DirectionDown -> action
                                        else -> return@onPreviewKeyEvent false
                                    }
                                if (it.type == KeyEventType.KeyDown) target.requestFocus()
                                true
                            },
                        )
                    }
                    val back = { mode = "" }
                    BackHandler(onBack = PlayerTheme.feedback.action(Cue.Back, back))
                    Actions(
                        listOf(
                            ButtonAction(if (joining) "Join" else "Start party", submit, primary = true),
                            ButtonAction("Back", back, cue = Cue.Back),
                        ),
                        focus = !joining,
                        first = action,
                    )
                }
                screen.error?.let { PlayerText(it, color = PlayerTheme.colors.error) }
            }

            PartyState.Lobby -> {
                if (host && joined != null) {
                    // Hidden until revealed, and hidden again whenever the lobby leaves the screen.
                    var reveal by remember { mutableStateOf(false) }
                    Heading(if (reveal) "Party invite" else "Watch party")
                    if (reveal) {
                        if (joined.invite.length == 64) {
                            DirectInvite(joined.invite)
                        } else {
                            PlayerText(address)
                            Heading(joined.invite.chunked(4).joinToString(" "))
                        }
                    }
                    Actions(
                        listOf(
                            // Focus starts on the main action, so only one button is lit.
                            ButtonAction("Browse library", catalog, primary = true),
                            ButtonAction(if (reveal) "Hide invite" else "Show invite", { reveal = !reveal }),
                            close,
                        ),
                    )
                } else {
                    Heading(if (joined == null) "Reconnecting…" else "Waiting for the host")
                    Actions(listOf(ButtonAction("Browse library", catalog, primary = true), close))
                }
            }

            is PartyState.Busy -> {
                Heading(screen.label)
                Actions(listOf(if (joined == null) ButtonAction("Cancel", leave, cue = Cue.Back) else close))
            }

            is PartyState.Pick -> {
                key(screen) {
                    Heading(screen.label)
                    val query = rememberTextFieldState(screen.query.orEmpty())
                    val submit = { search(query.text.toString().trim()) }
                    if (screen.query != null) Field("Search your library", query, submit)
                    Actions(
                        buildList {
                            if (screen.query != null) {
                                add(ButtonAction("Search", submit))
                                if (host) add(ButtonAction("Playlists", playlists))
                            } else {
                                add(ButtonAction("Search library", browse))
                            }
                            add(close)
                        },
                        focus = screen.titles.isEmpty(),
                    )
                    MatchChoices(screen.titles.map { ButtonAction(it.choice(), { pick(it) }) })
                }
            }

            is PartyState.Versions -> {
                Heading("Choose a copy")
                MatchChoices(
                    screen.choices.mapIndexed { i, original ->
                        val part = original.part
                        val length = time(part.durationMs ?: original.details.title.durationMs)
                        val facts = original.details.facts(part).takeLast(2)
                        val label = listOfNotNull("Copy ${i + 1}", part.edition, length) + facts
                        ButtonAction(label.joinToString(" · "), { choose(original) })
                    },
                )
                Actions(listOf(ButtonAction("Search library", browse), close), focus = false)
            }

            is PartyState.Problem -> {
                Heading(screen.label)
                Actions(listOf(ButtonAction("Retry", screen.retry), ButtonAction("Search library", browse), close))
            }

            is PartyState.Finished -> {
                Heading(screen.label)
                Actions(listOf(ButtonAction("Back", leave, cue = Cue.Back)))
            }

            is PartyState.Watching -> {
                error("Playback belongs on the video surface")
            }
        }
    }
}

@Composable
private fun DirectInvite(code: String) {
    var addresses by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) {
        addresses =
            withContext(Dispatchers.IO) {
                try {
                    NetworkInterface
                        .getNetworkInterfaces()
                        ?.toList()
                        .orEmpty()
                        .flatMap { it.inetAddresses.toList() }
                        .filterIsInstance<Inet4Address>()
                        .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
                        .mapNotNull { it.hostAddress }
                } catch (_: SocketException) {
                    emptyList()
                }
            }
    }
    var index by remember { mutableLongStateOf(0) }
    val address = addresses.getOrNull(index.toInt())
    if (address != null) {
        PlayerText("Direct · LAN or VPN · $address")
        QrCode("shelfskip:$address#$code", Modifier.size(154.dp))
        if (addresses.size > 1) PlayerButton(ButtonAction("Change address", { index = (index + 1) % addresses.size }))
    } else {
        PlayerText("No LAN or VPN address found")
    }
    PlayerText("shelfskip:${address ?: "HOST"}#$code", maxLines = 6)
}

/** Hides a party's controls once the viewer has left them alone. */
internal class IdleControls {
    private var used by mutableIntStateOf(0)
    private var held by mutableStateOf(false)

    /** Sees every key and touch without taking it. A finger resting on the screen keeps the controls up. */
    val watch =
        Modifier
            .onPreviewKeyEvent {
                restart()
                false
            }.pointerInput(this) {
                awaitPointerEventScope {
                    while (true) {
                        val pressed = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                        if (pressed != held) restart()
                        held = pressed
                    }
                }
            }

    /** A screen reader moves the timeline without a key or a touch, so seeking calls this too. */
    fun restart() {
        used++
    }

    @Composable
    fun Timer(
        running: Boolean,
        millis: Long,
        hide: () -> Unit,
    ) {
        val accessibility = LocalAccessibilityManager.current
        val idle by rememberUpdatedState(hide)
        LaunchedEffect(running, used, held, accessibility) {
            if (running && !held) {
                delay(accessibility.actionTimeout(millis))
                idle()
            }
        }
    }
}

/** Lets the arrow keys move a party while its controls are hidden. [now] is where everyone is up to. */
internal class PartySkip(
    val duration: Long,
    val now: () -> Long,
    val seek: (Long) -> Unit,
)

/**
 * Covers the film while a party's controls are hidden. A tap, any key or a screen reader brings them back, but with
 * [skip], Left and Right move the film instead.
 */
@Composable
internal fun HiddenControls(
    skip: PartySkip? = null,
    show: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val latest by rememberUpdatedState(skip)
    val skips = remember { SkipSignal() }
    val arrows = remember { ArrowSkip({ latest?.now?.invoke() ?: 0 }, { latest?.seek?.invoke(it) }) }
    var aimed by remember { mutableLongStateOf(0) }
    if (skip != null) {
        SkipOverlay(skips, { SkipTimeline(aimed, skip.duration, true, emptyList()) })
    }
    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .semantics { contentDescription = "Show playback controls" }
            .onPreviewKeyEvent {
                val forward = it.key == Key.DirectionRight
                if (skip != null && (forward || it.key == Key.DirectionLeft)) {
                    if (it.type == KeyEventType.KeyDown) {
                        val (from, to) =
                            arrows.press(forward, it.nativeKeyEvent.repeatCount, 0..<skip.duration.coerceAtLeast(1))
                        aimed = to
                        skips.show(forward, abs(to - from))
                    } else {
                        arrows.release()
                    }
                } else if (it.type == KeyEventType.KeyUp) {
                    show()
                }
                true
            }
            // First, so its focus is the one accessibility reports.
            .focusable()
            .clickable(onClick = show),
    )
    if (!touch()) LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun PartyVideo(
    model: PartyModel,
    output: PlaybackOutput,
    room: PartySession,
    watching: PartyState.Watching,
    joined: Connection.Joined?,
    confirm: Boolean,
    leave: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    KeepScreenOn()
    var player by remember { mutableStateOf<PartyPlayback?>(null) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val playback = PartyPlayback(context, model.server, output, watching.original, watching.index)
            player = playback
            try {
                playback.follow(room, { model.next(it, automatic = true) }, model::playbackProblem)
            } finally {
                player = null
                playback.close()
                if (model.screen === watching) model.status(Participation.Buffering)
            }
        }
    }
    val engine = player?.engine
    if (engine != null) SeriesAudioPrompt(engine)
    var tracks by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    var skipping by remember { mutableStateOf(false) }
    val state = joined?.state
    val playing = state?.start != null
    // A pause request or its answer brings the controls back and keeps them up until it's settled.
    val prompt = state?.asking ?: state?.request?.takeIf { it != PauseRequest.None }
    LaunchedEffect(playing, state?.requested, tracks, confirm, prompt) {
        // A skip stops everyone until they've loaded the new place. Only a long wait brings the controls back.
        if (skipping && state?.requested == true && !tracks && !confirm && prompt == null) {
            if (!playing) delay(3000)
            skipping = false
            if (playing) return@LaunchedEffect
        }
        skipping = false
        hidden = false
    }
    val idle = remember { IdleControls() }
    idle.Timer(playing && !tracks && !confirm && prompt == null && !hidden, 3500) { hidden = true }
    Box(Modifier.fillMaxSize().then(idle.watch), contentAlignment = Alignment.CenterEnd) {
        engine?.Video()
        when {
            confirm -> {
                return@Box
            }

            joined == null -> {
                PartyPanel {
                    Heading("Reconnecting…")
                    Actions(listOf(ButtonAction("Leave", leave)))
                }
            }

            tracks && engine != null -> {
                TrackSheet(engine.tracks, TrackKind.Both, { track ->
                    if (track == null) {
                        engine.subtitlesOff()
                    } else if (track in engine.tracks) {
                        engine.select(track)
                    }
                    tracks = false
                }, title = "Your tracks") { tracks = false }
                BackHandler { tracks = false }
            }

            hidden && (playing || skipping) -> {
                HiddenControls(
                    joined.state.item?.takeIf { room.host }?.let { item ->
                        PartySkip(item.duration, {
                            (room.connection.value as? Connection.Joined ?: joined).target
                        }) { at ->
                            skipping = true
                            room.seek((room.connection.value as? Connection.Joined ?: joined).state.sequence, at)
                        }
                    },
                ) { hidden = false }
            }

            else -> {
                val sequence = joined.state.sequence
                PartyControls(
                    joined,
                    room.host,
                    toggle = { if (joined.state.requested) room.pause(sequence) else room.play(sequence) },
                    seek = {
                        idle.restart()
                        room.seek(sequence, it)
                    },
                    next = if (model.hasNext) ({ model.next(sequence) }) else null,
                    tracks = { tracks = true },
                    hide = { hidden = true },
                    leave = leave,
                    proceed = { room.play(sequence, anyway = true) },
                    request = model::requestPause,
                    answer = model::answerPause,
                )
                if (playing) BackHandler { hidden = true }
            }
        }
    }
}

@Composable
internal fun PartyControls(
    joined: Connection.Joined,
    host: Boolean,
    toggle: () -> Unit,
    seek: (Long) -> Unit,
    next: (() -> Unit)?,
    tracks: () -> Unit,
    hide: () -> Unit,
    leave: () -> Unit,
    proceed: () -> Unit = {},
    request: () -> Unit = {},
    answer: (Boolean) -> Unit = {},
) {
    val state = joined.state
    val item = state.item ?: return
    var position by remember(joined) { mutableLongStateOf(joined.target) }
    var preview by remember { mutableStateOf<Long?>(null) }
    val playing = state.start != null
    LaunchedEffect(joined) {
        while (playing) {
            delay(250)
            position = joined.target
        }
    }
    val everyone = state.ready == state.seats
    val reason =
        when {
            playing && state.playAnyway && !everyone -> "Playing anyway"
            playing -> "Playing"
            !state.requested -> "Paused"
            state.present < state.seats -> "Reconnecting"
            else -> "Waiting"
        }
    val shown = (preview ?: position).coerceIn(0, item.duration)
    val count = "${state.ready} of ${state.seats} ready"
    val asking = state.asking
    if (host && asking != null) {
        PartyPanel {
            Heading(item.label())
            PlayerText("$reason · $count · ${time(shown)} / ${time(item.duration)}")
            Heading("$asking would like to pause")
            Actions(
                listOf(
                    ButtonAction("Pause for everyone", { answer(true) }, primary = true),
                    ButtonAction("Keep playing", { answer(false) }),
                ),
            )
        }
        return
    }
    val canRequest = !host && playing && state.request != PauseRequest.Pending
    val playback = remember { FocusRequester() }
    val personal =
        listOf(
            ButtonAction("Audio & subtitles", tracks, PlayerIcons.Audio),
            ButtonAction(if (host) "End party" else "Leave", leave),
        )
    val scrim = Brush.verticalGradient(listOf(Color.Black.copy(0.82f), Color.Black.copy(0.5f), Color.Black.copy(0.93f)))
    BoxWithConstraints(Modifier.fillMaxSize().background(scrim).catalogInsets()) {
        val wide = maxWidth >= 620.dp * LocalDensity.current.fontScale
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PlayerIcon(PlayerIcons.Party, null)
                PlayerText(
                    if (host) {
                        "Watch party · Host"
                    } else {
                        listOfNotNull(
                            "Watch party · Guest",
                            state.you,
                        ).joinToString(" · ")
                    },
                    Modifier.weight(1f),
                    style = PlayerTheme.type.title,
                )
                if (wide) Actions(personal, focus = !touch() && !host && !canRequest)
            }
            Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (item.series !=
                    null
                ) {
                    PlayerText("${item.series} · S${item.season} E${item.episode}", style = PlayerTheme.type.title)
                }
                PlayerText(
                    item.name,
                    style = if (wide) PlayerTheme.type.hero else PlayerTheme.type.headline,
                    maxLines = 2,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Readiness(state.ready, state.seats)
                    Column {
                        Heading(count)
                        PlayerText(reason, style = PlayerTheme.type.bodyLarge)
                    }
                }
                if (host) {
                    state.guests.takeIf { it.isNotEmpty() }?.let { PlayerText("Watching with ${it.names()}") }
                    if (!state.requested) state.pausedFor?.let { PlayerText("Paused for $it") }
                } else if (!state.requested) {
                    PlayerText("Waiting for the host to resume")
                } else if (state.request == PauseRequest.Pending) {
                    PlayerText("Pause requested")
                } else if (state.request == PauseRequest.Declined) {
                    PlayerText("Host kept playing")
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PlayerText(time(shown), style = PlayerTheme.type.label)
                    if (host) {
                        Timeline(
                            shown / item.duration.toFloat(),
                            position / item.duration.toFloat(),
                            playing,
                            emptyList(),
                            toggle,
                            modifier =
                                Modifier.weight(1f).focusProperties { down = playback }.onPreviewKeyEvent {
                                    val step =
                                        when (it.key) {
                                            Key.DirectionLeft -> -10000L
                                            Key.DirectionRight -> 10000L
                                            else -> return@onPreviewKeyEvent false
                                        }
                                    if (it.type == KeyEventType.KeyDown) {
                                        preview = (shown + step).coerceIn(0, item.duration - 1)
                                    } else {
                                        preview?.let(seek)
                                        preview = null
                                    }
                                    true
                                },
                            onPick = { fraction, done ->
                                val target = (fraction * item.duration).toLong().coerceIn(0, item.duration - 1)
                                preview = if (done) null else target
                                if (done) seek(target)
                            },
                            onCancelPick = { preview = null },
                        )
                    } else {
                        // Only the host can seek, so a guest's bar takes no focus.
                        MediaProgress(shown / item.duration.toFloat(), Modifier.weight(1f), active = playing)
                    }
                    PlayerText(time(item.duration), style = PlayerTheme.type.label)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (host) {
                        val action =
                            when {
                                playing -> "Pause"
                                state.requested -> "Cancel autoplay"
                                !everyone -> "Play when ready"
                                else -> "Play"
                            }
                        val icon = if (playing || state.requested) PlayerIcons.Pause else PlayerIcons.Play
                        Actions(
                            listOf(ButtonAction(action, toggle, icon, primary = true)),
                            focus = true,
                            first = playback,
                        )
                        if (!state.playAnyway && !everyone && state.seats > 1) {
                            key(state.sequence) { PlayAnyway("$count · $reason", proceed) }
                        }
                        if (next != null) {
                            val skip = if (everyone) "Next" else "Skip for everyone"
                            PlayerButton(ButtonAction(skip, next, PlayerIcons.SkipNext))
                        }
                    } else if (canRequest) {
                        Actions(listOf(ButtonAction("Request pause", request, primary = true)), focus = true)
                    }
                    if (playing) PlayerButton(ButtonAction("Hide controls", hide))
                }
                if (!wide) Actions(personal, focus = !touch() && !host && !canRequest)
            }
        }
    }
}

@Composable
private fun Readiness(
    readyCount: Int,
    seats: Int,
) {
    val colors = PlayerTheme.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(seats) { index ->
            val ready = index < readyCount
            val shape = if (ready) CircleShape else RoundedCornerShape(10.dp)
            val base = if (ready) colors.primaryContainer else colors.surfaceContainerHigh
            Box(Modifier.size(36.dp).background(base, shape), contentAlignment = Alignment.Center) {
                PlayerIcon(if (ready) PlayerIcons.Check else PlayerIcons.Clock, null, Modifier.size(20.dp))
            }
        }
    }
}

private fun List<String>.names() = if (size == 1) first() else dropLast(1).joinToString(", ") + " and " + last()
