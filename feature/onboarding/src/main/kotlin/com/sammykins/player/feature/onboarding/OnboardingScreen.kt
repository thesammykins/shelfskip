package com.sammykins.player.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogStatus
import com.sammykins.player.core.designsystem.Connecting
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.Popover
import com.sammykins.player.core.designsystem.QrCode
import com.sammykins.player.core.designsystem.ServerSwitches
import com.sammykins.player.core.designsystem.ShelfskipMark
import com.sammykins.player.core.designsystem.ViewerButton
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.popoverListWidth
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.plex.HomeUser

/**
 * Signs in and connects, then calls [onConnect] once with the server every other screen reads.
 * [onDownloads] opens what is already on the box when reconnecting or relinking can't wait.
 */
@Composable
fun OnboardingRoute(
    session: PlexSession,
    onConnect: (Connection, switchServer: (() -> Unit)?) -> Unit,
    onDownloads: (String) -> Unit,
    modifier: Modifier = Modifier,
    onCachedHome: (CachedHome) -> Unit = {},
    show: Boolean = true,
    onLinkCode: ((String?) -> Unit)? = null,
    onProfiles: (() -> Unit)? = null,
    modelKey: String? = null,
) {
    val model = viewModel(key = modelKey) { OnboardingViewModel(session) }
    val state by model.state.collectAsStateWithLifecycle()
    if (onLinkCode != null && show) {
        // A spatial sign-in window can cover this activity while the device is still polling.
        val report by rememberUpdatedState(onLinkCode)
        LaunchedEffect(model) {
            try {
                model.state.collect { report((it as? OnboardingState.Linking)?.code) }
            } finally {
                report(null)
            }
        }
    }
    LaunchedEffect(model, onConnect) {
        model.connected.collect { connection ->
            onConnect(connection, model.switchServer)
            // The sign-in model stays on the Home back stack after this route leaves composition.
            model.cachedHome.value = CachedHome()
        }
    }
    LaunchedEffect(model, onDownloads) { model.downloads.collect(onDownloads) }
    LaunchedEffect(model, onCachedHome) { model.cachedHome.collect(onCachedHome) }
    if (!show) return
    val feedback = PlayerTheme.feedback
    BackHandler(
        state is OnboardingState.Pin || state is OnboardingState.NoAccess,
        feedback.action(Cue.Back, model::backToUsers),
    )
    BackHandler((state as? OnboardingState.Users)?.offline == true, feedback.action(Cue.Back, model::retry))
    var choosingServers by rememberSaveable { mutableStateOf(false) }
    val directory = session.directory
    if (choosingServers && directory != null) {
        val off = directory.off.mapTo(mutableSetOf()) { it.storageId }
        ServerSwitches(directory.names.mapKeys { it.key.storageId }, off) {
            choosingServers = false
            if (it != off) model.turnOff(it)
        }
    }
    Box(modifier) {
        OnboardingScreen(
            state,
            onPick = model::pick,
            onRetry = model::retry,
            onSignInAgain = model::signInAgain,
            onDownloads = model::offlineUsers,
            onUser = model::pickUser,
            onUsers = model::backToUsers,
            onKey = model::key,
            onServers = { choosingServers = true },
        )
        if (onProfiles != null && state != OnboardingState.Starting && state !is OnboardingState.Connecting) {
            Box(Modifier.fillMaxSize().catalogInsets(), contentAlignment = Alignment.TopEnd) {
                PlayerButton(ButtonAction("Profiles", onProfiles, PlayerIcons.Account, iconOnly = true))
            }
        }
    }
}

