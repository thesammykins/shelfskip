package com.sammykins.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.BundleCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.LocalTitleMenu
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.core.designsystem.TitleHold
import com.sammykins.player.core.designsystem.rememberAttachedDisplay
import com.sammykins.player.core.designsystem.rememberHeadset
import com.sammykins.player.core.designsystem.rememberInput
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.tvhome.LauncherSource
import com.sammykins.player.core.tvhome.WatchLink
import com.sammykins.player.feature.collection.CollectionRoute
import com.sammykins.player.feature.collection.GroupDownloads
import com.sammykins.player.feature.collection.JellyfinCollection
import com.sammykins.player.feature.collection.NextInQueue
import com.sammykins.player.feature.details.DetailsRoute
import com.sammykins.player.feature.details.JellyfinDetails
import com.sammykins.player.feature.details.upNext
import com.sammykins.player.feature.downloads.DownloadsRoute
import com.sammykins.player.feature.home.HomeLive
import com.sammykins.player.feature.home.HomePreferences
import com.sammykins.player.feature.home.HomeRoute
import com.sammykins.player.feature.home.HomeSettings
import com.sammykins.player.feature.home.JellyfinHome
import com.sammykins.player.feature.home.JellyfinShelf
import com.sammykins.player.feature.home.ShelfRoute
import com.sammykins.player.feature.home.WatchlistRoute
import com.sammykins.player.feature.home.from
import com.sammykins.player.feature.home.rememberHomePreferences
import com.sammykins.player.feature.library.EditLibraryPairs
import com.sammykins.player.feature.library.JellyfinLibrary
import com.sammykins.player.feature.library.LibraryPairStore
import com.sammykins.player.feature.library.LibraryPairs
import com.sammykins.player.feature.library.LibraryPairsSection
import com.sammykins.player.feature.library.LibraryPicker
import com.sammykins.player.feature.library.LibraryPins
import com.sammykins.player.feature.library.LibraryRoute
import com.sammykins.player.feature.library.PairedShelf
import com.sammykins.player.feature.library.PairedVersionsDialog
import com.sammykins.player.feature.library.PreferredCopy
import com.sammykins.player.feature.library.openLibraryOn
import com.sammykins.player.feature.livetv.LiveTvFrame
import com.sammykins.player.feature.livetv.LiveTvRoute
import com.sammykins.player.feature.onboarding.OnboardingRoute
import com.sammykins.player.feature.onboarding.rememberProfiles
import com.sammykins.player.feature.person.PersonRoute
import com.sammykins.player.feature.person.SearchGroupRoute
import com.sammykins.player.feature.player.LastInput
import com.sammykins.player.feature.player.PartyRoute
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.feature.player.SyncPlayModel
import com.sammykins.player.feature.player.SyncPlayRoute
import com.sammykins.player.feature.player.TitleStatus
import com.sammykins.player.feature.player.bookmarkRetries
import com.sammykins.player.feature.player.jellyfinBookmarksSynced
import com.sammykins.player.feature.player.rememberParty
import com.sammykins.player.feature.player.syncBookmarks
import com.sammykins.player.feature.search.SearchRoute
import com.sammykins.player.feature.settings.Settings
import com.sammykins.player.feature.settings.SettingsRoute
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinChannelId
import com.sammykins.player.jellyfin.SyncPlayState
import com.sammykins.player.jellyfin.liveChannels
import com.sammykins.player.jellyfin.programmes
import com.sammykins.player.jellyfin.setWatched
import com.sammykins.player.jellyfin.upNext
import com.sammykins.player.jellyfin.watchSeasons
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.Credit
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.PairedCopy
import com.sammykins.player.model.PairedProvider
import com.sammykins.player.model.QueueStart
import com.sammykins.player.model.SearchGroup
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.model.start
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.playbackTarget
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexChannelId
import com.sammykins.player.plex.PlexScope
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.plex.PlexSignInRequired
import com.sammykins.player.shared.HomeActions
import com.sammykins.player.shared.JellyfinSaves
import com.sammykins.player.shared.PlaybackSystemBars
import com.sammykins.player.shared.PlexSaves
import com.sammykins.player.shared.SaveLibraries
import com.sammykins.player.shared.SaveLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Back stack keys. A feature adds its key here and one `entry` below; see AGENTS.md. */
private data object Home

private data class HomeSession(
    val generation: Int,
    val profile: String? = null,
)

/** A new visit each time, so a library picked on the menu replaces the one on screen. */
private class Library(
    /** The library picked on the menu. */
    val section: String? = null,
)

/** The guide, or a [channel] chosen on Home. */
private data class LiveTvPage(
    val channel: LiveChannel<*>? = null,
)

private data object Search

private data object DownloadsPage

private data object WatchlistPage

private data class ShelfPage(
    val id: String,
    val name: String,
    val order: String?,
) {
    constructor(hub: Hub) : this(hub.id, hub.name, hub.order)
}

private data object SettingsPage

private class PairedJellyfinDetails(
    val owner: String,
    val destination: Destination.Details,
)

private class PairedPlexDetails(
    val owner: String,
    val destination: Destination.Details,
)

private data object PartyPage

private data object SyncPlayPage

private data object ProfilesPage

// A person can lead back to the same title. Give each visit its own focus and scroll state.
private class Details(
    val titleId: String,
    val season: Int? = null,
    val resumeFromHome: Boolean = false,
    val sourceId: String? = null,
    /** The card that opened this page, for its artwork while the details load. */
    val preview: Title? = null,
    /** The episode whose series link opened this show. */
    val episode: String? = null,
)

private class Person(
    val credit: Credit,
    val title: String,
    val sourceId: String,
)

/** A person or genre opened from Search. */
private class Found(
    val group: SearchGroup,
    val sourceId: String,
)

/** A collection or video playlist. */
private data class Group(
    val groupId: String,
    val sourceId: String,
)

private val LiveChannel<*>.plex get() = id as PlexChannelId

private val allTabs: List<Pair<Any, NavDestination>> =
    listOf(
        Home to NavDestination("Home", PlayerIcons.Home),
        Library() to NavDestination("Library", PlayerIcons.Library),
        Search to NavDestination("Search", PlayerIcons.Search),
        DownloadsPage to NavDestination("Downloads", PlayerIcons.Download),
        WatchlistPage to NavDestination("Watchlist", PlayerIcons.Bookmark),
        ProfilesPage to NavDestination("Profiles", PlayerIcons.Account),
        SettingsPage to NavDestination("Settings", PlayerIcons.Settings),
    )

/** Live TV sits after Search, and only for a viewer with channels. */
private fun MutableList<Pair<Any, NavDestination>>.addLiveTv(preferences: HomePreferences) =
    add(
        LiveTvPage() to
            NavDestination(
                "Live TV",
                PlayerIcons.LiveTv,
                pinned = preferences.liveTvPinned,
                onPin = preferences::toggleLiveTvPin,
            ),
    )

/**
 * The viewer's libraries, without those of the Plex servers in [off]. The menu shows them between Home and Library,
 * wherever they are in this list. [owner] is the Plex server they were pinned under.
 */
private fun MutableList<Pair<Any, NavDestination>>.addLibraries(
    preferences: HomePreferences,
    owner: String? = null,
    off: List<String> = emptyList(),
) = preferences.libraries
    .filter { it.id.substringBefore(':') !in off }
    .forEachIndexed { index, library ->
        val id = if (owner == null) library.id else library.from(owner).id
        val up = ButtonAction("Move up", { preferences.moveUp(library) }, PlayerIcons.Up)
        val remove = ButtonAction("Remove from menu", { preferences.toggleOnMenu(library) }, PlayerIcons.Pin)
        val icon =
            when (library.kind) {
                SectionKind.Movies, SectionKind.Other -> PlayerIcons.Movies
                SectionKind.Shows -> PlayerIcons.Shows
                SectionKind.Collections -> PlayerIcons.Versions
                SectionKind.Playlists -> PlayerIcons.List
            }
        val actions = listOfNotNull(up.takeIf { index > 0 }, remove)
        add(Library(id) to NavDestination(library.name, icon, library = id, actions = actions))
    }

private fun HomePreferences.pins() = LibraryPins(::isOnHome, ::toggleOnHome, ::isOnMenu, ::toggleOnMenu)

/** Pins for a Library that shows [server] alone, or several servers, whose sections already name theirs. */
private fun HomePreferences.pins(server: String) =
    LibraryPins(
        { isOnHome(saved(it, server)) },
        { toggleOnHome(saved(it, server)) },
        { isOnMenu(saved(it, server)) },
        { toggleOnMenu(saved(it, server)) },
    )

/** Whether [tab] is already on screen. A library on the menu always opens again, on its first title. */
private fun shows(
    page: Any,
    tab: Any,
) = if (tab is Library) tab.section == null && page is Library && page.section == null else page == tab

private fun List<Pair<Any, NavDestination>>.indexOfTab(key: Any) = indexOfFirst { it.first == key }

/** The page whose title just ended, or whose viewer picked another from the queue. */
private class Advance(
    val page: Any,
    titleId: String?,
) {
    val next = NextInQueue(titleId)
}

private class LaunchedPlayer(
    val id: Long,
    val page: Any,
    val paired: Boolean,
)

private const val WATCH_INTENT = "watchIntent"

class MainActivity : ComponentActivity() {
    private var watchIntent by mutableStateOf<Intent?>(null)

