package com.sammykins.player.feature.onboarding

import android.Manifest
import android.content.Context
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.Popover
import com.sammykins.player.core.designsystem.PopoverActions
import com.sammykins.player.core.designsystem.ProfileProvider
import com.sammykins.player.core.designsystem.RowGroup
import com.sammykins.player.core.designsystem.ShelfskipMark
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.popoverFieldWidth
import com.sammykins.player.core.designsystem.popoverListWidth
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.NearbyServer
import com.sammykins.player.jellyfin.ServerAddress
import com.sammykins.player.jellyfin.discoverJellyfin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.Base64
import javax.net.ssl.SSLException

private sealed interface Page {
    data object Choose : Page

    data object Accounts : Page

    data object Nearby : Page

    data object Ip : Page

    data object Address : Page

    data class Warning(
        val target: ServerAddress,
    ) : Page

    data object Password : Page

    data class Code(
        val code: String,
    ) : Page

    data object Remove : Page
}

/** A transfer may restart without the activity or while another viewer is selected. */
fun Context.savedJellyfin(id: String): Jellyfin? {
    val value = getSharedPreferences("providers", Context.MODE_PRIVATE).getString(id, null) ?: return null
    return runCatching { Jellyfin.restore(profileKey("jellyfin-logins"), Base64.getDecoder().decode(value)) }
        .getOrNull()
        ?.takeIf { it.storageId == id }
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
    private var nearby by mutableStateOf<List<NearbyServer>?>(null)
    private var localAccess = true
    private var entry: Page = Page.Nearby
    private var signIn: Jellyfin.SignIn? = null
    private var user by mutableStateOf("")
    private var hasPlex by mutableStateOf(false)

    /** Who Plex opens as when it isn't the active account. Null when it asks at launch. */
    private var plexViewer by mutableStateOf<String?>(null)
    var generation by mutableIntStateOf(0)
        private set
    private var added: Jellyfin? = null
    val jellyfinAccounts get() = accounts
    private var pairing = false
    var linkedForPairing by mutableStateOf<Jellyfin?>(null)
        private set

    fun addPairedJellyfin() {
        pairing = true
        linkedForPairing = null
        nearby = null
        show(Page.Nearby)
    }

    fun takePairedJellyfin(): Jellyfin? = linkedForPairing.also { linkedForPairing = null }

    /** The welcome for a login this device has just gained, or one that hasn't seen the poster wall. */
    fun takeArrival(): HomeArrival? {
        val login = added ?: active ?: return null
        val wall = store.wall(login.storageId, fresh = added != null)
        added = null
        return wall?.let { HomeArrival(login.serverName, null, it) }
    }

    init {
        viewModelScope.launch {
            val saved =
                withContext(Dispatchers.IO) {
                    store.all.keys
                        .filter { it.startsWith("jellyfin_") }
                        .mapNotNull(context::savedJellyfin)
                }
            accounts = saved
            loadPlex()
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
        pairing = false
        show(Page.Accounts)
        viewModelScope.launch { loadPlex() }
    }

    private suspend fun loadPlex() {
        val (linked, viewer) = withContext(Dispatchers.IO) { plex.hasAccount() to plex.home.last()?.title }
        hasPlex = linked
        plexViewer = viewer.takeIf { linked }
    }

    private fun show(next: Page?) {
        job?.cancel()
        error = null
        busy = false
        page = next
    }

    private fun select(server: Jellyfin?) {
        if (server != null) plex.replaceDirectory(null)
        store.edit { putString("active", server?.storageId) }
        active = server
        choosing = false
        show(null)
        generation++
    }

    /** Forgets the account in use on this device. Its downloads stay. */
    private fun signOut() {
        val jellyfin = active
        store.edit {
            jellyfin?.let { remove(it.storageId) }
            remove("active")
        }
        accounts = accounts.filterNot { it === jellyfin }
        active = null
        choosing = true
        // Plex can finish a connection attempt before it lets go.
        ready = false
        viewModelScope.launch {
            withContext(Dispatchers.IO) { if (jellyfin == null) plex.signOut() }
            loadPlex()
            generation++
            ready = true
            show(if (accounts.isNotEmpty() || hasPlex) Page.Accounts else Page.Choose)
            withContext(Dispatchers.IO) { runCatching { jellyfin?.logout() } }
        }
    }

    private fun discover(granted: Boolean) {
        if (page != Page.Nearby) return
        localAccess = granted
        job?.cancel()
        nearby = null
        error = null
        if (!granted) {
            error = "Allow local network access to find nearby servers."
            nearby = emptyList()
            return
        }
        job =
            viewModelScope.launch {
                nearby =
                    try {
                        withContext(Dispatchers.IO) { discoverJellyfin() }
                    } catch (_: IOException) {
                        emptyList()
                    } catch (_: SecurityException) {
                        emptyList()
                    }
            }
    }

    private fun connect(input: String) {
        if (busy) return
        entry = requireNotNull(page)
        val target =
            try {
                ServerAddress(input)
            } catch (_: IllegalArgumentException) {
                error =
                    if (input.trim().startsWith("http://", ignoreCase = true)) {
                        "HTTP requires a private network IP address."
                    } else {
                        "Enter a valid server address."
                    }
                return
            }
        if (entry == Page.Ip && target.httpAlternative == null) {
            error = "Enter a private IP address or choose Custom address."
            return
        }
        if (target.local && !localAccess) {
            error = "Allow local network access in Android settings, then choose Search again."
            return
        }
        if (target.unencrypted) show(Page.Warning(target)) else login(target = target)
    }

    private fun login(
        password: String? = null,
        target: ServerAddress? = null,
    ) {
        if (busy) return
        if (password != null && user.isBlank()) {
            error = "Enter your username."
            return
        }
        busy = true
        error = null
        val approval = (page as? Page.Warning)?.target
        job?.cancel()
        val name = user
        job =
            viewModelScope.launch {
                try {
                    val server =
                        if (password != null) {
                            val session = requireNotNull(signIn)
                            withContext(Dispatchers.IO) { session.signIn(name, password) }
                        } else {
                            val endpoint = requireNotNull(target)
                            val session =
                                try {
                                    withContext(Dispatchers.IO) { Jellyfin.SignIn(endpoint.display, approval) }
                                } catch (e: IOException) {
                                    val alternative = endpoint.httpAlternative
                                    if (alternative == null) throw e
                                    if (e !is ConnectException && e !is SocketTimeoutException) throw e
                                    show(Page.Warning(alternative))
                                    return@launch
                                }
                            signIn = session
                            val request =
                                try {
                                    withContext(Dispatchers.IO) { session.quickConnect() }
                                } catch (e: JellyfinError) {
                                    if (e.status !in listOf(400, 401, 403, 404, 405)) throw e
                                    show(Page.Password)
                                    return@launch
                                }
                            page = Page.Code(request.code)
                            var linked: Jellyfin? = null
                            while (linked == null) {
                                delay(2000)
                                linked =
                                    try {
                                        withContext(Dispatchers.IO) { request.poll() }
                                    } catch (e: IOException) {
                                        // The code outlives a dropped connection. An answer can mean it has expired.
                                        if (e is JellyfinError) throw e
                                        null
                                    }
                            }
                            linked
                        }
                    val encrypted = withContext(Dispatchers.IO) { Base64.getEncoder().encodeToString(server.seal(key)) }
                    store.edit { putString(server.storageId, encrypted) }
                    added = server.takeIf { accounts.none { it.storageId == server.storageId } }
                    accounts = accounts.filterNot { it.storageId == server.storageId } + server
                    user = ""
                    address = ""
                    signIn = null
                    if (!pairing) {
                        select(server)
                    } else {
                        pairing = false
                        added = null
                        show(null)
                        linkedForPairing = server
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    busy = false
                    if (password == null) page = entry
                    error =
                        when {
                            e is JellyfinError && e.authentication && e.status == 401 -> {
                                "Check your username and password."
                            }

                            e is SSLException -> {
                                "Couldn’t verify HTTPS. Check the server address and certificate."
                            }

                            else -> {
                                "Couldn’t reach Jellyfin. Check the server address and network."
                            }
                        }
                }
            }
    }

    private fun accountRows(
        current: Page,
        plexUser: String,
    ): List<List<ProfileEntry>> {
        if (current != Page.Accounts && current != Page.Choose) return emptyList()
        val linked = hasPlex || plexUser.isNotBlank()
        val label =
            when {
                current == Page.Choose -> "Plex"
                plexUser.isNotBlank() -> "$plexUser · Plex"
                linked -> listOfNotNull(plexViewer, "Plex").joinToString(" · ")
                else -> "Sign in with Plex"
            }
        val plexRow =
            ProfileEntry(label, PlayerIcons.Account, inUse = plexUser.isNotBlank()) {
                if (active == null && !choosing && linked) show(null) else select(null)
            }
        val addJellyfin = {
            nearby = null
            address = ""
            user = ""
            signIn = null
            show(Page.Nearby)
        }
        if (current == Page.Choose) {
            return listOf(listOf(plexRow, ProfileEntry("Jellyfin", PlayerIcons.Account, onClick = addJellyfin)))
        }
        val jellyfin =
            accounts.map { account ->
                val name = "${account.userName} · Jellyfin · ${account.serverName}"
                ProfileEntry(name, PlayerIcons.Account, inUse = account === active) {
                    if (account === active) show(null) else select(account)
                }
            }
        val switch =
            ProfileEntry("Switch Plex user", PlayerIcons.Party) {
                plex.switchUser()
                plexViewer = null
                select(null)
            }
        // Plex is the account in use when no Jellyfin one is.
        val used = if (active != null) "Jellyfin" else "Plex".takeIf { hasPlex }
        return listOfNotNull(
            listOf(plexRow) + jellyfin,
            listOfNotNull(
                switch.takeIf { linked },
                ProfileEntry("Add Jellyfin account", PlayerIcons.Add, onClick = addJellyfin),
            ),
            used?.let { listOf(ProfileEntry("Sign out of $it", PlayerIcons.SignOut) { show(Page.Remove) }) },
        )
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
        val context = LocalContext.current
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), ::discover)

        fun search() {
            if (Build.VERSION.SDK_INT >= 37 &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            } else {
                discover(true)
            }
        }
        LaunchedEffect(current) { if (current == Page.Nearby && nearby == null && !busy) search() }
        val canClose = !choosing || (current != Page.Accounts && current != Page.Choose)

        fun back() =
            show(
                when (current) {
                    Page.Password, is Page.Code, is Page.Warning -> {
                        entry
                    }

                    Page.Ip, Page.Address -> {
                        Page.Nearby
                    }

                    Page.Remove -> {
                        Page.Accounts
                    }

                    Page.Nearby -> {
                        if (pairing) {
                            pairing = false
                            null
                        } else if (choosing && accounts.isEmpty() && !hasPlex) {
                            Page.Choose
                        } else {
                            Page.Accounts
                        }
                    }

                    Page.Choose, Page.Accounts -> {
                        null
                    }
                },
            )
        val body: @Composable () -> Unit = {
            key(current) {
                ProfileScreen(
                    current,
                    error,
                    busy,
                    address,
                    {
                        if (busy) show(current)
                        error = null
                        address = it
                    },
                    user,
                    { user = it },
                    { login(password = it) },
                    { show(it) },
                    if (canClose) ::back else null,
                    nearby,
                    ::search,
                    ::connect,
                    { login(target = it) },
                    accountRows(current, plexUser),
                    active?.serverName ?: "Plex",
                    ::signOut,
                )
            }
        }
        if (choosing) {
            BackHandler(canClose) { back() }
            PlayerBackground(modifier) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Popover { Panel { body() } }
                }
            }
        } else {
            // Signing in to Jellyfin mixes typing with lists, so all its steps share one place.
            val signingIn = current != Page.Accounts && current != Page.Choose && current != Page.Remove
            PlayerDialog(::back, centred = signingIn) { Panel { body() } }
        }
    }
}

