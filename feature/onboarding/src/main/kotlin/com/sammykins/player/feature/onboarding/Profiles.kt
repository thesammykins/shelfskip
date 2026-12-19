package com.sammykins.player.feature.onboarding

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ShelfskipMark
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64

private sealed interface Page {
    data object Choose : Page

    data object Accounts : Page

    data object Address : Page

    data object Password : Page

    data class Code(
        val code: String,
    ) : Page

    data object Remove : Page
}

class Profiles internal constructor(
    context: Context,
    private val plex: PlexSession,
) : ViewModel() {
    private val store = context.getSharedPreferences("providers", Context.MODE_PRIVATE)
    private val key by lazy { profileKey("jellyfin-logins") }
    private var accounts by mutableStateOf(listOf<Jellyfin>())
    var active by mutableStateOf<Jellyfin?>(null)
        private set
    private var ready by mutableStateOf(false)
    private var choosing by mutableStateOf(false)
    private var page by mutableStateOf<Page?>(null)
    private var job: Job? = null
    private var error by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var address by mutableStateOf("")
    private var user by mutableStateOf("")
    private var hasPlex by mutableStateOf(false)
    var generation by mutableIntStateOf(0)
        private set

    init {
        viewModelScope.launch {
            val saved =
                withContext(Dispatchers.IO) {
                    store.all.filterKeys { it.startsWith("jellyfin_") }.mapNotNull { (id, value) ->
                        runCatching { Jellyfin.restore(key, Base64.getDecoder().decode(value as String)) }
                            .getOrNull()
                            ?.takeIf { it.storageId == id }
                    } to plex.hasAccount()
                }
            accounts = saved.first
            hasPlex = saved.second
            active = accounts.find { it.storageId == store.getString("active", null) }
            if (active == null && (!hasPlex || store.contains("active"))) {
                choosing = true
                show(if (accounts.isNotEmpty() || hasPlex) Page.Accounts else Page.Choose)
            }
            ready = true
        }
    }

    val showCatalog get() = ready && !choosing

    fun open() {
        show(Page.Accounts)
        viewModelScope.launch { hasPlex = withContext(Dispatchers.IO) { plex.hasAccount() } }
    }

    private fun show(next: Page?) {
        job?.cancel()
        error = null
        busy = false
        page = next
    }

    private fun select(server: Jellyfin?) {
        store.edit { putString("active", server?.storageId) }
        active = server
        choosing = false
        show(null)
        generation++
    }

    private fun login(password: String?) {
        if (busy) return
        if (address.isBlank() || address.trim().startsWith("http://", ignoreCase = true)) {
            error = "Enter an HTTPS server address."
            page = Page.Address
            return
        }
        if (password != null && user.isBlank()) {
            error = "Enter your username."
            return
        }
        busy = true
        error = null
        val target = address.trim().let { if ("://" in it) it else "https://$it" }
        val name = user
        job =
            viewModelScope.launch {
                try {
                    val signIn = withContext(Dispatchers.IO) { Jellyfin.SignIn(target) }
                    val server =
                        if (password != null) {
                            withContext(Dispatchers.IO) { signIn.signIn(name, password) }
                        } else {
                            val request = withContext(Dispatchers.IO) { signIn.quickConnect() }
                            page = Page.Code(request.code)
                            var linked: Jellyfin? = null
                            while (linked == null) {
                                delay(2000)
                                linked = withContext(Dispatchers.IO) { request.poll() }
                            }
                            linked
                        }
                    val encrypted = withContext(Dispatchers.IO) { Base64.getEncoder().encodeToString(server.seal(key)) }
                    store.edit { putString(server.storageId, encrypted) }
                    accounts = accounts.filterNot { it.storageId == server.storageId } + server
                    user = ""
                    address = ""
                    select(server)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    busy = false
                    if (page is Page.Code) page = Page.Address
                    error =
                        when {
                            e is JellyfinError && password == null -> "Quick Connect unavailable. Try your password."
                            e is JellyfinError && e.status == 401 -> "Check your username and password."
                            else -> "Couldn’t connect. Check the Jellyfin server address."
                        }
                }
            }
    }

    @Composable
    fun Overlay(
        plexUser: String,
        modifier: Modifier = Modifier,
    ) {
        if (!ready) {
            PlayerBackground(modifier) { Loading() }
            return
        }
        val current = page ?: return
        val canClose = !choosing || (current != Page.Accounts && (current != Page.Choose || accounts.isNotEmpty()))

        fun back() =
            show(
                when (current) {
                    Page.Password, is Page.Code -> Page.Address
                    Page.Remove -> Page.Accounts
                    Page.Address -> if (choosing && accounts.isEmpty()) Page.Choose else Page.Accounts
                    Page.Choose -> if (accounts.isEmpty()) null else Page.Accounts
                    Page.Accounts -> null
                },
            )
        val body: @Composable () -> Unit = {
            key(current) {
                ProfileScreen(
                    current,
                    error,
                    busy,
                    address,
                    { address = it },
                    user,
                    { user = it },
                    ::login,
                    { show(it) },
                    if (canClose) ::back else null,
                ) {
                    if (current == Page.Remove) {
                        val removed = active
                        if (removed != null) {
                            PlayerButton(
                                ButtonAction("Sign out of ${removed.serverName}", {
                                    store.edit {
                                        remove(removed.storageId)
                                        remove("active")
                                    }
                                    accounts = accounts - removed
                                    active = null
                                    choosing = true
                                    generation++
                                    show(Page.Accounts)
                                    viewModelScope.launch(Dispatchers.IO) { runCatching { removed.logout() } }
                                }),
                            )
                        }
                    } else {
                        val linked = hasPlex || plexUser.isNotBlank()
                        WideRow({ if (active == null && !choosing && linked) show(null) else select(null) }) {
                            PlayerText(
                                when {
                                    current == Page.Choose -> "Plex"
                                    plexUser.isNotBlank() -> "✓  $plexUser · Plex"
                                    linked -> "Plex"
                                    else -> "Sign in with Plex"
                                },
                            )
                        }
                        if (current == Page.Accounts) {
                            if (linked) {
                                WideRow({
                                    plex.switchUser()
                                    select(null)
                                }) { PlayerText("Switch Plex user") }
                            }
                            accounts.forEach { account ->
                                WideRow({ if (account === active) show(null) else select(account) }) {
                                    val tick = if (account === active) "✓  " else ""
                                    PlayerText("$tick${account.userName} · Jellyfin · ${account.serverName}")
                                }
                            }
                        }
                        WideRow({ show(Page.Address) }) {
                            PlayerText(if (current == Page.Choose) "Jellyfin" else "Add Jellyfin account")
                        }
                        if (active != null) PlayerButton(ButtonAction("Sign out of Jellyfin", { show(Page.Remove) }))
                    }
                }
            }
        }
        if (choosing) {
            BackHandler(canClose) { back() }
            PlayerBackground(modifier) {
                Box(Modifier.fillMaxSize().catalogInsets(), contentAlignment = Alignment.Center) { body() }
            }
        } else {
            PlayerDialog(::back) { Panel { body() } }
        }
    }
}

