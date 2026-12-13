package com.sammykins.player

import android.Manifest
import android.app.PictureInPictureUiState
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.rememberAttachedDisplay
import com.sammykins.player.core.designsystem.rememberInput
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.tvhome.WatchLink
import com.sammykins.player.feature.collection.CollectionRoute
import com.sammykins.player.feature.details.DetailsRoute
import com.sammykins.player.feature.downloads.DownloadsRoute
import com.sammykins.player.feature.home.HomeRoute
import com.sammykins.player.feature.home.HomeSettings
import com.sammykins.player.feature.home.WatchlistRoute
import com.sammykins.player.feature.home.rememberHomePreferences
import com.sammykins.player.feature.library.LibraryRoute
import com.sammykins.player.feature.onboarding.OnboardingRoute
import com.sammykins.player.feature.person.PersonRoute
import com.sammykins.player.feature.player.HomeResume
import com.sammykins.player.feature.player.OpenDownload
import com.sammykins.player.feature.player.OpenExtra
import com.sammykins.player.feature.player.OpenPlayer
import com.sammykins.player.feature.player.PartyRoute
import com.sammykins.player.feature.player.PlayerPictureInPicture
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.feature.player.TitleStatus
import com.sammykins.player.feature.player.rememberParty
import com.sammykins.player.feature.player.syncBookmarks
import com.sammykins.player.feature.search.SearchRoute
import com.sammykins.player.feature.settings.Settings
import com.sammykins.player.feature.settings.SettingsRoute
import com.sammykins.player.model.Credit
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.playbackTarget
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.shared.HomeActions
import com.sammykins.player.shared.PlaybackSystemBars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Back stack keys. A feature adds its key here and one `entry` below; see AGENTS.md. */
private data object Home

private data class HomeSession(
    val generation: Int,
)

private data object Library

private data object Search

private data object DownloadsPage

private data object WatchlistPage

private data object SettingsPage

private data object PartyPage

private data class LocalPlayer(
    val downloadId: Int,
)

// A person can lead back to the same title. Give each visit its own focus and scroll state.
private class Details(
    val titleId: String,
    val season: Int? = null,
    val resumeFromHome: Boolean = false,
)

private class Person(
    val credit: Credit,
    val title: String,
)

/** A trailer or other extra, played from its start. */
private class ExtraPlayer(
    val extraId: String,
)

/** A collection or video playlist. */
private data class Group(
    val groupId: String,
)

private data class Player(
    val titleId: String,
    val start: PlayerStart? = null,
    val launcherVisit: Long? = null,
    /** Started from a collection or playlist, which plays the next title when this one ends. */
    val queued: Boolean = false,
    val home: HomeResume? = null,
)

private val allTabs =
    listOf(
        Home to NavDestination("Home", PlayerIcons.Home),
        Library to NavDestination("Library", PlayerIcons.Library),
        Search to NavDestination("Search", PlayerIcons.Search),
        DownloadsPage to NavDestination("Downloads", PlayerIcons.Download),
        WatchlistPage to NavDestination("Watchlist", PlayerIcons.Bookmark),
        SettingsPage to NavDestination("Settings", PlayerIcons.Settings),
    )

class MainActivity : ComponentActivity() {
    /** The selected viewer's connection. Saved Home can render before this is ready. */
    private var connected by mutableStateOf<PlexServer?>(null)

    /**
     * Details a screen read for the Player it just pushed, kept out of the key so the key holds only ids.
     * The Player entry takes it once, and only for that same key and server, so another launch or viewer reads afresh.
     */
    private var handoff: Triple<PlexServer, Player, TitleDetails>? = null

    private fun play(
        player: Player,
        resolved: TitleDetails?,
    ): Player {
        val start = player.start
        val part =
            resolved?.versions?.firstNotNullOfOrNull { version ->
                version.parts.singleOrNull()?.takeIf { it.id == start?.partId }
            }
        val route =
            if (start != null && part != null) {
                player.copy(start = start.copy(rendition = part.rendition, guid = resolved.title.guid))
            } else {
                player
            }
        handoff = resolved?.let { Triple(server, route, it) }
        return route
    }