@Composable
fun rememberProfiles(plex: PlexSession): Profiles {
    val app = LocalContext.current.applicationContext
    return viewModel { Profiles(app, plex) }
}

private class ProfileEntry(
    val label: String,
    val icon: ImageVector,
    val inUse: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
private fun ProfileRows(entries: List<ProfileEntry>) = RowGroup(entries.map { { ProfileRow(it) } })

@Composable
private fun ProfileRow(entry: ProfileEntry) {
    WideRow(entry.onClick, Modifier.fillMaxWidth(), verticalPadding = if (touch()) 14.dp else 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PlayerIcon(entry.icon, null)
            PlayerText(
                entry.label,
                Modifier.weight(1f),
                style = if (touch()) PlayerTheme.type.bodyLarge else PlayerTheme.type.title,
            )
            if (entry.inUse) PlayerIcon(PlayerIcons.Check, "In use")
        }
    }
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
    login: (String) -> Unit,
    show: (Page) -> Unit,
    back: (() -> Unit)?,
    nearby: List<NearbyServer>? = null,
    search: () -> Unit = {},
    connect: (String) -> Unit = {},
    approve: (ServerAddress) -> Unit = {},
    groups: List<List<ProfileEntry>> = emptyList(),
    account: String = "Plex",
    signOut: () -> Unit = {},
) {
    val first = remember { FocusRequester() }
    var password by remember(page) { mutableStateOf("") }
    LaunchedEffect(page) { first.requestFocus() }
    val title =
        when (page) {
            Page.Accounts -> "Profiles"
            Page.Choose -> "Sign in"
            Page.Remove -> "Sign out?"
            is Page.Code -> "Quick Connect"
            is Page.Warning -> "Use an unencrypted connection?"
            Page.Nearby, Page.Address, Page.Ip -> "Connect to Jellyfin"
            Page.Password -> "Sign in with Jellyfin"
        }
    val nearbyOnTv = page == Page.Nearby && !touch()
    val width =
        when (page) {
            Page.Accounts, Page.Choose -> {
                Modifier.popoverListWidth(listOf(title) + groups.flatten().map { it.label })
            }

            Page.Nearby -> {
                if (nearbyOnTv) {
                    Modifier.popoverFieldWidth()
                } else {
                    Modifier.popoverListWidth(listOf(title) + nearby.orEmpty().map { it.label })
                }
            }

            Page.Ip, Page.Address, Page.Password -> {
                Modifier.popoverFieldWidth()
            }

            else -> {
                Modifier
            }
        }
    Column(
        width
            .imePadding()
            .panelScroll()
            .padding(horizontal = 24.dp, vertical = if (nearbyOnTv) 16.dp else 24.dp)
            .focusRequester(first),
        verticalArrangement = Arrangement.spacedBy(if (nearbyOnTv) 8.dp else 12.dp),
    ) {
        ShelfskipMark()
        PlayerText(title, style = if (touch()) PlayerTheme.type.headline else PlayerTheme.type.hero)
        if (error != null) PlayerText(error)
        when (page) {
            Page.Nearby -> {
                if (busy) {
                    PlayerText("Connecting…")
                } else if (nearby == null) {
                    PlayerText("Looking for servers…")
                }
                if (nearby != null && nearby.isEmpty() && error == null) PlayerText("No nearby servers found.")
                if (!nearby.isNullOrEmpty()) {
                    ProfileRows(
                        nearby.map { server ->
                            ProfileEntry(server.label, PlayerIcons.Library) { connect(server.address.display) }
                        },
                    )
                }
                val again = ProfileEntry("Search again", PlayerIcons.Refresh, onClick = search)
                ProfileRows(
                    listOfNotNull(
                        ProfileEntry("Enter IP address", PlayerIcons.Edit) { show(Page.Ip) },
                        ProfileEntry("Custom address", PlayerIcons.Edit) { show(Page.Address) },
                        again.takeIf { nearby != null && !busy },
                    ),
                )
            }

            Page.Ip, Page.Address -> {
                val ip = page == Page.Ip
                Field(
                    if (ip) "IP address" else "Domain or full URL",
                    address,
                    setAddress,
                    if (ip) KeyboardType.Decimal else KeyboardType.Uri,
                )
            }

            is Page.Warning -> {
                PlayerText(page.target.display)
                PlayerText(
                    "Anyone who can intercept this connection could use your sign-in token or password. " +
                        "Only continue on a network you trust.",
                )
            }

            Page.Password -> {
                Field("Username", user, setUser, KeyboardType.Text)
                Field("Password", password, { password = it }, KeyboardType.Password)
            }

            is Page.Code -> {
                PlayerText(page.code.chunked(1).joinToString(" "), style = PlayerTheme.type.hero)
            }

            Page.Accounts, Page.Choose, Page.Remove -> {
                groups.forEach { ProfileRows(it) }
            }
        }
        PopoverActions {
            when (page) {
                Page.Nearby -> {}

                Page.Ip, Page.Address -> {
                    val label = if (busy) "Connecting…" else "Connect"
                    PlayerButton(ButtonAction(label, { connect(address) }, primary = true))
                    if (page == Page.Ip) PlayerButton(ButtonAction("Custom address", { show(Page.Address) }))
                }

                is Page.Warning -> {
                    PlayerButton(ButtonAction("Go back", requireNotNull(back), primary = true))
                    val label = if (busy) "Connecting…" else "Use HTTP for this server"
                    PlayerButton(ButtonAction(label, { approve(page.target) }))
                }

                Page.Password -> {
                    val label = if (busy) "Connecting…" else "Sign in"
                    PlayerButton(ButtonAction(label, { login(password) }, primary = true))
                }

                is Page.Code -> {
                    PlayerButton(ButtonAction("Use password", { show(Page.Password) }))
                }

                Page.Accounts, Page.Choose -> {}

                Page.Remove -> {
                    PlayerButton(ButtonAction("Sign out of $account", signOut, primary = true))
                }
            }
            if (back != null && page !is Page.Warning) PlayerButton(ButtonAction("Back", back, PlayerIcons.Back))
        }
    }
}

