package com.sammykins.player.feature.onboarding

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.HomeUser
import com.sammykins.player.plex.PlexAccount
import com.sammykins.player.plex.PlexDirectory
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexSignInRequired
import com.sammykins.player.plex.ServerChoice
import com.sammykins.player.plex.ServerUnreachable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

private const val POLL_MILLIS = 2_000L
private const val TAG = "Onboarding"

private fun monitor(event: String) {
    val tag = "PlayerMonitor"
    if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, event)
}

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

data class Connection(
    val server: PlexServer,
    val viewer: String,
    val arrival: HomeArrival,
)

data class CachedHome(
    val snapshot: HomeSnapshot? = null,
    val offlineId: String? = null,
    val arrival: HomeArrival? = null,
)

/** Links this box to a Plex account, picks a server and connects; on later launches it only connects. */
internal class OnboardingViewModel(
    private val session: PlexSession,
) : ViewModel() {
    private val mutableState = MutableStateFlow<OnboardingState>(OnboardingState.Starting)
    val state: StateFlow<OnboardingState> = mutableState

    private val connection = MutableStateFlow<Pair<PlexDirectory, Connection>?>(null)

    /**
     * Android can rebuild the activity, for example after a text size change, and keep this model. Give the new
     * screen the same connection, until another step starts or the viewer leaves.
     */
    val connected =
        connection.filterNotNull().filter { (directory) -> directory === session.directory }.map { it.second }
    private val offline = Channel<String>(Channel.CONFLATED)
    val downloads = offline.receiveAsFlow()

    val cachedHome = MutableStateFlow(CachedHome())

    private var users = OnboardingState.Users(emptyList(), false)
    private var pin = ""
    private lateinit var selected: HomeUser
    private lateinit var viewer: PlexAccount

    private var choices: List<ServerChoice> = emptyList()
    private var job: Job? = null

    init {
        retry()
    }

    fun retry() =
        step {
            val saved = io { session.saved() }
            if (saved == null && choices.isNotEmpty()) {
                showChoices()
                return@step
            }
            mutableState.value = saved?.let { OnboardingState.Connecting(it.name) } ?: OnboardingState.Starting
            if (saved != null) {
                io { session.launchHome(saved) }?.let {
                    cachedHome.value =
                        CachedHome(it, arrival = arrival(saved.name).copy(onWall = session.home.wall(it.storageId)))
                    monitor("home-snapshot-ready")
                }
            }
            try {
                restoreAccount()
            } catch (error: PlexHttpException) {
                // Only retry a saved session. Never repeat a link or PIN submission.
                if (saved == null || (error.status !in 500..599 && error.status != 408)) throw error
                monitor("plex-reconnect-${error.status}")
                delay(1_000)
                restoreAccount()
            }
        }

    private suspend fun restoreAccount() {
        monitor("plex-account-start")
        val account = io { session.account() }
        monitor("plex-account-end")
        if (account == null) link() else home(account)
    }

    fun signInAgain() =
        step {
            io { session.signOut() }
            choices = emptyList()
            users = OnboardingState.Users(emptyList(), false)
            link()
        }

    fun pick(identifier: String) {
        val choice = choices.firstOrNull { it.identifier == identifier } ?: return
        step { connect(choice) }
    }

    fun turnOff(servers: Set<String>) {
        session.turnOff(servers, null)
        retry()
    }

    /** Runs one step of sign-in, replacing any step still running. */
    private fun step(block: suspend () -> Unit) {
        job?.cancel()
        connection.value = null
        job =
            viewModelScope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PlexSignInRequired) {
                    session.replaceDirectory(null)
                    revokeCachedHome()
                    mutableState.value = OnboardingState.SignInRequired(canOpenDownloads = offlineServerName() != null)
                } catch (e: Exception) {
                    if (e is PlexHttpException && e.status in setOf(401, 403, 498)) revokeCachedHome()
                    val offlineId =
                        cachedHome.value.snapshot
                            ?.storageId
                            ?.takeIf { e is ServerUnreachable }
                    cachedHome.value = CachedHome(offlineId = offlineId)
                    val reason = if (e is PlexHttpException) "HTTP ${e.status}" else e.javaClass.simpleName
                    Log.w(TAG, "Sign-in step failed: $reason")
                    mutableState.value =
                        OnboardingState.Unreachable(
                            offlineServerName(),
                            serversOff =
                                session.directory
                                    ?.off
                                    .orEmpty()
                                    .isNotEmpty(),
                        )
                }
            }
    }

    private suspend fun revokeCachedHome() {
        val id = cachedHome.value.snapshot?.storageId
        cachedHome.value = CachedHome()
        if (id != null) io { session.forgetHome(id) }
    }

    private suspend fun offlineServerName(): String? =
        io { session.saved()?.name?.takeIf { session.home.users().isNotEmpty() } }

    private suspend fun home(account: PlexAccount) {
        val members = io { session.home.load(account) }
        users = OnboardingState.Users(members, false)
        val last = session.home.last() ?: return showUsers()
        val restored = io { session.home.restore(last, account) } ?: return showUsers()
        selected = last
        try {
            choose(restored, io { session.saved()?.identifier })
        } catch (error: PlexSignInRequired) {
            if (restored === account) throw error
            session.switchUser()
            showUsers()
        }
    }

    fun offlineUsers() =
        step {
            val machine = io { session.saved()?.identifier } ?: return@step
            users = OnboardingState.Users(session.home.users(), true)
            showUsers()
            val last = session.home.last() ?: return@step
            offline.send(session.home.storageId(machine, last))
        }

    fun backToUsers() {
        val current = state.value
        if (current == OnboardingState.NoAccess || (current is OnboardingState.Pin && !current.checking)) showUsers()
    }

    private fun showUsers() {
        connection.value = null
        session.replaceDirectory(null)
        cachedHome.value = CachedHome()
        pin = ""
        choices = emptyList()
        mutableState.value = users
    }

    fun pickUser(user: HomeUser) {
        if (state.value !is OnboardingState.Users) return
        selected = user
        if (user.requiresPin) mutableState.value = OnboardingState.Pin(user) else unlock(null)
    }

    fun key(key: Char) {
        val current = state.value as? OnboardingState.Pin ?: return
        if (current.checking) return
        pin = if (key == '⌫') pin.dropLast(1) else pin + key
        val next = OnboardingState.Pin(selected, pin.length)
        mutableState.value = next
        if (next.checking) unlock(pin)
    }

    private fun unlock(code: String?) {
        pin = ""
        if (code == null) mutableState.value = OnboardingState.Starting
        step {
            val saved = io { session.saved() }
            if (users.offline) {
                if (io { session.home.accepts(selected, code) }) {
                    val storage = session.home.storageId(checkNotNull(saved).identifier, selected)
                    showUsers()
                    offline.send(storage)
                    return@step
                }
            } else {
                val member = io { checkNotNull(session.account()).switchUser(selected, code) }
                if (member != null) {
                    io { session.home.record(selected, code) }
                    mutableState.value = OnboardingState.Starting
                    choose(member, saved?.identifier)
                    return@step
                }
            }
            mutableState.value = OnboardingState.Pin(selected, wrong = true)
        }
    }

    private suspend fun link() {
        cachedHome.value = CachedHome()
        mutableState.value = OnboardingState.Starting
        while (true) {
            val code = io { session.device.beginLink() }
            mutableState.value = OnboardingState.Linking(code.code, code.link.toString())
            Log.i(TAG, "Showing a link code until ${code.expiresAt}")
            while (Instant.now().isBefore(code.expiresAt)) {
                delay(POLL_MILLIS)
                // A dropped poll is retried on the next tick; only the code's expiry starts over.
                val account =
                    try {
                        io { session.device.poll(code) }
                    } catch (e: IOException) {
                        Log.w(TAG, "Link poll failed: ${e.message}")
                        null
                    }
                if (account != null) {
                    io { session.remember(account) }
                    return home(account)
                }
            }
        }
    }

    private suspend fun choose(
        account: PlexAccount,
        preferred: String?,
    ) {
        viewer = account
        monitor("plex-discovery-start")
        val directory = io { session.openDirectory(account, selected) }
        choices = directory.choices
        monitor("plex-discovery-end")
        val turnedOff = directory.off.any { it.machine == preferred }
        val choice = choices.firstOrNull { turnedOff || it.identifier == preferred }
        if (preferred != null && choice == null) revokeCachedHome()
        when {
            choice != null -> {
                try {
                    connect(choice)
                } catch (error: IOException) {
                    if (error is PlexSignInRequired || choices.size == 1) throw error
                    if (error is PlexHttpException && error.status in setOf(401, 403, 498)) revokeCachedHome()
                    // Saved Home actions remain bound to their original machine. Only browsing can continue.
                    for (other in choices - choice) {
                        try {
                            connect(other)
                            return
                        } catch (next: IOException) {
                            if (next is PlexSignInRequired) throw next
                        }
                    }
                    throw error
                }
            }

            choices.size == 1 -> {
                connect(choices.single())
            }

            choices.isEmpty() -> {
                mutableState.value = if (preferred == null) OnboardingState.NoServers else OnboardingState.NoAccess
            }

            else -> {
                showChoices()
            }
        }
    }

    val switchServer: (() -> Unit)?
        get() = if (choices.size > 1) ::showChoices else null

    private fun showChoices() {
        connection.value = null
        val names = checkNotNull(session.directory).listing.value.names
        mutableState.value =
            OnboardingState.ChoosingServer(names.map { (scope, name) -> ServerOption(scope.machine, name) })
    }

    private fun arrival(name: String): HomeArrival {
        val home = session.home
        return HomeArrival(name, if (home.welcomeShown) null else ({ home.welcomeShown = true }))
    }

    private suspend fun connect(choice: ServerChoice) {
        mutableState.value = OnboardingState.Connecting(choice.name)
        val directory = session.directory ?: throw PlexSignInRequired()
        val storageId = directory.scope(choice).storageId
        var arrival = arrival(choice.name)
        if (cachedHome.value.snapshot?.storageId != storageId) {
            cachedHome.value = CachedHome()
            val saved = io { session.cachedHome(storageId) }
            arrival = arrival.copy(onWall = session.home.wall(storageId, fresh = saved == null))
            saved?.let { cachedHome.value = CachedHome(it, arrival = arrival) }
        }
        monitor("plex-identity-start")
        val server = io { directory.connect(choice) }
        monitor("plex-identity-matched")
        io { session.save(choice, server, selected, viewer) }
        connection.value = directory to Connection(server, selected.title, arrival)
    }
}