    private var watchIntent by mutableStateOf<Intent?>(null)
    private var playerPip: PlayerPictureInPicture? = null

    private val server: PlexServer get() = checkNotNull(connected) { "A route ran before sign-in connected" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Log.isLoggable("PlayerMonitor", Log.DEBUG)) {
            val original = window.callback
            window.callback =
                object : Window.Callback by original {
                    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                        val direction = event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
                        val back = event.keyCode == KeyEvent.KEYCODE_BACK
                        // Key event time and logcat's monotonic clock both exclude sleep.
                        if (direction && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            Log.d("PlayerMonitor", "dpad-down ${event.eventTime}")
                        } else if (back && event.action == KeyEvent.ACTION_UP) {
                            Log.d("PlayerMonitor", "back-up ${event.eventTime}")
                        }
                        return original.dispatchKeyEvent(event)
                    }
                }
        }
        watchIntent = intent
        val app = application as PlayerApplication
        app.artworkServer = null
        val session = app.session
        var freshLaunch = savedInstanceState == null
        setContent {
            var storageId by remember { mutableStateOf("") }
            var userName by remember { mutableStateOf("") }
            var askAtLaunch by remember { mutableStateOf(session.askAtLaunch) }
            val downloads = app.downloads(storageId)
            val settings by app.settings.values.collectAsState(Settings())
            val quality =
                remember(settings.quality, connected) {
                    val calls = connected?.calls
                    val screen = window.decorView.display
                    settings.quality.copy(target = { app.playbackTarget(screen, calls) })
                }
            val profile = settings.profile.resolve(rememberAttachedDisplay())
            val headset =
                remember {
                    packageManager.hasSystemFeature("android.software.xr.api.spatial") ||
                        packageManager.hasSystemFeature("android.software.xr.api.openxr")
                }
            val input = rememberInput()
            val pip =
                remember(input) {
                    if (input == Input.Touch &&
                        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                    ) {
                        PlayerPictureInPicture(this).also { playerPip = it }
                    } else {
                        null
                    }
                }
            if (input == Input.Touch && storageId.isNotEmpty()) AskForDownloadNotifications(downloads)
            val back = remember { mutableStateListOf<Any>(HomeSession(0)) }
            val openParty = {
                if (back.last() != PartyPage) back.add(PartyPage)
                Unit
            }
            val party = rememberParty(connected?.takeIf { settings.parties }, quality, openParty)
            val video =
                when (back.last()) {
                    is Player, is LocalPlayer, is ExtraPlayer -> true
                    PartyPage -> party?.watching == true
                    else -> false
                }
            if (input == Input.Touch && video && !(headset && back.last() == PartyPage)) {
                PlaybackSystemBars(window, immersive = !headset)
            }
            PlayerTheme(
                profile = profile,
                layout = settings.layout.resolve(profile),
                panelTheme = settings.theme,
                background = settings.background.takeUnless { headset },
                input = input,
                playbackActive = video,
            ) {
                val feedback = PlayerTheme.feedback
                var viewerSession by remember { mutableIntStateOf(0) }
                var switchServer by remember(viewerSession) { mutableStateOf<(() -> Unit)?>(null) }
                var cached by remember { mutableStateOf<HomeSnapshot?>(null) }
                val actions = remember(viewerSession) { HomeActions() }
                // A title whose Details opens on its version picker, after the player couldn't show one.
                var pickVersion by remember { mutableStateOf<String?>(null) }
                // A collection or playlist whose queued title just ended, so it plays the next one.
                var advance by remember { mutableStateOf<String?>(null) }
                val open: (Destination) -> Unit = {
                    when (it) {
                        is Destination.Details -> back.add(Details(it.titleId, it.season))
                        is Destination.Group -> back.add(Group(it.groupId))
                    }
                }
                LaunchedEffect(connected, watchIntent) {
                    val active = connected ?: return@LaunchedEffect
                    val link = watchIntent?.let(WatchLink::from) ?: return@LaunchedEffect
                    if (link.serverId == active.storageId && !link.opensPlayer) {
                        // Opened over whatever shows, like a card's selection, so the box gate times Details the same way.
                        Log.d("PlayerPerf", "open-details")
                        back.add(Details(link.titleId))
                    } else if (link.serverId == active.storageId) {
                        val resume =
                            try {
                                link.resolve(active, quality)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        val root = back.first()
                        back.clear()
                        back.add(root)
                        back.add(Details(link.titleId))
                        if (resume != null) {
                            val visit = SystemClock.elapsedRealtimeNanos()
                            back.add(
                                play(
                                    Player(
                                        resume.titleId,
                                        PlayerStart(resume.partId, resume.positionMs),
                                        launcherVisit = visit,
                                    ),
                                    resume.details,
                                ),
                            )
                        }
                    }
                    setIntent(Intent(Intent.ACTION_MAIN))
                    watchIntent = null
                }
                val homePreferences = rememberHomePreferences(cached?.storageId ?: storageId)
                val activeParty = party?.takeIf { it.active }
                val partyLabel = party?.label
                val catalogTabs =
                    remember(homePreferences.showWatchlist, partyLabel) {
                        buildList {
                            for (tab in allTabs) {
                                if (tab.first == WatchlistPage && !homePreferences.showWatchlist) continue
                                if (tab.first == SettingsPage && partyLabel != null) {
                                    add(PartyPage to NavDestination(partyLabel, PlayerIcons.Party))
                                }
                                add(tab)
                            }
                        }
                    }
                val catalogDestinations = remember(catalogTabs) { catalogTabs.map { it.second } }
                val selectCatalogTab: (Int) -> Unit = { index ->
                    val key = catalogTabs[index].first
                    if (connected == null) {
                        if (back.last() == DownloadsPage) {
                            if (key != DownloadsPage) back.removeAt(back.lastIndex)
                        } else if (key != Home) {
                            actions.whenConnected(connected) { back.add(key) }
                        }
                    } else if (key != back.last()) {
                        if (back.size > 1) back.removeAt(back.lastIndex)
                        if (key != Home) back.add(key)
                    }
                }
                NavDisplay(
                    backStack = back,
                    onBack = {
                        if (back.size > 1) {
                            feedback.play(Cue.Back)
                            back.removeAt(back.lastIndex)
                        } else {
                            finish()
                        }
                    },
                    entryDecorators =
                        listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(),
                        ),
                    entryProvider =
                        entryProvider {
                            entry<HomeSession> {
                                var arrival by remember { mutableStateOf<HomeArrival?>(null) }
                                if (connected == null) {
                                    OnboardingRoute(session, onConnect = { (active, name, welcome), choose ->
                                        arrival =
                                            welcome.takeIf { freshLaunch && watchIntent?.let(WatchLink::from) == null }
                                        freshLaunch = false
                                        switchServer = choose
                                        storageId = active.storageId
                                        userName = name
                                        app.artworkServer = active
                                        connected = active
                                        app.tvHome.connect(active)
                                        lifecycleScope.launch { syncBookmarks(applicationContext, active) }
                                        actions.finish(active)
                                        cached = null
                                    }, onDownloads = {
                                        storageId = it
                                        back.add(DownloadsPage)
                                    }, onCachedHome = { snapshot, offlineId ->
                                        cached = snapshot
                                        if (snapshot == null) actions.finish(offlineId = offlineId)
                                    }, show = cached == null)
                                }
                                if (connected != null || cached != null) {
                                    HomeRoute(
                                        connected,
                                        catalogDestinations,
                                        0,
                                        selectCatalogTab,
                                        arrival = arrival,
                                        preferences = homePreferences,
                                        onOpen = { destination ->
                                            actions.whenConnected(connected) {
                                                if (destination is Destination.Details) {
                                                    Log.d(
                                                        "PlayerPerf",
                                                        "open-details",
                                                    )
                                                }
                                                open(destination)
                                            }
                                        },
                                        onResume = { title ->
                                            actions.resume(connected, cached, title) { _, request ->
                                                Log.d("PlayerPerf", "resume-home")
                                                storageId = request.storageId
                                                if (activeParty != null) {
                                                    activeParty.play(request.titleId)
                                                    openParty()
                                                } else {
                                                    back.add(Player(request.titleId, home = request))
                                                }
                                            }
                                        },
                                        cached = cached,
                                        save = session::saveHome,
                                        onSwitchServer =
                                            switchServer?.let { choose ->
                                                {
                                                    choose()
                                                    switchServer = null
                                                    app.tvHome.connect(null)
                                                    app.artworkServer = null
                                                    connected = null
                                                    storageId = ""
                                                }
                                            },
                                    )
                                }
                            }
                            entry<Library> {
                                LibraryRoute(
                                    server,
                                    catalogDestinations,
                                    1,
                                    selectCatalogTab,
                                    onOpen = open,
                                    onWatchChange = ::setWatched,
                                )
                            }
                            entry<Search> {
                                SearchRoute(
                                    server,
                                    catalogDestinations,
                                    2,
                                    selectCatalogTab,
                                    onOpenTitle = { back.add(Details(it)) },
                                )
                            }
                            entry<WatchlistPage> {
                                WatchlistRoute(server, catalogDestinations, 4, selectCatalogTab, open)
                            }
                            entry<DownloadsPage> {
                                DownloadsRoute(
                                    downloads,
                                    catalogDestinations,
                                    3,
                                    selectCatalogTab,
                                    onPlay = { back.add(LocalPlayer(it)) },
                                )
                            }
                            entry<LocalPlayer> {
                                OpenDownload(
                                    downloads,
                                    it.downloadId,
                                    connected,
                                    { back.removeAt(back.lastIndex) },
                                    output = settings.playback,
                                    pip = pip,
                                    cues = settings.cues,
                                    // The next saved episode takes this one's place, so Back returns to Downloads.
                                    onNext = { id -> back[back.lastIndex] = LocalPlayer(id) },
                                )
                            }
                            entry<Details> { route ->
                                DetailsRoute(
                                    server,
                                    route.titleId,
                                    downloads,
                                    { id, part, ms, resolved ->
                                        Log.d("PlayerPerf", "play")
                                        // A version choice during a Home resume shouldn't add a Back stop.
                                        if (route.resumeFromHome) back.removeAt(back.lastIndex)
                                        if (activeParty != null) {
                                            activeParty.play(id, part, resolved)
                                            openParty()
                                        } else {
                                            back.add(play(Player(id, PlayerStart(part, ms)), resolved))
                                        }
                                    },
                                    onOpenTitle = { back.add(Details(it)) },
                                    onOpenPerson = { credit, title -> back.add(Person(credit, title)) },
                                    onWatchChange = ::setWatched,
                                    quality = quality,
                                    downloadQuality = settings.downloadQuality,
                                    pickVersion = pickVersion == route.titleId,
                                    onPickVersion = { pickVersion = null },
                                    season = route.season,
                                    partyStatus =
                                        if (activeParty !=
                                            null
                                        ) {
                                            { activeParty.TitleStatus() }
                                        } else {
                                            null
                                        },
                                    onPlayExtra = { back.add(ExtraPlayer(it)) },
                                )
                            }
                            entry<ExtraPlayer> { route ->
                                OpenExtra(
                                    server,
                                    route.extraId,
                                    { back.removeAt(back.lastIndex) },
                                    output = settings.playback,
                                )
                            }
                            entry<Person> { route ->
                                PersonRoute(server, route.credit, route.title, onBack = { back.remove(route) }) {
                                    back.add(Details(it))
                                }
                            }
                            entry<Group> { route ->
                                CollectionRoute(
                                    server,
                                    route.groupId,
                                    quality,
                                    onOpen = open,
                                    onPlay = {
                                        id,
                                        part,
                                        ms,
                                        details,
                                        ->
                                        back.add(play(Player(id, PlayerStart(part, ms), queued = true), details))
                                    },
                                    advance = advance == route.groupId,
                                    onAdvance = { advance = null },
                                    onPartyPlay =
                                        activeParty?.let { model ->
                                            { details, part, rest ->
                                                model.play(details.title.id, part, details, rest)
                                                openParty()
                                            }
                                        },
                                )
                            }
                            entry<Player> { route ->
                                val resolved =
                                    remember(route) {
                                        handoff
                                            ?.takeIf { (from, player) -> from === connected && player == route }
                                            ?.third
                                            .also { handoff = null }
                                    }
                                OpenPlayer(
                                    connected,
                                    route.titleId,
                                    route.start,
                                    downloads,
                                    { back.removeAt(back.lastIndex) },
                                    home = route.home,
                                    onNextDownload = { id -> back[back.lastIndex] = LocalPlayer(id) },
                                    output = settings.playback,
                                    pip = pip,
                                    onOtherVersion = {
                                        back.removeAt(back.lastIndex)
                                        // An episode played from its show's Details picks among its own versions.
                                        if ((back.last() as? Details)?.titleId !=
                                            route.titleId
                                        ) {
                                            back.add(Details(route.titleId, resumeFromHome = route.start == null))
                                        }
                                        pickVersion = route.titleId
                                    },
                                    quality = quality,
                                    cues = settings.cues,
                                    resolved = resolved,
                                    // The next episode takes this one's place, so Back still returns to where play began.
                                    // A collection or playlist plays its own next title instead.
                                    onNext =
                                        if (route.queued) {
                                            null
                                        } else {
                                            { id, part, ms, details ->
                                                back[back.lastIndex] = play(Player(id, PlayerStart(part, ms)), details)
                                            }
                                        },
                                    onEnd = {
                                        back.removeAt(back.lastIndex)
                                        if (route.queued) advance = (back.last() as? Group)?.groupId
                                    },
                                )
                            }
                            entry<PartyPage> {
                                if (party != null) {
                                    PartyRoute(party, settings.playback) {
                                        if (back.last() == PartyPage) back.removeAt(back.lastIndex)
                                    }
                                }
                            }
                            entry<SettingsPage> {
                                val app = application as PlayerApplication
                                SettingsRoute(
                                    app.settings,
                                    catalogDestinations,
                                    catalogDestinations.lastIndex,
                                    selectCatalogTab,
                                    serverId = storageId,
                                    userName = userName,
                                    askAtLaunch = askAtLaunch,
                                    onAskAtLaunch = {
                                        askAtLaunch = !askAtLaunch
                                        session.askAtLaunch = askAtLaunch
                                    },
                                    onSwitchUser = {
                                        session.switchUser()
                                        app.tvHome.connect(null)
                                        app.artworkServer = null
                                        connected = null
                                        storageId = ""
                                        userName = ""
                                        watchIntent = null
                                        pickVersion = null
                                        advance = null
                                        cached = null
                                        actions.finish()
                                        viewerSession++
                                        back.clear()
                                        back.add(HomeSession(viewerSession))
                                    },
                                    onDownloadNetworkChange = { app.downloads(storageId).updateNetworkPolicy() },
                                    homeSettings = { HomeSettings(homePreferences) },
                                    onParty = { if (back.last() == SettingsPage) back.add(PartyPage) },
                                )
                            }
                        },
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        playerPip?.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerPip?.onModeChanged(isInPictureInPictureMode)
    }

    override fun onPictureInPictureUiStateChanged(pipState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        if (Build.VERSION.SDK_INT >= 35 && pipState.isTransitioningToPip) playerPip?.onEntering()
    }

    private suspend fun setWatched(
        title: Title,
        watched: Boolean,
    ) {
        val active = server
        withContext(Dispatchers.IO) {
            PlaybackProgress(applicationContext, active.storageId).changeWatched { active.setWatched(title, watched) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        watchIntent = intent
    }

    override fun onResume() {
        super.onResume()
        (application as PlayerApplication).tvHome.refresh()
    }
}

/**
 * Asks once, when a phone queues its first download, to show transfer notifications. Without it Android 13
 * and newer still run the job but hide its progress. A TV never asks.
 */
@Composable
private fun AskForDownloadNotifications(downloads: Downloads) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(asked, downloads) {
        if (asked) return@LaunchedEffect
        downloads.all.first { list ->
            list.any { it.state == DownloadState.Queued || it.state is DownloadState.Downloading }
        }
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        asked = true
    }
}