private val NearbyServer.label get() = "$name · ${address.display}"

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
    val shape = RoundedCornerShape(14.dp)
    val ring = if (focused) Modifier.border(2.dp, PlayerTheme.colors.primary, shape) else Modifier
    PlayerText(label, style = PlayerTheme.type.label)
    BasicTextField(
        value,
        change,
        Modifier
            .fillMaxWidth()
            .background(PlayerTheme.colors.surfaceContainerHigh, shape)
            .onFocusChanged {
                focused = it.isFocused
            }.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    // Spatial search from a full-width field can land on Back instead of Connect.
                    Key.DirectionDown -> focus.moveFocus(FocusDirection.Next)

                    Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)

                    else -> false
                }
            }.then(ring)
            .padding(14.dp),
        singleLine = true,
        textStyle = PlayerTheme.type.bodyLarge.copy(color = color),
        cursorBrush = SolidColor(color),
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }),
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

private class JellyfinPages : PreviewParameterProvider<Page> {
    override val values =
        sequenceOf(
            Page.Nearby,
            Page.Ip,
            Page.Address,
            Page.Warning(ServerAddress("http://192.168.1.20:8096")),
            Page.Code("482631"),
            Page.Password,
            Page.Remove,
        )
}

@Preview(widthDp = 390, heightDp = 820)
@Composable
private fun JellyfinPhone(
    @PreviewParameter(JellyfinPages::class) page: Page,
) = JellyfinPreview(page, Input.Touch)