@Composable
internal fun OnboardingScreen(
    state: OnboardingState,
    onPick: (String) -> Unit,
    onRetry: () -> Unit,
    onSignInAgain: () -> Unit,
    onDownloads: () -> Unit,
    onUser: (HomeUser) -> Unit = {},
    onUsers: () -> Unit = {},
    onKey: (Char) -> Unit = {},
    onServers: () -> Unit = {},
) {
    if (state == OnboardingState.Starting || state is OnboardingState.Connecting) {
        Connecting((state as? OnboardingState.Connecting)?.server)
        return
    }
    PlayerBackground {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Popover {
                when (state) {
                    is OnboardingState.Users -> {
                        Users(state, onUser, onRetry)
                    }

                    is OnboardingState.Pin -> {
                        PinPad(state, onKey, onUsers)
                    }

                    OnboardingState.NoAccess -> {
                        Problem(
                            "No access to this server",
                            PlayerIcons.Account,
                            listOf(ButtonAction("Switch user", onUsers, primary = true)),
                        )
                    }

                    OnboardingState.Starting, is OnboardingState.Connecting -> {
                        Unit
                    }

                    is OnboardingState.Linking -> {
                        Linking(state)
                    }

                    is OnboardingState.ChoosingServer -> {
                        Servers(state.servers, onPick)
                    }

                    OnboardingState.NoServers -> {
                        Problem(
                            "This Plex account has no servers",
                            PlayerIcons.Library,
                            listOf(
                                ButtonAction("Try again", onRetry, primary = true),
                                ButtonAction("Use another account", onSignInAgain),
                            ),
                        )
                    }

                    is OnboardingState.Unreachable -> {
                        Problem(
                            state.server?.let { "Can't reach $it" } ?: "Can't reach Plex",
                            PlayerIcons.Offline,
                            listOfNotNull(
                                ButtonAction("Try again", onRetry, primary = true),
                                if (state.serversOff) ButtonAction("Plex servers", onServers) else null,
                                state.server?.let { ButtonAction("Downloads", onDownloads, PlayerIcons.Download) },
                            ),
                        )
                    }

                    is OnboardingState.SignInRequired -> {
                        Problem(
                            "Plex sign-in ended",
                            PlayerIcons.Account,
                            listOfNotNull(
                                ButtonAction("Link Plex again", onSignInAgain, primary = true),
                                if (state.canOpenDownloads) {
                                    ButtonAction(
                                        "Downloads",
                                        onDownloads,
                                        PlayerIcons.Download,
                                    )
                                } else {
                                    null
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Users(
    state: OnboardingState.Users,
    onUser: (HomeUser) -> Unit,
    onRetry: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(state.users) { if (state.users.isNotEmpty()) first.requestFocus() }
    Column(
        Modifier.panelScroll().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        PlayerText(if (state.offline) "Offline downloads" else "Who’s watching?", style = PlayerTheme.type.headline)
        val width = 112.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        BoxWithConstraints {
            // Even rows, so nobody sits alone under the rest.
            val count = state.users.size.coerceAtLeast(1)
            val fit = ((maxWidth + 12.dp) / (width + 12.dp)).toInt().coerceAtLeast(1)
            val lines = (count + fit - 1) / fit
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                maxItemsInEachRow = (count + lines - 1) / lines,
            ) {
                state.users.forEachIndexed { index, user ->
                    ViewerButton(
                        user.title,
                        user.requiresPin,
                        index,
                        { onUser(user) },
                        (if (index == 0) Modifier.focusRequester(first) else Modifier).width(width),
                    )
                }
            }
        }
        if (state.offline) PlayerButton(ButtonAction("Reconnect", onRetry))
    }
}

@Composable
private fun PinPad(
    state: OnboardingState.Pin,
    onKey: (Char) -> Unit,
    onUsers: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(
        Modifier.panelScroll().padding(8.dp).onPreviewKeyEvent {
            val event = it.nativeKeyEvent
            val key =
                when (event.keyCode) {
                    in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> {
                        '0' +
                            (event.keyCode - android.view.KeyEvent.KEYCODE_0)
                    }

                    android.view.KeyEvent.KEYCODE_DEL -> {
                        '⌫'
                    }

                    else -> {
                        return@onPreviewKeyEvent false
                    }
                }
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) onKey(key)
            true
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlayerText("PIN for ${state.user.title}", style = PlayerTheme.type.headline)
        PlayerText(
            when {
                state.wrong -> "Incorrect PIN"
                state.checking -> "Checking PIN…"
                else -> " "
            },
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = PlayerTheme.type.label,
            color = if (state.wrong) PlayerTheme.colors.error else PlayerTheme.colors.onSurfaceVariant,
        )
        Row(
            Modifier.padding(vertical = 10.dp).semantics { contentDescription = "${state.digits} of 4 digits" },
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            repeat(4) {
                val ink = if (it < state.digits) PlayerTheme.colors.primary else PlayerTheme.colors.outline
                Box(Modifier.size(14.dp).background(ink, CircleShape))
            }
        }
        for (row in listOf("123", "456", "789", "×0⌫")) {
            Row(Modifier.width(284.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (key in row) {
                    val action =
                        when (key) {
                            '×' -> {
                                ButtonAction(
                                    "Cancel",
                                    onUsers,
                                    PlayerIcons.ClosePlayer,
                                    iconOnly = true,
                                    cue = Cue.Back,
                                )
                            }

                            '⌫' -> {
                                ButtonAction("Delete digit", { onKey(key) }, PlayerIcons.Backspace, iconOnly = true)
                            }

                            else -> {
                                ButtonAction(key.toString(), { onKey(key) })
                            }
                        }
                    PlayerButton(
                        action,
                        (if (key == '1') Modifier.focusRequester(first) else Modifier).weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun Linking(state: OnboardingState.Linking) {
    if (touch()) LinkInBrowser(state) else LinkByCode(state)
}

/** On a phone the code's own link opens Plex in the browser with the code filled in; this screen keeps waiting. */
@Composable
private fun LinkInBrowser(state: OnboardingState.Linking) {
    val uri = LocalUriHandler.current
    Column(
        Modifier
            .panelScroll()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        ShelfskipMark()
        PlayerText("Sign in with Plex", style = PlayerTheme.type.hero)
        PlayerButton(ButtonAction("Open plex.tv", { uri.openUri(state.link) }, primary = true))
        PlayerText(
            "Code ${state.code}",
            style = PlayerTheme.type.title,
            color = PlayerTheme.colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun LinkByCode(state: OnboardingState.Linking) {
    val large = LocalDensity.current.fontScale >= 1.4f
    Row(
        Modifier.panelScroll(),
        horizontalArrangement = Arrangement.spacedBy(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ShelfskipMark()
            PlayerText("Sign in with Plex", style = if (large) PlayerTheme.type.headline else PlayerTheme.type.hero)
            PlayerText("plex.tv/link", style = PlayerTheme.type.title)
            PlayerText(
                state.code.chunked(1).joinToString(" "),
                style = if (large) PlayerTheme.type.hero else PlayerTheme.type.feature,
                color = PlayerTheme.colors.primary,
            )
        }
        Panel {
            QrCode(state.link, Modifier.padding(16.dp).size(212.dp))
        }
    }
}

@Composable
private fun Servers(
    servers: List<ServerOption>,
    onPick: (String) -> Unit,
) {
    val first = remember { FocusRequester() }
    val title = "Choose a server"
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(
        Modifier.popoverListWidth(listOf(title) + servers.map { it.name }).panelScroll().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlayerText(
            title,
            style = if (touch()) PlayerTheme.type.headline else PlayerTheme.type.hero,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        servers.forEachIndexed { index, server ->
            WideRow(
                onClick = { onPick(server.identifier) },
                modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth(),
                verticalPadding = if (touch()) 18.dp else 20.dp,
                cue = Cue.Open,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    PlayerIcon(PlayerIcons.Library, null)
                    PlayerText(server.name, Modifier.weight(1f), style = PlayerTheme.type.title)
                    PlayerIcon(PlayerIcons.Chevron, null)
                }
            }
        }
    }
}

@Composable
private fun Problem(
    text: String,
    icon: ImageVector,
    actions: List<ButtonAction>,
) = CatalogStatus(text, icon, actions = actions)