@Composable
fun rememberProfiles(plex: PlexSession): Profiles {
    val app = LocalContext.current.applicationContext
    return viewModel { Profiles(app, plex) }
}

@Composable
private fun ProfileScreen(
    page: Page,
    error: String?,
    busy: Boolean,
    address: String,
    setAddress: (String) -> Unit,
    user: String,
    setUser: (String) -> Unit,
    login: (String?) -> Unit,
    show: (Page) -> Unit,
    back: (() -> Unit)?,
    accounts: @Composable () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(page) { first.requestFocus() }
    Column(
        Modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .imePadding()
            .panelScroll()
            .padding(24.dp)
            .focusRequester(first),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ShelfskipMark()
        val title =
            when (page) {
                Page.Accounts -> "Profiles"
                Page.Choose -> "Sign in"
                Page.Remove -> "Sign out?"
                is Page.Code -> "Quick Connect"
                else -> "Sign in with Jellyfin"
            }
        PlayerText(title, style = PlayerTheme.type.headline)
        if (error != null) PlayerText(error)
        when (page) {
            Page.Address -> {
                Field("Server address", address, setAddress, KeyboardType.Uri)
                PlayerButton(
                    ButtonAction(if (busy) "Connecting…" else "Quick Connect", { login(null) }, primary = true),
                )
                PlayerButton(ButtonAction("Use password", { show(Page.Password) }))
            }

            Page.Password -> {
                var password by remember { mutableStateOf("") }
                Field("Username", user, setUser, KeyboardType.Text)
                Field("Password", password, { password = it }, KeyboardType.Password)
                PlayerButton(ButtonAction(if (busy) "Connecting…" else "Sign in", { login(password) }, primary = true))
            }

            is Page.Code -> {
                PlayerText(page.code.chunked(1).joinToString(" "), style = PlayerTheme.type.hero)
                PlayerButton(ButtonAction("Use password", { show(Page.Password) }))
            }

            else -> {
                accounts()
            }
        }
        if (back != null) PlayerButton(ButtonAction("Back", back, PlayerIcons.Back))
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    change: (String) -> Unit,
    type: KeyboardType,
) {
    val focus = LocalFocusManager.current
    val color = PlayerTheme.colors.onSurface
    var focused by remember { mutableStateOf(false) }
    val ring = if (focused) Modifier.border(2.dp, PlayerTheme.colors.primary, RoundedCornerShape(14.dp)) else Modifier
    PlayerText(label, style = PlayerTheme.type.label)
    Panel {
        BasicTextField(
            value,
            change,
            Modifier
                .fillMaxWidth()
                .onFocusChanged {
                    focused = it.isFocused
                }.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
                        Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
                        else -> false
                    }
                }.then(ring)
                .padding(14.dp),
            singleLine = true,
            textStyle = PlayerTheme.type.bodyLarge.copy(color = color),
            cursorBrush = SolidColor(color),
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
            visualTransformation =
                if (type ==
                    KeyboardType.Password
                ) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
        )
    }
}

@Preview(widthDp = 390, heightDp = 820)
@Composable
private fun JellyfinPhone() {
    PlayerTheme(input = Input.Touch) {
        PlayerBackground {
            ProfileScreen(Page.Address, null, false, "", {}, "", {}, {}, {}, {}) {}
        }
    }
}

private class ProfileDisplays : PreviewParameterProvider<DisplayProfile> {
    override val values = DisplayProfile.entries.asSequence()
}

@Preview(device = "id:tv_1080p")
@Composable
private fun ProfilesTV(
    @PreviewParameter(ProfileDisplays::class) profile: DisplayProfile,
) {
    PlayerTheme(profile = profile) {
        PlayerBackground {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Panel {
                    ProfileScreen(Page.Accounts, null, false, "", {}, "", {}, {}, {}, {}) {
                        WideRow({}) { PlayerText("Alex · Plex") }
                        WideRow({}) { PlayerText("Switch Plex user") }
                        WideRow({}) { PlayerText("✓  Sam · Jellyfin · Lounge") }
                        WideRow({}) { PlayerText("Add Jellyfin account") }
                        PlayerButton(ButtonAction("Sign out of Jellyfin", {}))
                    }
                }
            }
        }
    }
}