@Preview(device = "id:tv_1080p")
@Composable
private fun JellyfinTV(
    @PreviewParameter(JellyfinPages::class) page: Page,
) = JellyfinPreview(page, Input.Remote)

@Preview(widthDp = 320, heightDp = 400, fontScale = 1.6f)
@Composable
private fun LongServerName() = JellyfinPreview(Page.Remove, Input.Touch, "Living room media server")

@Composable
private fun JellyfinPreview(
    page: Page,
    input: Input,
    name: String = "Lounge",
) {
    PlayerTheme(input = input) {
        PlayerBackground {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Popover {
                    Panel {
                        ProfileScreen(
                            page,
                            null,
                            false,
                            "",
                            {},
                            "",
                            {},
                            {},
                            {},
                            {},
                            listOf(NearbyServer(name, ServerAddress("http://192.168.1.20:8096"))),
                            account = name,
                        )
                    }
                }
            }
        }
    }
}

@Preview(device = "id:tv_1080p")
@Composable
private fun ProfilesTV(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    PlayerTheme(profile = profile) {
        PlayerBackground {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Popover {
                    Panel {
                        val groups =
                            listOf(
                                listOf(
                                    ProfileEntry("Alex · Plex", PlayerIcons.Account) {},
                                    ProfileEntry("Sam · Jellyfin · Lounge", PlayerIcons.Account, inUse = true) {},
                                ),
                                listOf(
                                    ProfileEntry("Switch Plex user", PlayerIcons.Party) {},
                                    ProfileEntry("Add Jellyfin account", PlayerIcons.Add) {},
                                ),
                                listOf(ProfileEntry("Sign out of Jellyfin", PlayerIcons.SignOut) {}),
                            )
                        ProfileScreen(
                            Page.Accounts,
                            null,
                            false,
                            "",
                            {},
                            "",
                            {},
                            {},
                            {},
                            {},
                            groups = groups,
                        )
                    }
                }
            }
        }
    }
}
