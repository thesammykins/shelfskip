package com.sammykins.player.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.ByInput
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.QrCode
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.HomeUser
import com.sammykins.player.plex.PlexServer

/**
 * Signs in and connects, then calls [onConnect] once with the server every other screen reads.
 * [onDownloads] opens what is already on the box when reconnecting or relinking can't wait.
 */
@Composable
fun OnboardingRoute(
    session: PlexSession,
    onConnect: (PlexServer, String, switchServer: (() -> Unit)?) -> Unit,
    onDownloads: (String) -> Unit,
    modifier: Modifier = Modifier,
    onCachedHome: (HomeSnapshot?, offlineId: String?) -> Unit = { _, _ -> },
    show: Boolean = true,
) {
    val model = viewModel { OnboardingViewModel(session) }
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model, onConnect) {
        model.connected.collect { (server, name) ->
            onConnect(server, name, model.switchServer)
            // The sign-in model stays on the Home back stack after this route leaves composition.
            model.cachedHome.value = OnboardingViewModel.CachedHome()
        }
    }
    LaunchedEffect(model, onDownloads) { model.downloads.collect(onDownloads) }
    LaunchedEffect(model, onCachedHome) { model.cachedHome.collect { onCachedHome(it.snapshot, it.offlineId) } }
    if (!show) return
    BackHandler(state is OnboardingState.Pin || state is OnboardingState.NoAccess, model::showUsers)
    BackHandler((state as? OnboardingState.Users)?.offline == true, model::retry)
    OnboardingScreen(
        state,
        onPick = model::pick,
        onRetry = model::retry,
        onSignInAgain = model::signInAgain,
        onDownloads = model::offlineUsers,
        onUser = model::pickUser,
        onUsers = model::showUsers,
        onKey = model::key,
        modifier = modifier,
    )
}

@Composable
internal fun OnboardingScreen(
    state: OnboardingState,
    onPick: (String) -> Unit,
    onRetry: () -> Unit,
    onSignInAgain: () -> Unit,
    onDownloads: () -> Unit,
    modifier: Modifier = Modifier,
    onUser: (HomeUser) -> Unit = {},
    onUsers: () -> Unit = {},
    onKey: (Char) -> Unit = {},
) {
    PlayerBackground(modifier) {
        val home = state is OnboardingState.Users || state is OnboardingState.Pin || state is OnboardingState.NoAccess
        Box(Modifier.fillMaxSize().padding(if (home) 24.dp else 48.dp), contentAlignment = Alignment.Center) {
            when (state) {
                is OnboardingState.Users -> {
                    Users(state, onUser, onRetry)
                }

                is OnboardingState.Pin -> {
                    PinPad(state, onKey, onUsers)
                }

                OnboardingState.NoAccess -> {
                    Problem("No access to this server", listOf(ButtonAction("Switch user", onUsers, primary = true)))
                }

                OnboardingState.Starting -> {
                    Loading(Modifier.size(64.dp))
                }

                is OnboardingState.Linking -> {
                    Linking(state)
                }

                is OnboardingState.ChoosingServer -> {
                    Servers(state.servers, onPick)
                }

                is OnboardingState.Connecting -> {
                    Waiting("Connecting to ${state.server}")
                }

                OnboardingState.NoServers -> {
                    Problem(
                        "This Plex account has no servers",
                        listOf(
                            ButtonAction("Try again", onRetry, primary = true),
                            ButtonAction("Use another account", onSignInAgain),
                        ),
                    )
                }

                is OnboardingState.Unreachable -> {
                    Problem(
                        state.server?.let { "Can't reach $it" } ?: "Can't reach Plex",
                        listOfNotNull(
                            ButtonAction("Try again", onRetry, primary = true),
                            state.server?.let { ButtonAction("Downloads", onDownloads) },
                        ),
                    )
                }

                is OnboardingState.SignInRequired -> {
                    Problem(
                        "Plex sign-in ended",
                        listOfNotNull(
                            ButtonAction("Link Plex again", onSignInAgain, primary = true),
                            if (state.canOpenDownloads) ButtonAction("Downloads", onDownloads) else null,
                        ),
                    )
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
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(
        Modifier.width(420.dp).verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlayerText(if (state.offline) "Offline downloads" else "Who’s watching?", style = PlayerTheme.type.headline)
        state.users.forEachIndexed { index, user ->
            WideRow({ onUser(user) }, (if (index == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerText(user.title, style = PlayerTheme.type.title, modifier = Modifier.weight(1f))
                    if (user.requiresPin) PlayerText("PIN", style = PlayerTheme.type.bodyLarge)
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
        Modifier.verticalScroll(rememberScrollState()).padding(8.dp).onPreviewKeyEvent {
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
        PlayerText(
            if (state.wrong) "Incorrect PIN. Try again" else "PIN for ${state.user.title}",
            style = PlayerTheme.type.title,
        )
        PlayerText(
            List(4) {
                if (it <
                    state.digits
                ) {
                    "●"
                } else {
                    "○"
                }
            }.joinToString("  "),
            style = PlayerTheme.type.headline,
            color = PlayerTheme.colors.primary,
        )
        for (row in listOf("123", "456", "789", "×0⌫")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (key in row) {
                    PlayerButton(
                        ButtonAction(key.toString(), { if (key == '×') onUsers() else onKey(key) }),
                        (if (key == '1') Modifier.focusRequester(first) else Modifier).width(80.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Waiting(text: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Loading(Modifier.size(64.dp))
        PlayerText(text, style = PlayerTheme.type.title)
    }
}

@Composable
private fun Linking(state: OnboardingState.Linking) {
    ByInput(remote = { LinkByCode(state) }, touch = { LinkInBrowser(state) })
}

/** On a phone the code's own link opens Plex in the browser with the code filled in; this screen keeps waiting. */
@Composable
private fun LinkInBrowser(state: OnboardingState.Linking) {
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PlayerText("Sign in with Plex", style = PlayerTheme.type.hero)
        PlayerText(
            "Approve this app on plex.tv, then come back here.",
            style = PlayerTheme.type.bodyLarge,
            color = PlayerTheme.colors.onSurfaceVariant,
        )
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
    Row(horizontalArrangement = Arrangement.spacedBy(56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(400.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PlayerText("Sign in with Plex", style = PlayerTheme.type.hero)
            PlayerText(
                "Scan the code with your phone, or go to plex.tv/link and enter",
                style = PlayerTheme.type.bodyLarge,
                color = PlayerTheme.colors.onSurfaceVariant,
            )
            PlayerText(
                state.code.chunked(1).joinToString(" "),
                style = PlayerTheme.type.hero,
                color = PlayerTheme.colors.primary,
            )
        }
        Panel {
            QrCode(state.link, Modifier.padding(20.dp).size(200.dp))
        }
    }
}

@Composable
private fun Servers(
    servers: List<ServerOption>,
    onPick: (String) -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PlayerText("Choose a server", style = PlayerTheme.type.hero, modifier = Modifier.padding(bottom = 12.dp))
        servers.forEachIndexed { index, server ->
            WideRow(
                onClick = { onPick(server.identifier) },
                modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth(),
            ) { PlayerText(server.name, style = PlayerTheme.type.title) }
        }
    }
}

@Composable
private fun Problem(
    text: String,
    actions: List<ButtonAction>,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
        PlayerText(text, style = PlayerTheme.type.headline)
        ButtonGroup(actions, Modifier.focusRequester(focus))
    }
}