    override fun onUserInteraction() {
        super.onUserInteraction()
        LastInput.note()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        retryBookmarksWhileVisible()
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
        // After Android ends the process, Recents hands back the link that started it, already used or not.
        watchIntent =
            if (savedInstanceState == null) {
                intent
            } else {
                BundleCompat.getParcelable(savedInstanceState, WATCH_INTENT, Intent::class.java)
            }
        val app = application as PlayerApplication
        // A rebuilt screen keeps its connection, and with it the artwork.
        if (savedInstanceState == null) app.artworkServer = null
        val session = app.session
        lifecycleScope.launch(Dispatchers.IO) { session.preloadHome() }
        var freshLaunch = savedInstanceState == null
        val opened = SystemClock.elapsedRealtime()
        setContent {
            val profiles = rememberProfiles(session)
            val jellyfin = profiles.active
            // Android rebuilds this activity for a text size, night mode or display change. Retain where the viewer
            // was. The profile generation stops another viewer's screen or server coming back.
            var applied by retain { mutableIntStateOf(profiles.generation) }
            // The selected viewer's connection. Saved Home can render before this is ready.
            var connected by retain { mutableStateOf<PlexServer?>(null) }
            // When this viewer was picked, or the app opened on them. What a server refuses waits for the next one.
            var picked by retain { mutableLongStateOf(opened) }

            fun server() = checkNotNull(connected) { "A route ran before sign-in connected" }
            if (applied != profiles.generation) {
                LaunchedEffect(profiles.generation) {
                    app.playback = null
                    app.tvHome.connect(null)
                    app.artworkServer = null
                    app.jellyfinArtwork = null
                    connected = null
                    picked = SystemClock.elapsedRealtime()
                    watchIntent = null
                    setIntent(Intent(Intent.ACTION_MAIN))
                    applied = profiles.generation
                }
                return@setContent
            }
            var storageId by retain(applied) { mutableStateOf("") }
            var userName by retain(applied) { mutableStateOf("") }
            var askAtLaunch by remember { mutableStateOf(session.askAtLaunch) }
            val downloads = app.downloads(jellyfin?.storageId ?: storageId)
            val currentSettings = app.settings.values.collectAsState(Settings())
            val settings by currentSettings
            val screen = window.decorView.display
            val autoQuality = settings.conversion.autoQuality == ConversionPermission.On
            val quality =
                remember(settings.quality, autoQuality, connected, jellyfin, screen, LocalConfiguration.current) {
                    val calls = if (autoQuality) jellyfin?.calls ?: connected?.calls else null
                    settings.quality.copy(target = { app.playbackTarget(screen, calls) })
                }
            val profile = settings.profile.resolve(rememberAttachedDisplay())
            val headset = rememberHeadset()
            val input = rememberInput()
            val separatePlayer =
                remember(input) {
                    input == Input.Touch &&
                        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                }
            if (input == Input.Touch &&
                (jellyfin != null || storageId.isNotEmpty())
            ) {
                AskForDownloadNotifications(downloads)
            }
            val back = retain(applied, jellyfin) { mutableStateListOf<Any>(HomeSession(applied, jellyfin?.storageId)) }
            val jellyfinGroup =
                jellyfin?.let { server ->
                    viewModel<SyncPlayModel>(key = "syncplay:$applied:${server.storageId}") { SyncPlayModel(server) }
                }
            androidx.compose.runtime.DisposableEffect(jellyfinGroup) {
                onDispose { if (!isChangingConfigurations) jellyfinGroup?.leave() }
            }
            var choosingLibrary by remember(back) { mutableStateOf(false) }
            val openLibrary = {
                choosingLibrary = false
                back.removeRange(1, back.size)
                back.add(Library())
                Unit
            }
            val openParty = {
                if (back.last() != PartyPage) back.add(PartyPage)
                Unit
            }
            val party = rememberParty(connected?.takeIf { settings.parties }, quality, openParty)
            var watchingLive by remember(back) { mutableStateOf(false) }
            val video =
                when (back.last()) {
                    is Video -> true
                    is LiveTvPage -> watchingLive
                    PartyPage -> party?.watching == true
                    else -> false
                }
            if (separatePlayer && video && back.last() == PartyPage) {
                LaunchedEffect(Unit) { app.playback = null }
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
                backButton = headset,
            ) {
                profiles.Overlay(userName)
                if (!profiles.showCatalog) return@PlayerTheme
                val feedback = PlayerTheme.feedback
                var viewerSession by retain(applied) { mutableIntStateOf(applied) }
                val handoff = retain(applied, viewerSession) { PlayerHandoff() }

                // Until the servers answer, a pinned Live TV holds its place on the bar.
                fun showsLiveTv(
                    channels: List<LiveChannel<*>>?,
                    preferences: HomePreferences,
                ) = channels?.isNotEmpty() ?: preferences.liveTvPinned || back.any { it is LiveTvPage }

                fun qualityFor(source: PlexServer?) =
                    if (source == null || !autoQuality ||
                        source === connected
                    ) {
                        quality
                    } else {
                        quality.copy(target = { app.playbackTarget(screen, source.calls) })
                    }

                fun shuffleShow(
                    read: () -> List<Title>,
                    play: suspend (List<Title>) -> Unit,
                ) {
                    lifecycleScope.launch {
                        try {
                            play(withContext(Dispatchers.IO) { read() }.shuffledEpisodes())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(this@MainActivity, "Couldn’t shuffle this show", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                fun openVideo(
                    route: Video,
                    source: PlexServer? = null,
                    storage: String? = source?.storageId,
                    jellyfinSource: Jellyfin? = jellyfin,
                    launch: (Intent, Long) -> Unit,
                ) {
                    if (!separatePlayer) {
                        back.add(route)
                        return
                    }
                    // Resume from Home can set storageId and start playback before recomposition.
                    val files = app.downloads(jellyfinSource?.storageId ?: storage ?: storageId)
                    val selectedQuality =
                        if (jellyfinSource != null && jellyfinSource !== jellyfin && autoQuality) {
                            quality.copy(target = { app.playbackTarget(screen, jellyfinSource.calls) })
                        } else {
                            qualityFor(source)
                        }
                    val request =
                        TouchPlayback(route, source, jellyfinSource, files, settings, selectedQuality, headset, handoff)
                    app.playback = request
                    launch(
                        Intent(this@MainActivity, PlaybackActivity::class.java).putExtra("playback", request.id),
                        request.id,
                    )
                }
                if (jellyfin != null) {
                    val syncPlay = checkNotNull(jellyfinGroup)
                    androidx.compose.runtime.DisposableEffect(jellyfin) {
                        app.jellyfinArtwork = jellyfin
                        PlaybackProgress.reconnect(jellyfin.storageId, picked)
                        bookmarkRetries.tryEmit(Unit)
                        onDispose { app.jellyfinArtwork = null }
                    }
                    val pairingStore = remember { LibraryPairStore(applicationContext) }
                    var pairing by retain(
                        applied,
                        jellyfin.storageId,
                    ) { mutableStateOf(pairingStore.read(jellyfin.storageId)) }
                    var linkedPlex by retain(applied, jellyfin.storageId) { mutableStateOf<PlexServer?>(null) }
                    var editPairing by remember(jellyfin) { mutableStateOf(false) }
                    var opened by retain(applied, jellyfin.storageId) { mutableStateOf(emptyList<PairedCopy>()) }
                    var openedPreferred by retain(applied, jellyfin.storageId) { mutableStateOf(PreferredCopy.Best) }
                    var showVersions by remember(jellyfin) { mutableStateOf(false) }
                    var plexRetries by remember(jellyfin) { mutableIntStateOf(0) }
                    val plexDirectory = session.directory
                    val plexListing = plexDirectory?.listing?.collectAsState()?.value
                    val pairedPlex =
                        pairing?.plex?.let(PlexScope::read)?.let { scope ->
                            plexDirectory?.server(scope)?.takeIf { plexListing?.names?.containsKey(scope) == true }
                        }
                    val editingPlex = if (pairing != null) pairedPlex else linkedPlex
                    DisposableEffect(pairedPlex) {
                        // The image loader only asks Plex while a Plex server is named here.
                        app.artworkServer = pairedPlex
                        onDispose { app.artworkServer = null }
                    }
                    // Only the preferred server connects by itself. Find the paired one, and retry after an outage.
                    val onLibrary = back.lastOrNull() is Library
                    LaunchedEffect(plexDirectory, linkedPlex, showVersions, editPairing, onLibrary, plexRetries) {
                        if (pairing != null) plexDirectory?.discover()?.collect()
                    }
                    val showPlexSignIn = editPairing && pairing == null && linkedPlex == null
                    if (showPlexSignIn || (pairing != null && linkedPlex == null)) {
                        BackHandler(showPlexSignIn) { editPairing = false }
                        OnboardingRoute(
                            session,
                            { connection, _ -> linkedPlex = connection.server },
                            {},
                            show = showPlexSignIn,
                            modelKey = "paired-plex:${jellyfin.storageId}:$applied",
                        )
                        if (showPlexSignIn) return@PlayerTheme
                    }

                    fun savePairs(value: LibraryPairs?) {
                        pairingStore.write(jellyfin.storageId, value)
                        pairing = value
                        if (value == null) opened = emptyList()
                    }
                    if (editPairing && (editingPlex != null || pairing != null)) {
                        EditLibraryPairs(editingPlex, jellyfin, pairing, { editPairing = false }, save = ::savePairs)
                    }
                    val homePreferences = rememberHomePreferences(jellyfin.storageId)
                    val liveChannels = rememberLiveChannels(listOf(jellyfin), video, Jellyfin::liveChannels)
                    val liveTv = showsLiveTv(liveChannels, homePreferences)
                    val tabs =
                        remember(
                            liveTv,
                            homePreferences,
                            homePreferences.liveTvPinned,
                            homePreferences.libraries,
                            pairing != null,
                        ) {
                            buildList {
                                for (tab in allTabs) {
                                    if (tab.first == WatchlistPage) continue
                                    if (tab.first == DownloadsPage) addLibraries(homePreferences)
                                    if (tab.first == DownloadsPage && liveTv) addLiveTv(homePreferences)
                                    if (tab.first ==
                                        ProfilesPage
                                    ) {
                                        add(SyncPlayPage to NavDestination("Jellyfin SyncPlay", PlayerIcons.Party))
                                    }
                                    add(tab)
                                }
                            }
                        }
                    val destinations = remember(tabs) { tabs.map { it.second } }
                    app.SaveLibrary(jellyfin)
                    val select: (Int) -> Unit = { index ->
                        val tab = tabs[index].first
                        if (tab == ProfilesPage) {
                            profiles.open()
                        } else if (!shows(back.last(), tab)) {
                            if (back.size > 1) back.removeAt(back.lastIndex)
                            if (tab is Library) {
                                tab.section?.let { openLibraryOn(jellyfin, it) }
                                back.add(Library(tab.section))
                            } else if (tab != Home) {
                                back.add(tab)
                            }
                        }
                    }
                    val details: (String) -> Unit = { back.add(Details(it)) }
                    val preview: (Title) -> Unit = { back.add(Details(it.id, preview = it)) }
                    val open: (Destination) -> Unit = {
                        when (it) {
                            is Destination.Details -> {
                                back.add(Details(it.titleId, it.season, preview = it.preview, episode = it.episode))
                            }

                            is Destination.Group -> {
                                back.add(Group(it.groupId, jellyfin.storageId))
                            }
                        }
                    }
                    // A Jellyfin episode's backdrop is its own, so the series page waits for the real one.
                    val openSeries: (Destination.Details) -> Unit = {
                        open(it.copy(preview = it.preview?.copy(backdrop = null)))
                    }
                    var advance by retain(applied, jellyfin) { mutableStateOf<Advance?>(null) }
                    // Unlike a popped navigation entry, the catalogue underneath PiP stays composed.
                    var playbackRevision by remember(jellyfin) { mutableIntStateOf(0) }
                    LaunchedEffect(jellyfin) {
                        jellyfinBookmarksSynced.collect { viewer ->
                            if (viewer == jellyfin.storageId) playbackRevision++
                        }
                    }

                    suspend fun mark(
                        title: Title,
                        watched: Boolean,
                    ) {
                        try {
                            withContext(Dispatchers.IO) {
                                val progress = PlaybackProgress(applicationContext, jellyfin.storageId)
                                jellyfin.setWatched(title, watched, progress::changeWatched)
                            }
                        } finally {
                            // Earlier files may have succeeded even when the last one failed.
                            playbackRevision++
                        }
                    }

                    fun otherVersion(id: String) {
                        if ((back.last() as? Details)?.titleId != id) details(id)
                    }
                    var launched by retain(applied, jellyfin) { mutableStateOf<LaunchedPlayer?>(null) }
                    val playback =
                        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                            playbackRevision++
                            val data = result.data ?: return@rememberLauncherForActivityResult
                            val source = launched ?: return@rememberLauncherForActivityResult
                            if (source.id == data.getLongExtra("playback", -1) && source.page === back.last()) {
                                val title = data.getStringExtra("title")
                                if (source.paired) {
                                    if (title != null && pairing != null) showVersions = true
                                } else if (title != null) {
                                    otherVersion(title)
                                } else {
                                    advance = Advance(source.page, data.getStringExtra("next"))
                                }
                            }
                        }

                    fun playVideo(
                        route: Video,
                        plex: PlexServer? = null,
                    ) {
                        if (route is JellyfinVideo && !route.findSubtitles) {
                            when (syncPlay.state.value) {
                                is SyncPlayState.InGroup -> {
                                    syncPlay.queue(listOf(route.id) + route.queue.orEmpty().map { it.id }, route.offset)
                                    return
                                }

                                is SyncPlayState.Waiting -> {
                                    return
                                }

                                else -> {}
                            }
                        }
                        openVideo(route, plex, jellyfinSource = jellyfin.takeIf { plex == null }) { intent, id ->
                            launched = LaunchedPlayer(id, back.last(), paired = plex != null)
                            playback.launch(intent)
                        }
                    }
                    val syncState by syncPlay.state.collectAsState()
                    LaunchedEffect(syncState) {
                        if (syncState is SyncPlayState.Waiting) return@LaunchedEffect
                        val member = syncState as? SyncPlayState.InGroup
                        val item = member?.item
                        val playing = back.last() as? JellyfinVideo
                        val grouped = playing?.groupEntryId != null
                        if (item == null) {
                            if (grouped) back.removeAt(back.lastIndex)
                        } else if (playing?.groupEntryId != item.entryId) {
                            val groupVideo =
                                JellyfinVideo(
                                    item.itemId,
                                    null,
                                    member.timeline?.positionMs ?: 0L,
                                    groupEntryId = item.entryId,
                                )
                            if (grouped) back[back.lastIndex] = groupVideo else back.add(groupVideo)
                        }
                    }
                    LaunchedEffect(syncPlay.failed) {
                        if (syncPlay.failed && back.last() != SyncPlayPage) {
                            Toast.makeText(this@MainActivity, "Couldn’t update SyncPlay", Toast.LENGTH_SHORT).show()
                        }
                    }
                    val play: (String, String?, Long) -> Unit = { id, part, offset ->
                        playVideo(JellyfinVideo(id, part, offset))
                    }

                    fun showCopy(copy: PairedCopy) {
                        val destination = Destination.Details(copy.title.id, preview = copy.title)
                        if (copy.provider == PairedProvider.Jellyfin) {
                            open(destination)
                        } else {
                            pairedPlex?.let { back.add(PairedPlexDetails(it.storageId, destination)) }
                        }
                    }
                    val pairedShelf =
                        pairing?.let {
                            PairedShelf(
                                it,
                                pairedPlex,
                                jellyfin,
                                PairedProvider.Jellyfin,
                                { plexRetries++ },
                            ) { copies, preferred ->
                                opened = copies
                                openedPreferred = preferred
                                showCopy(copies.first())
                            }
                        }

                    fun versionsOf(
                        provider: PairedProvider,
                        titleId: String,
                    ) = ButtonAction("Versions", { showVersions = true }, PlayerIcons.Versions).takeIf {
                        opened.size > 1 && opened.any { it.provider == provider && it.title.id == titleId }
                    }
                    if (showVersions && opened.isNotEmpty()) {
                        PairedVersionsDialog(
                            opened,
                            openedPreferred,
                            pairedPlex,
                            jellyfin,
                            quality,
                            { showVersions = false },
                            { copy ->
                                showVersions = false
                                if (back.size > 1) back.removeAt(back.lastIndex)
                                showCopy(copy)
                            },
                        ) { provider, title, part, ms ->
                            showVersions = false
                            val id = part.titleId ?: title.id
                            if (provider == PairedProvider.Jellyfin) {
                                play(id, part.id, ms)
                            } else {
                                pairedPlex?.let { playVideo(Player(id, PlayerStart(part.id, ms)), it) }
                            }
                        }
                    }
                    val group = syncState as? SyncPlayState.InGroup
                    val groupNotice =
                        group?.let {
                            ButtonAction(
                                "${it.group.name} · pick something to watch",
                                { select(tabs.indexOfTab(SyncPlayPage)) },
                                PlayerIcons.Party,
                            )
                        }
                    LaunchedEffect(jellyfin) {
                        val watched = jellyfinBookmarksSynced.filter { it == jellyfin.storageId }
                        val removed = snapshotFlow { homePreferences.removed }
                        app.tvHome.connect(LauncherSource(jellyfin, merge(watched, removed), homePreferences::keeps))
                    }
                    LaunchedEffect(jellyfin, watchIntent) {
                        val link = watchIntent?.let(WatchLink::from) ?: return@LaunchedEffect
                        if (link.serverId == jellyfin.storageId) {
                            val resume =
                                try {
                                    withContext(Dispatchers.IO) { jellyfin.details(link.titleId) }.title.takeIf {
                                        link.opensPlayer && it.offsetMs in 1 until it.durationMs
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                            val root = back.first()
                            back.clear()
                            back.add(root)
                            details(link.titleId)
                            if (resume != null) play(link.titleId, null, resume.offsetMs)
                        }
                        setIntent(Intent(Intent.ACTION_MAIN))
                        watchIntent = null
                    }
                    var queue by retain(applied, jellyfin) { mutableStateOf<PlayQueue<QueueStart>?>(null) }

                    suspend fun playNext(pick: String? = null): Boolean {
                        val titles = queue ?: return false
                        val page = back.last()
                        val start = titles.next(pick) ?: return false
                        val route = JellyfinVideo(start.titleId, start.partId, start.startMs, queue = titles.rest)
                        if (back.last() === page) playVideo(route)
                        return true
                    }
                    LaunchedEffect(advance) {
                        val ended = advance?.takeIf { it.page !is Group } ?: return@LaunchedEffect
                        playNext(ended.next.titleId)
                        advance = null
                    }

                    suspend fun playTitles(
                        titles: List<Title>,
                        shuffle: Boolean,
                        unwatched: Boolean = false,
                    ) {
                        queue =
                            PlayQueue(titles) { title ->
                                val item =
                                    if (title.kind is TitleKind.Show) {
                                        jellyfin.episodes(title.id).shuffledEpisodes(unwatched).firstOrNull()
                                    } else {
                                        title
                                    }
                                item?.let { quality.start(it, jellyfin.details(it.id), resume = !shuffle) }
                            }
                        check(playNext())
                    }
                    if (choosingLibrary) LibraryPicker(jellyfin, { choosingLibrary = false }, openLibrary)
                    var held by remember(jellyfin) { mutableStateOf<HeldTitle?>(null) }
                    TitleMenu(held) { held = null }
                    val titleServer =
                        TitleServer(
                            { if (it is Destination.Details && it.episode != null) openSeries(it) else open(it) },
                            { title, offset -> play(title.id, null, offset) },
                            { show -> jellyfin.episodes(show.id).upNext() },
                            { show -> shuffleShow({ jellyfin.episodes(show.id) }) { playTitles(it, true) } },
                            ::mark,
                            jellyfin::watchSeasons,
                            downloads,
                            remember(jellyfin) { JellyfinSaves(jellyfin) },
                            quality,
                            settings.downloadQuality,
                        )
                    val menu = rememberMenu { held = HeldTitle(it, titleServer) }
                    CompositionLocalProvider(LocalTitleMenu provides menu) {
                        NavDisplay(
                            backStack = back,
                            onBack = {
                                if (back.size > 1) {
                                    feedback.play(Cue.Back)
                                    if ((back.last() as? JellyfinVideo)?.groupEntryId != null) {
                                        syncPlay.stop()
                                    } else {
                                        back.removeAt(back.lastIndex)
                                    }
                                } else {
                                    finish()
                                }
                            },
                            entryDecorators = entryDecorators(),
                            entryProvider =
                                entryProvider {
                                    entry<HomeSession> {
                                        JellyfinHome(
                                            jellyfin,
                                            destinations,
                                            select,
                                            preview,
                                            homePreferences,
                                            playbackRevision,
                                            { back.add(ShelfPage(it)) },
                                            openSeries,
                                            remember { profiles.takeArrival() },
                                            HomeLive(
                                                liveChannels.orEmpty(),
                                                { channel, day ->
                                                    jellyfin.programmes(channel.id as JellyfinChannelId, day)
                                                },
                                            ) { back.add(LiveTvPage(it)) },
                                        ) {
                                            play(it.id, null, it.offsetMs)
                                        }
                                    }
                                    entry<ShelfPage> { route ->
                                        JellyfinShelf(
                                            jellyfin,
                                            Hub(route.id, route.name, emptyList(), route.order),
                                            destinations,
                                            select,
                                            open,
                                            playbackRevision,
                                            homePreferences,
                                        )
                                    }
                                    entry<Library> { route ->
                                        JellyfinLibrary(
                                            jellyfin,
                                            destinations,
                                            select,
                                            open,
                                            playbackRevision,
                                            ::playTitles,
                                            homePreferences.pins(),
                                            route.section,
                                            pairedShelf,
                                            groupNotice,
                                            ::mark,
                                        )
                                    }
                                    entry<Group> { route ->
                                        JellyfinCollection(
                                            jellyfin,
                                            route.groupId,
                                            quality,
                                            open,
                                            advance = advance?.takeIf { it.page === route }?.next,
                                            onAdvance = { advance = null },
                                            playbackRevision = playbackRevision,
                                            onBack = { back.remove(route) },
                                            GroupDownloads(
                                                downloads,
                                                remember(jellyfin) { JellyfinSaves(jellyfin) },
                                                settings.downloadQuality,
                                            ),
                                        ) { id, part, ms, rest ->
                                            if (back.last() === route) {
                                                playVideo(JellyfinVideo(id, part, ms, queue = rest))
                                            }
                                        }
                                    }
                                    entry<LiveTvPage> { route ->
                                        LiveTvRoute(
                                            jellyfin,
                                            app.tuners,
                                            route.channel,
                                            LiveTvFrame(
                                                destinations,
                                                tabs.indexOfTab(LiveTvPage()),
                                                select,
                                                onHome = homePreferences::isOnHome,
                                                toggleHome = homePreferences::toggleOnHome,
                                            ),
                                            settings.playback,
                                            onVideo = { watchingLive = it },
                                            onBack = { back.remove(route) },
                                            onRecording = { play(it, null, 0) },
                                        )
                                    }
                                    entry<Search> {
                                        SearchRoute(
                                            "Jellyfin",
                                            {
                                                query,
                                                start,
                                                ->
                                                jellyfin.search(query, start)
                                            },
                                            { art, w, h -> jellyfin.artworkUrl(art, w, h).toString() },
                                            destinations,
                                            2,
                                            select,
                                            { found ->
                                                back.add(
                                                    if (found.kind == SearchGroup.Kind.Collection) {
                                                        Group(found.ids.single(), jellyfin.storageId)
                                                    } else {
                                                        Found(found, jellyfin.storageId)
                                                    },
                                                )
                                            },
                                            preview,
                                        )
                                    }
                                    entry<Found> { route ->
                                        SearchGroupRoute(
                                            route.group,
                                            "Jellyfin",
                                            { withContext(Dispatchers.IO) { jellyfin.titles(route.group) } },
                                            { art, w, h -> jellyfin.artworkUrl(art, w, h).toString() },
                                            onBack = { back.remove(route) },
                                            preview,
                                        )
                                    }
                                    entry<Details> { route ->
                                        JellyfinDetails(
                                            jellyfin,
                                            route.titleId,
                                            quality,
                                            preview,
                                            play,
                                            downloads,
                                            remember(jellyfin) { JellyfinSaves(jellyfin) },
                                            settings.downloadQuality,
                                            { select(tabs.indexOfTab(DownloadsPage)) },
                                            playbackRevision,
                                            season = route.season,
                                            episode = route.episode,
                                            preview = route.preview,
                                            onOpenShow = openSeries,
                                            onShuffle = { show ->
                                                shuffleShow({ jellyfin.episodes(show.id) }) { playTitles(it, true) }
                                            },
                                            onOpenPerson = {
                                                val person = SearchGroup.Kind.Person
                                                val group = SearchGroup(it.name, person, listOfNotNull(it.id), it.photo)
                                                back.add(Found(group, jellyfin.storageId))
                                            },
                                            onPlayExtra = { playVideo(ExtraPlayer(it)) },
                                            onFindSubtitles = { id, part, ms ->
                                                playVideo(JellyfinVideo(id, part, ms, findSubtitles = true))
                                            },
                                            onLibraries = { choosingLibrary = true },
                                            onWatchChange = ::mark,
                                            versionsAcross = versionsOf(PairedProvider.Jellyfin, route.titleId),
                                            onBack = { back.remove(route) },
                                        )
                                    }
                                    entry<DownloadsPage> {
                                        DownloadsRoute(
                                            downloads,
                                            destinations,
                                            tabs.indexOfTab(DownloadsPage),
                                            select,
                                            jellyfin::checkViewer,
                                            onConnect = {
                                                downloads.refreshSeries(jellyfin::seriesLinks)
                                            },
                                        ) { _, id ->
                                            playVideo(LocalPlayer(id))
                                        }
                                    }
                                    entry<SyncPlayPage> {
                                        SyncPlayRoute(
                                            syncPlay,
                                            destinations,
                                            tabs.indexOfTab(SyncPlayPage),
                                            select,
                                            openLibrary,
                                        )
                                    }
                                    entry<PairedPlexDetails> { route ->
                                        val source = pairedPlex?.takeIf { it.storageId == route.owner }
                                        if (source == null) {
                                            LaunchedEffect(route) {
                                                if (back.last() ===
                                                    route
                                                ) {
                                                    back.removeAt(back.lastIndex)
                                                }
                                            }
                                            return@entry
                                        }
                                        val destination = route.destination
                                        DetailsRoute(
                                            source,
                                            destination.titleId,
                                            app.downloads(route.owner),
                                            remember(source) { PlexSaves(source) },
                                            { id, part, ms, resolved ->
                                                val player = Player(id, PlayerStart(part, ms))
                                                playVideo(handoff.prepare(source, player, resolved), source)
                                            },
                                            {
                                                val next = Destination.Details(it.id, preview = it)
                                                back.add(PairedPlexDetails(route.owner, next))
                                            },
                                            { back.add(PairedPlexDetails(route.owner, it)) },
                                            { back.remove(route) },
                                            { _, _ -> },
                                            { title, watched -> setWatched(source, title, watched) },
                                            qualityFor(source),
                                            settings.downloadQuality,
                                            season = destination.season,
                                            episode = destination.episode,
                                            preview = destination.preview,
                                            showRows = false,
                                            versionsAcross = versionsOf(PairedProvider.Plex, destination.titleId),
                                        )
                                    }
                                    if (pairedPlex != null) {
                                        players(
                                            pairedPlex,
                                            app.downloads(pairedPlex.storageId),
                                            currentSettings,
                                            qualityFor(pairedPlex),
                                            handoff,
                                            app.settings,
                                            replace = { back[back.lastIndex] = it },
                                            exit = { if (back.last() === it) back.removeAt(back.lastIndex) },
                                            otherVersion = { route ->
                                                if (back.last() === route) {
                                                    back.removeAt(back.lastIndex)
                                                    showVersions = true
                                                }
                                            },
                                            advance = { _, _ -> },
                                            sharedEntries = false,
                                        )
                                    } else {
                                        entry<Player> { route ->
                                            LaunchedEffect(route) {
                                                if (back.last() === route) back.removeAt(back.lastIndex)
                                            }
                                        }
                                    }
                                    jellyfinPlayers(
                                        jellyfin,
                                        downloads,
                                        currentSettings,
                                        quality,
                                        app.settings,
                                        replace = { back[back.lastIndex] = it },
                                        exit = { route ->
                                            if (back.last() === route) {
                                                if ((route as? JellyfinVideo)?.groupEntryId != null) {
                                                    syncPlay.stop()
                                                } else {
                                                    back.removeAt(back.lastIndex)
                                                }
                                            }
                                        },
                                        advance = { route, next ->
                                            if (back.last() === route) {
                                                back.removeAt(back.lastIndex)
                                                advance = Advance(back.last(), next)
                                            }
                                        },
                                        otherVersion = { route ->
                                            if (back.last() === route) {
                                                back.removeAt(back.lastIndex)
                                                otherVersion(route.id)
                                            }
                                        },
                                        syncPlay = syncPlay,
                                    )
                                    entry<SettingsPage> {
                                        SettingsRoute(
                                            app.settings,
                                            destinations,
                                            destinations.lastIndex,
                                            select,
                                            jellyfin.userName,
                                            null,
                                            {},
                                            profiles::open,
                                            jellyfin.storageId,
                                            onDownloadNetworkChange = downloads::updateNetworkPolicy,
                                            artwork = app.artwork,
                                            homeSettings = { close ->
                                                HomeSettings(homePreferences, close, jellyfin = true)
                                            },
                                            plex = false,
                                            onPairLibraries = { editPairing = true },
                                            pairing =
                                                editingPlex?.let { plex ->
                                                    { LibraryPairsSection(plex, jellyfin, pairing, save = ::savePairs) }
                                                },
                                            automaticConversion = true,
                                            airPlay = true,
                                            screenOffPlayback = input == Input.Touch,
                                        )
                                    }
                                },
                        )
                    }
                    return@PlayerTheme
                }
                var switchServer by retain(applied, viewerSession) { mutableStateOf<(() -> Unit)?>(null) }
                var cached by retain(applied, viewerSession) { mutableStateOf<HomeSnapshot?>(null) }
                val actions = remember(viewerSession) { HomeActions() }
                val granted = session.directory?.takeIf { connected != null }
                val listed = granted?.listing?.collectAsState()?.value
                val primary = connected?.storageId
                val pairingStore = remember { LibraryPairStore(applicationContext) }
                var pairing by retain(primary, viewerSession) { mutableStateOf(primary?.let(pairingStore::read)) }
                var editPairing by remember(primary, viewerSession) { mutableStateOf(false) }
                var editJellyfin by remember(primary, viewerSession) { mutableStateOf<Jellyfin?>(null) }
                var opened by retain(primary, viewerSession) { mutableStateOf(emptyList<PairedCopy>()) }
                var openedPreferred by retain(primary, viewerSession) { mutableStateOf(PreferredCopy.Best) }
                var showVersions by remember(primary, viewerSession) { mutableStateOf(false) }
                val pairedJellyfin = profiles.jellyfinAccounts.firstOrNull { it.storageId == pairing?.jellyfin }
                LaunchedEffect(profiles.linkedForPairing, primary, viewerSession) {
                    profiles.takePairedJellyfin()?.let {
                        editJellyfin = it
                        editPairing = true
                    }
                }
                DisposableEffect(pairedJellyfin) {
                    if (pairedJellyfin != null) app.jellyfinArtwork = pairedJellyfin
                    onDispose { if (pairedJellyfin != null) app.jellyfinArtwork = null }
                }
                val directory = granted?.takeIf { listed != null && listed.names.size > 1 }
                val listing = listed.takeIf { directory != null }
                var selected by retain(directory) { mutableStateOf<PlexScope?>(null) }
                var probes by remember(directory) { mutableIntStateOf(0) }
                val shelf = remember(listing, selected) { listing?.shelf(selected) }

                app.SaveLibraries(shelf?.sources?.map { it.server } ?: listOfNotNull(connected))

                fun selectServer(id: String?) {
                    selected = id?.let(PlexScope::read)
                    storageId = selected?.storageId ?: server().storageId
                }

                val filter =
                    if (listing != null && shelf != null && listing.names.isNotEmpty()) {
                        ServerFilter(
                            listing.names.mapKeys { it.key.storageId },
                            selected?.storageId,
                            ::selectServer,
                            listing.statuses,
                            { probes++ },
                            shelf.sources.isNotEmpty(),
                            shelf.connecting,
                        )
                    } else {
                        null
                    }
                val browsing = back.last() is HomeSession || back.last() is Library || back.last() == Search
                val listsServers = browsing || (back.last() is LiveTvPage && !watchingLive)
                LaunchedEffect(directory, probes, listsServers) {
                    if (directory == null || !listsServers) return@LaunchedEffect
                    repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        var except =
                            connected.takeIf {
                                probes == 0 &&
                                    directory.listing.value
                                        .shelf(null)
                                        .connecting
                            }
                        while (true) {
                            directory.discover(except).collect()
                            except = null
                            delay(60_000)
                        }
                    }
                }
                // One sync per new connection, not on every probe or change of filter.
                for (source in listing?.shelf(null)?.sources.orEmpty()) {
                    val active = source.server
                    key(active) {
                        LaunchedEffect(active) {
                            if (active === connected || !source.active()) return@LaunchedEffect
                            if (active.storageId == connected?.storageId) {
                                connected = active
                                app.artworkServer = active
                                app.tvHome.connect(LauncherSource(active))
                            }
                            reconnected(active, picked)
                        }
                    }
                }

                /** Connects from the start, as after a launch. */
                fun startAgain() {
                    app.playback = null
                    app.tvHome.connect(null)
                    app.artworkServer = null
                    connected = null
                    picked = SystemClock.elapsedRealtime()
                    storageId = ""
                    userName = ""
                    watchIntent = null
                    viewerSession++
                    back.clear()
                    back.add(HomeSession(viewerSession))
                }

                fun turnOff(servers: Set<String>) {
                    if (app.playback?.server?.storageId in servers) app.playback = null
                    if (selected?.storageId in servers) selected = null
                    switchServer = null
                    val next = session.turnOff(servers, connected) ?: return startAgain()
                    if (next !== connected) {
                        connected = next
                        app.artworkServer = next
                        app.tvHome.connect(LauncherSource(next))
                    }
                    storageId = selected?.storageId ?: next.storageId
                }

                fun resolve(id: String?): PlexServer? = id?.let(PlexScope::read)?.let { session.directory?.server(it) }

                fun cardServer(id: String?) = if (shelf == null) connected else shelf.server(id)

                @Composable
                fun routeServer(
                    route: Any,
                    id: String?,
                ): PlexServer? {
                    val source = resolve(id)
                    if (source == null) {
                        // A late denial can retire a route during navigation. Return to the shelf's recovery controls.
                        LaunchedEffect(route) { if (back.last() === route) back.removeAt(back.lastIndex) }
                    }
                    return source
                }

                var playing by retain(applied, viewerSession) { mutableStateOf<PlexServer?>(null) }
                var playingStorage by retain(applied, viewerSession) { mutableStateOf<String?>(null) }
                // A title whose Details opens on its version picker, after the player couldn't show one.
                var pickVersion by retain(applied, viewerSession) { mutableStateOf<Details?>(null) }
                var advance by retain(applied, viewerSession) { mutableStateOf<Advance?>(null) }

                fun chooseVersion(
                    title: String,
                    resume: Boolean,
                ) {
                    val source = playing ?: return
                    if (resolve(source.storageId) !== source) return
                    val existing =
                        (back.last() as? Details)?.takeIf {
                            it.titleId == title &&
                                it.sourceId == source.storageId
                        }
                    pickVersion =
                        existing
                            ?: Details(
                                title,
                                resumeFromHome = resume,
                                sourceId = source.storageId,
                            ).also { back.add(it) }
                }
                var launched by retain(applied, viewerSession) { mutableStateOf<LaunchedPlayer?>(null) }
                var pairedRevision by remember(viewerSession) { mutableIntStateOf(0) }
                val playback =
                    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        pairedRevision++
                        val data = result.data ?: return@rememberLauncherForActivityResult
                        val source = launched ?: return@rememberLauncherForActivityResult
                        if (source.id == data.getLongExtra("playback", -1) && source.page === back.last()) {
                            val title = data.getStringExtra("title")
                            if (source.paired) {
                                if (title != null && pairing != null) showVersions = true
                            } else if (title != null) {
                                chooseVersion(title, data.getBooleanExtra("resume", false))
                            } else {
                                advance = Advance(back.last(), data.getStringExtra("next"))
                            }
                        }
                    }

                fun play(
                    route: Video,
                    source: PlexServer? = connected,
                    storage: String? = source?.storageId,
                ) {
                    if (source != null && resolve(source.storageId) !== source) return
                    playing = source
                    playingStorage = storage
                    openVideo(route, source, storage) { intent, id ->
                        launched = LaunchedPlayer(id, back.last(), paired = false)
                        playback.launch(intent)
                    }
                }

                var queue by retain(applied, viewerSession) {
                    mutableStateOf<PlayQueue<Pair<PlexServer, QueueStart>>?>(null)
                }

                suspend fun playNext(pick: String? = null): Boolean {
                    val titles = queue ?: return false
                    val page = back.last()
                    val (source, start) = titles.next(pick) ?: return false
                    val route = Player(start.titleId, PlayerStart(start.partId, start.startMs), queue = titles.rest)
                    if (back.last() === page) play(handoff.prepare(source, route, start.details), source)
                    return true
                }
                LaunchedEffect(advance) {
                    val ended = advance?.takeIf { it.page !is Group } ?: return@LaunchedEffect
                    playNext(ended.next.titleId)
                    advance = null
                }

                suspend fun playTitles(
                    titles: List<Title>,
                    shuffle: Boolean,
                    unwatched: Boolean = false,
                    server: PlexServer? = null,
                ) {
                    queue =
                        PlayQueue(titles) { title ->
                            // Another server's titles can join the shelf, and leave it while the queue plays.
                            val source = server ?: cardServer(title.source?.storageId) ?: return@PlayQueue null
                            val item =
                                if (title.kind is TitleKind.Show) {
                                    source.episodes(title.id).shuffledEpisodes(unwatched).firstOrNull()
                                } else {
                                    title
                                }
                            item
                                ?.let { qualityFor(source).start(it, source.details(it.id), resume = !shuffle) }
                                ?.let { source to it }
                        }
                    check(playNext())
                }

                fun open(
                    source: PlexServer,
                    destination: Destination,
                ) {
                    if (resolve(source.storageId) !== source) return
                    when (destination) {
                        is Destination.Details -> {
                            back.add(
                                Details(
                                    destination.titleId,
                                    destination.season,
                                    sourceId = source.storageId,
                                    preview = destination.preview,
                                    episode = destination.episode,
                                ),
                            )
                        }

                        is Destination.Group -> {
                            back.add(Group(destination.groupId, source.storageId))
                        }
                    }
                }

                fun savePairing(value: LibraryPairs?) {
                    val owner = primary ?: return
                    pairingStore.write(owner, value)
                    pairing = value
                    editPairing = false
                    editJellyfin = null
                    if (value == null) opened = emptyList()
                }

                fun playPairedJellyfin(
                    id: String,
                    part: String?,
                    position: Long,
                    subtitles: Boolean = false,
                ) {
                    val source = pairedJellyfin ?: return
                    if (source.storageId != pairing?.jellyfin) return
                    openVideo(
                        JellyfinVideo(id, part, position, findSubtitles = subtitles),
                        jellyfinSource = source,
                    ) { intent, id ->
                        launched = LaunchedPlayer(id, back.last(), paired = true)
                        playback.launch(intent)
                    }
                }

                if (editPairing && (connected != null || pairing != null)) {
                    val source = editJellyfin
                    if (source != null || pairing != null) {
                        EditLibraryPairs(resolve(pairing?.plex ?: primary), source, pairing, {
                            editPairing = false
                            editJellyfin = null
                        }, save = ::savePairing)
                    } else if (profiles.linkedForPairing == null) {
                        val accounts = profiles.jellyfinAccounts
                        val labels = accounts.map { "${it.serverName} · ${it.userName}" } + "Add Jellyfin account"
                        PlayerDialog({ editPairing = false }) {
                            ChoiceMenu("Pair with Jellyfin", labels.indices.toList(), 0, { labels[it] }) { index ->
                                if (index == accounts.size) {
                                    editPairing = false
                                    profiles.addPairedJellyfin()
                                } else {
                                    editJellyfin = accounts[index]
                                }
                            }
                        }
                    }
                }

                fun showCopy(copy: PairedCopy) {
                    val destination = Destination.Details(copy.title.id, preview = copy.title)
                    if (copy.provider == PairedProvider.Plex) {
                        resolve(pairing?.plex)?.let { open(it, destination) }
                    } else {
                        pairedJellyfin?.let { back.add(PairedJellyfinDetails(it.storageId, destination)) }
                    }
                }
                val pairedShelf =
                    pairing?.let {
                        PairedShelf(it, resolve(it.plex), pairedJellyfin, PairedProvider.Plex) { copies, preferred ->
                            opened = copies
                            openedPreferred = preferred
                            showCopy(copies.first())
                        }
                    }

                fun versionsOf(
                    provider: PairedProvider,
                    titleId: String,
                ) = ButtonAction("Versions", { showVersions = true }, PlayerIcons.Versions).takeIf {
                    opened.size > 1 && opened.any { it.provider == provider && it.title.id == titleId }
                }
                if (showVersions && opened.isNotEmpty()) {
                    val source = resolve(pairing?.plex)
                    PairedVersionsDialog(
                        opened,
                        openedPreferred,
                        source,
                        pairedJellyfin,
                        quality,
                        { showVersions = false },
                        { copy ->
                            showVersions = false
                            if (back.size > 1) back.removeAt(back.lastIndex)
                            showCopy(copy)
                        },
                    ) { provider, title, part, position ->
                        showVersions = false
                        if (provider == PairedProvider.Plex && source != null) {
                            play(Player(part.titleId ?: title.id, PlayerStart(part.id, position)), source)
                        } else if (provider == PairedProvider.Jellyfin) {
                            playPairedJellyfin(part.titleId ?: title.id, part.id, position)
                        }
                    }
                }
                LaunchedEffect(connected, watchIntent) {
                    val active = connected ?: return@LaunchedEffect
                    val link = watchIntent?.let(WatchLink::from) ?: return@LaunchedEffect
                    val source = link.item?.let { session.directory?.server(it.scope) }
                    if (source === active && !link.opensPlayer) {
                        // Opened over whatever shows, like a card's selection, so the box gate times Details the same way.
                        Log.d("PlayerPerf", "open-details")
                        back.add(Details(link.titleId, sourceId = active.storageId))
                    } else if (source === active) {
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
                        back.add(Details(link.titleId, sourceId = active.storageId))
                        if (resume != null) {
                            val visit = SystemClock.elapsedRealtimeNanos()
                            play(
                                handoff.prepare(
                                    active,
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
                val pinOwner = cached?.storageId ?: connected?.storageId ?: storageId
                val homePreferences = rememberHomePreferences(pinOwner)
                val offServers = remember(pinOwner, listed) { session.offServers(pinOwner) }
                val activeParty = party?.takeIf { it.active }
                val partyLabel = party?.label
                val liveSources = listing?.shelf(null)?.sources?.map { it.server } ?: listOfNotNull(connected)
                val liveChannels = rememberLiveChannels(liveSources, video) { it.liveTv.channels() }
                val liveTv = showsLiveTv(liveChannels, homePreferences)
                val catalogTabs =
                    remember(
                        homePreferences,
                        homePreferences.showWatchlist,
                        homePreferences.liveTvPinned,
                        homePreferences.libraries,
                        offServers,
                        liveTv,
                        partyLabel,
                        pairing != null,
                    ) {
                        buildList {
                            for (tab in allTabs) {
                                if (tab.first == WatchlistPage && !homePreferences.showWatchlist) continue
                                if (tab.first == DownloadsPage) addLibraries(homePreferences, pinOwner, offServers)
                                if (tab.first == DownloadsPage && liveTv) addLiveTv(homePreferences)
                                if (tab.first == SettingsPage && partyLabel != null) {
                                    add(PartyPage to NavDestination(partyLabel, PlayerIcons.Party))
                                }
                                add(tab)
                            }
                        }
                    }
                val catalogDestinations = remember(catalogTabs) { catalogTabs.map { it.second } }
                val addTab: (Any) -> Unit = { key ->
                    if (key is Library) {
                        key.section?.let { section ->
                            // A filter on another server would hide this library.
                            val hidden =
                                selected != null && section.substringBefore(':') !in setOf("all", selected?.storageId)
                            if (hidden) selectServer(null)
                            val target = if (hidden) listing?.shelf(null) else shelf
                            openLibraryOn(target ?: PlexShelf(server()), section)
                        }
                        back.add(Library(key.section))
                    } else {
                        back.add(key)
                    }
                }
                val selectCatalogTab: (Int) -> Unit = { index ->
                    val key = catalogTabs[index].first
                    if (key == ProfilesPage) {
                        profiles.open()
                    } else if (connected == null) {
                        if (back.last() == DownloadsPage) {
                            if (key != DownloadsPage) back.removeAt(back.lastIndex)
                        } else if (key != Home) {
                            actions.whenConnected(connected, cached) { addTab(key) }
                        }
                    } else if (!shows(back.last(), key)) {
                        if (back.size > 1) back.removeAt(back.lastIndex)
                        if (key != Home) addTab(key)
                    }
                }
                if (choosingLibrary && connected != null) {
                    LibraryPicker(shelf ?: PlexShelf(server()), { choosingLibrary = false }, openLibrary)
                }
                var held by remember(viewerSession) { mutableStateOf<HeldTitle?>(null) }
                TitleMenu(held) { held = null }

                fun titleServer(source: PlexServer): TitleServer {
                    val partied = activeParty != null && source === connected
                    val start: suspend (Title, Long) -> Unit =
                        start@{ title, offset ->
                            val details = withContext(Dispatchers.IO) { source.resolveTitle(title.id, title.guid) }
                            // Several cuts are a choice to make on the title's own page.
                            val part =
                                qualityFor(source).preferred(details)
                                    ?: return@start title.destination?.let { open(source, it) } ?: Unit
                            val route = Player(part.titleId ?: title.id, PlayerStart(part.id, offset))
                            play(handoff.prepare(source, route, details), source)
                        }
                    return TitleServer(
                        { open(source, it) },
                        start.takeUnless { partied },
                        { show -> source.upNext(show) },
                        { show: Title ->
                            shuffleShow({ source.episodes(show.id) }) { playTitles(it, true, server = source) }
                        }.takeUnless { partied },
                        { title, watched -> setWatched(source, title, watched) },
                        { show -> source.children(show.id) },
                        app.downloads(source.storageId),
                        PlexSaves(source),
                        qualityFor(source),
                        settings.downloadQuality,
                    )
                }
                val menu =
                    rememberMenu { hold ->
                        // A page on one server shows titles that don't name it.
                        val page =
                            when (val page = back.last()) {
                                is Details -> page.sourceId
                                is Person -> page.sourceId
                                is Found -> page.sourceId
                                is Group -> page.sourceId
                                else -> null
                            }
                        val source = page?.let(::resolve) ?: cardServer(hold.title.source?.storageId)
                        actions.whenConnected(source, cached) { held = HeldTitle(hold, titleServer(it)) }
                    }
                CompositionLocalProvider(LocalTitleMenu provides menu) {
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
                        entryDecorators = entryDecorators(),
                        entryProvider =
                            entryProvider {
                                entry<HomeSession> {
                                    var arrival by remember { mutableStateOf<HomeArrival?>(null) }

                                    fun arrive(welcome: HomeArrival) {
                                        if (cached != null) return
                                        arrival =
                                            welcome.takeIf {
                                                (freshLaunch || it.setup) && watchIntent?.let(WatchLink::from) == null
                                            }
                                        freshLaunch = false
                                    }

                                    if (connected == null) {
                                        OnboardingRoute(session, onConnect = { (active, name, welcome), choose ->
                                            arrive(welcome)
                                            switchServer = choose
                                            storageId = active.storageId
                                            userName = name
                                            app.artworkServer = active
                                            connected = active
                                            app.tvHome.connect(LauncherSource(active))
                                            lifecycleScope.launch { reconnected(active, picked) }
                                            actions.finish(active)
                                            cached = null
                                        }, onDownloads = {
                                            freshLaunch = false
                                            storageId = it
                                            back.add(DownloadsPage)
                                        }, onCachedHome = { (snapshot, offlineId, welcome) ->
                                            if (welcome != null) arrive(welcome)
                                            cached = snapshot
                                            if (snapshot == null) actions.finish(offlineId = offlineId)
                                        }, show = cached == null, onProfiles = profiles::open)
                                    }
                                    if (connected != null || cached != null) {
                                        HomeRoute(
                                            connected,
                                            catalogDestinations,
                                            selectCatalogTab,
                                            arrival = arrival,
                                            preferences = homePreferences,
                                            shelf = shelf,
                                            servers = filter,
                                            live =
                                                HomeLive(
                                                    liveChannels.orEmpty().filter { channel ->
                                                        cardServer(channel.plex.storageId) != null
                                                    },
                                                    { channel, day ->
                                                        val source =
                                                            resolve(channel.plex.storageId)
                                                                ?: throw PlexSignInRequired()
                                                        source.liveTv.programmes(channel.plex, day)
                                                    },
                                                ) { back.add(LiveTvPage(it)) },
                                            onOpen = { destination ->
                                                val source = cardServer(destination.sourceId)
                                                actions.whenConnected(source, cached) { active ->
                                                    if (destination is Destination.Details) {
                                                        Log.d(
                                                            "PlayerPerf",
                                                            "open-details",
                                                        )
                                                    }
                                                    open(active, destination)
                                                }
                                            },
                                            onResume = { title ->
                                                val source = cardServer(title.source?.storageId)
                                                actions.resume(source, cached, title) { active, request ->
                                                    Log.d("PlayerPerf", "resume-home")
                                                    if (active == null) storageId = request.storageId
                                                    if (activeParty != null && active === connected) {
                                                        activeParty.play(request.titleId)
                                                        openParty()
                                                    } else {
                                                        play(Player(request.titleId, home = request), active)
                                                    }
                                                }
                                            },
                                            onSeeAll = { hub ->
                                                actions.whenConnected(connected, cached) { back.add(ShelfPage(hub)) }
                                            },
                                            cached = cached,
                                            save = session::saveHome,
                                            onSwitchServer =
                                                switchServer?.takeIf { filter == null }?.let { choose ->
                                                    {
                                                        app.playback = null
                                                        choose()
                                                        switchServer = null
                                                        app.tvHome.connect(null)
                                                        app.artworkServer = null
                                                        connected = null
                                                        picked = SystemClock.elapsedRealtime()
                                                        storageId = ""
                                                    }
                                                },
                                        )
                                    }
                                }
                                entry<ShelfPage> { route ->
                                    ShelfRoute(
                                        shelf ?: PlexShelf(server()),
                                        Hub(route.id, route.name, emptyList(), route.order),
                                        catalogDestinations,
                                        selectCatalogTab,
                                        homePreferences,
                                        onOpen = ::open,
                                    )
                                }
                                entry<Library> { route ->
                                    LibraryRoute(
                                        shelf ?: PlexShelf(server()),
                                        catalogDestinations,
                                        1,
                                        selectCatalogTab,
                                        onOpen = ::open,
                                        servers = filter,
                                        // A party plays one title for everyone, chosen from its own page.
                                        playTitles =
                                            if (activeParty == null) {
                                                { titles, shuffle, unwatched -> playTitles(titles, shuffle, unwatched) }
                                            } else {
                                                null
                                            },
                                        pins = homePreferences.pins(shelf?.members?.singleOrNull() ?: pinOwner),
                                        library = route.section,
                                        paired = pairedShelf,
                                        onWatchChange = ::setWatched,
                                    )
                                }
                                entry<LiveTvPage> { route ->
                                    LiveTvRoute(
                                        (shelf ?: PlexShelf(server())).sources,
                                        route.channel,
                                        LiveTvFrame(
                                            catalogDestinations,
                                            catalogTabs.indexOfTab(LiveTvPage()),
                                            selectCatalogTab,
                                            filter,
                                            homePreferences::isOnHome,
                                            homePreferences::toggleOnHome,
                                        ),
                                        settings.playback,
                                        onVideo = { watchingLive = it },
                                        onBack = { back.remove(route) },
                                    )
                                }
                                entry<Search> {
                                    SearchRoute(
                                        shelf ?: PlexShelf(server()),
                                        catalogDestinations,
                                        2,
                                        selectCatalogTab,
                                        filter,
                                        onOpenGroup = { source, found ->
                                            if (found.kind == SearchGroup.Kind.Collection) {
                                                open(source, Destination.Group(found.ids.single()))
                                            } else {
                                                back.add(Found(found, source.storageId))
                                            }
                                        },
                                        onOpenTitle = { source, title ->
                                            open(source, Destination.Details(title.id, preview = title))
                                        },
                                    )
                                }
                                entry<WatchlistPage> {
                                    WatchlistRoute(
                                        server(),
                                        catalogDestinations,
                                        catalogTabs.indexOfTab(WatchlistPage),
                                        selectCatalogTab,
                                    ) { open(server(), it) }
                                }
                                entry<DownloadsPage> {
                                    DownloadsRoute(
                                        downloads,
                                        catalogDestinations,
                                        catalogTabs.indexOfTab(DownloadsPage),
                                        selectCatalogTab,
                                        checkServer = { session.server(storageId).sections() },
                                        off = session.offServers(storageId).map(app::downloads),
                                        onPlay = { storage, id -> play(LocalPlayer(id), resolve(storage), storage) },
                                    )
                                }
                                entry<Details> { route ->
                                    val source = routeServer(route, route.sourceId) ?: return@entry
                                    val together = activeParty?.takeIf { source === connected }
                                    DetailsRoute(
                                        source,
                                        route.titleId,
                                        app.downloads(source.storageId),
                                        remember(source) { PlexSaves(source) },
                                        { id, part, ms, resolved ->
                                            Log.d("PlayerPerf", "play")
                                            // A version choice during a Home resume shouldn't add a Back stop.
                                            if (route.resumeFromHome) back.removeAt(back.lastIndex)
                                            if (together != null) {
                                                together.play(id, part, resolved)
                                                openParty()
                                            } else {
                                                play(
                                                    handoff.prepare(
                                                        source,
                                                        Player(id, PlayerStart(part, ms)),
                                                        resolved,
                                                    ),
                                                    source,
                                                )
                                            }
                                        },
                                        onOpenTitle = { open(source, Destination.Details(it.id, preview = it)) },
                                        onOpenShow = { open(source, it) },
                                        onBack = { back.remove(route) },
                                        onOpenPerson = {
                                            credit,
                                            title,
                                            ->
                                            back.add(Person(credit, title, source.storageId))
                                        },
                                        onWatchChange = { title, watched -> setWatched(source, title, watched) },
                                        quality = qualityFor(source),
                                        downloadQuality = settings.downloadQuality,
                                        pickVersion = pickVersion === route,
                                        onPickVersion = { pickVersion = null },
                                        versionsAcross = versionsOf(PairedProvider.Plex, route.titleId),
                                        season = route.season,
                                        episode = route.episode,
                                        preview = route.preview,
                                        onTogether =
                                            party?.takeIf { source === connected && it.canInvite }?.let { model ->
                                                { title ->
                                                    model.watchTogether(title)
                                                    openParty()
                                                }
                                            },
                                        onLibraries = { choosingLibrary = true },
                                        onFindSubtitles =
                                            if (together != null) {
                                                null
                                            } else {
                                                { id, part, ms, resolved ->
                                                    val start = PlayerStart(part, ms, findSubtitles = true)
                                                    play(handoff.prepare(source, Player(id, start), resolved), source)
                                                }
                                            },
                                        onShuffle =
                                            { show: Title ->
                                                shuffleShow({ source.episodes(show.id) }) {
                                                    playTitles(it, true, server = source)
                                                }
                                            }.takeIf { together == null },
                                        partyStatus = if (together != null) ({ together.TitleStatus() }) else null,
                                        onPlayExtra = { play(ExtraPlayer(it), source) },
                                    )
                                }
                                entry<Found> { route ->
                                    val source = routeServer(route, route.sourceId) ?: return@entry
                                    SearchGroupRoute(
                                        route.group,
                                        "Plex",
                                        { source.titles(route.group) },
                                        { art, w, h -> source.artworkUrl(art, w, h).toString() },
                                        onBack = { back.remove(route) },
                                    ) { open(source, Destination.Details(it.id, preview = it)) }
                                }
                                entry<Person> { route ->
                                    val source = routeServer(route, route.sourceId) ?: return@entry
                                    PersonRoute(source, route.credit, route.title, onBack = { back.remove(route) }) {
                                        open(source, Destination.Details(it.id, preview = it))
                                    }
                                }
                                entry<Group> { route ->
                                    val source = routeServer(route, route.sourceId) ?: return@entry
                                    CollectionRoute(
                                        source,
                                        route.groupId,
                                        qualityFor(source),
                                        onOpen = { open(source, it) },
                                        onPlay = {
                                            id,
                                            part,
                                            ms,
                                            details,
                                            rest,
                                            ->
                                            play(
                                                handoff.prepare(
                                                    source,
                                                    Player(id, PlayerStart(part, ms), queue = rest),
                                                    details,
                                                ),
                                                source,
                                            )
                                        },
                                        advance = advance?.takeIf { it.page === route }?.next,
                                        onAdvance = { advance = null },
                                        onBack = { back.remove(route) },
                                        downloads =
                                            GroupDownloads(
                                                app.downloads(source.storageId),
                                                remember(source) { PlexSaves(source) },
                                                settings.downloadQuality,
                                            ),
                                        onPartyPlay =
                                            activeParty?.takeIf { source === connected }?.let { model ->
                                                { details, part, rest ->
                                                    model.play(details.title.id, part, details, rest)
                                                    openParty()
                                                }
                                            },
                                    )
                                }
                                entry<PairedJellyfinDetails> { route ->
                                    val source = pairedJellyfin?.takeIf { it.storageId == route.owner }
                                    if (source == null) {
                                        LaunchedEffect(route) {
                                            if (back.last() === route) back.removeAt(back.lastIndex)
                                        }
                                        return@entry
                                    }
                                    val destination = route.destination
                                    JellyfinDetails(
                                        source,
                                        destination.titleId,
                                        quality,
                                        {
                                            val next = Destination.Details(it.id, preview = it)
                                            back.add(PairedJellyfinDetails(route.owner, next))
                                        },
                                        { id, part, ms -> playPairedJellyfin(id, part, ms) },
                                        app.downloads(route.owner),
                                        remember(source) { JellyfinSaves(source) },
                                        settings.downloadQuality,
                                        { selectCatalogTab(catalogTabs.indexOfTab(DownloadsPage)) },
                                        pairedRevision,
                                        season = destination.season,
                                        episode = destination.episode,
                                        preview = destination.preview,
                                        onOpenShow = {
                                            back.add(PairedJellyfinDetails(route.owner, it.copy(preview = null)))
                                        },
                                        onShuffle = null,
                                        showRows = false,
                                        versionsAcross = versionsOf(PairedProvider.Jellyfin, destination.titleId),
                                        onOpenPerson = {},
                                        onPlayExtra = {},
                                        onFindSubtitles = { id, part, ms ->
                                            playPairedJellyfin(id, part, ms, subtitles = true)
                                        },
                                        onWatchChange = { title, watched ->
                                            withContext(Dispatchers.IO) {
                                                source.checkViewer()
                                                val progress = PlaybackProgress(applicationContext, route.owner)
                                                source.setWatched(title, watched, progress::changeWatched)
                                            }
                                        },
                                        onBack = { back.remove(route) },
                                    )
                                }
                                if (pairedJellyfin != null) {
                                    jellyfinPlayers(
                                        pairedJellyfin,
                                        app.downloads(pairedJellyfin.storageId),
                                        currentSettings,
                                        quality,
                                        app.settings,
                                        replace = { back[back.lastIndex] = it },
                                        exit = { if (back.last() === it) back.removeAt(back.lastIndex) },
                                        advance = { _, _ -> },
                                        otherVersion = { route ->
                                            if (back.last() === route) {
                                                back.removeAt(back.lastIndex)
                                                showVersions = true
                                            }
                                        },
                                        sharedEntries = false,
                                    )
                                } else {
                                    entry<JellyfinVideo> { route ->
                                        LaunchedEffect(route) {
                                            if (back.last() === route) back.removeAt(back.lastIndex)
                                        }
                                    }
                                }
                                players(
                                    playing,
                                    playingStorage?.let(app::downloads) ?: downloads,
                                    currentSettings,
                                    qualityFor(playing),
                                    handoff,
                                    app.settings,
                                    replace = { back[back.lastIndex] = it },
                                    // The player still takes a second press while it fades out.
                                    exit = { route -> if (back.last() === route) back.removeAt(back.lastIndex) },
                                    otherVersion = { route ->
                                        if (back.last() === route) {
                                            back.removeAt(back.lastIndex)
                                            chooseVersion(route.titleId, route.start == null)
                                        }
                                    },
                                    advance = { route, next ->
                                        if (back.last() === route) {
                                            back.removeAt(back.lastIndex)
                                            advance = Advance(back.last(), next)
                                        }
                                    },
                                )
                                entry<PartyPage> {
                                    if (party != null) {
                                        PartyRoute(party, settings.playback, {
                                            if (back.last() !is Library) back.add(Library())
                                        }) {
                                            if (back.last() == PartyPage) back.removeAt(back.lastIndex)
                                        }
                                    }
                                }
                                entry<SettingsPage> {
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
                                            startAgain()
                                        },
                                        servers = granted?.names.orEmpty().mapKeys { it.key.storageId },
                                        serversOff = granted?.off.orEmpty().mapTo(mutableSetOf()) { it.storageId },
                                        onServersOff = ::turnOff,
                                        onPairLibraries = {
                                            editJellyfin = pairedJellyfin
                                            editPairing = true
                                        },
                                        pairing =
                                            (pairedJellyfin ?: profiles.jellyfinAccounts.singleOrNull())?.let { other ->
                                                {
                                                    LibraryPairsSection(
                                                        resolve(pairing?.plex ?: primary),
                                                        other,
                                                        pairing,
                                                        save = ::savePairing,
                                                    )
                                                }
                                            },
                                        onDownloadNetworkChange = { app.downloads(storageId).updateNetworkPolicy() },
                                        artwork = app.artwork,
                                        homeSettings = { close -> HomeSettings(homePreferences, close) },
                                        onParty = { if (back.last() == SettingsPage) back.add(PartyPage) },
                                        automaticConversion = true,
                                        trailers = true,
                                        airPlay = true,
                                        screenOffPlayback = input == Input.Touch,
                                    )
                                }
                            },
                    )
                }
                // On a TV this is the last step before leaving, after the menu and Home.
                BackHandler(enabled = input == Input.Touch && browsing && selected != null) {
                    feedback.play(Cue.Back)
                    selectServer(null)
                }
            }
        }
    }

    /** Sends what [active] missed, then repairs downloads saved before they kept their file and next episode. */
    private suspend fun reconnected(
        active: PlexServer,
        picked: Long,
    ) {
        PlaybackProgress.reconnect(active.storageId, picked)
        syncBookmarks(applicationContext, active)
        (application as PlayerApplication).downloads(active.storageId).refreshFiles(active::savedFile)
    }

    private suspend fun setWatched(
        active: PlexServer,
        title: Title,
        watched: Boolean,
    ) {
        val scope = PlexScope.read(active.storageId) ?: throw PlexSignInRequired()
        if ((application as PlayerApplication).session.directory?.server(scope) !== active) throw PlexSignInRequired()
        withContext(Dispatchers.IO) {
            PlaybackProgress(
                applicationContext,
                active.storageId,
            ).changeWatched(watched) { active.setWatched(title, watched) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(WATCH_INTENT, watchIntent)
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

/** The same function every time, because every card on screen reads it. */
@Composable
private fun rememberMenu(open: (TitleHold) -> Unit): (TitleHold) -> Unit {
    val latest by rememberUpdatedState(open)
    return remember { { latest(it) } }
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
