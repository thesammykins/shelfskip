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
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.LocalTitleMenu
import com.sammykins.player.core.designsystem.NavDestination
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
import com.sammykins.player.feature.library.JellyfinLibrary
import com.sammykins.player.feature.library.LibraryPicker
import com.sammykins.player.feature.library.LibraryPins
import com.sammykins.player.feature.library.LibraryRoute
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

private data object PartyPage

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
                    launch: (Intent, Long) -> Unit,
                ) {
                    if (!separatePlayer) {
                        back.add(route)
                        return
                    }
                    // Resume from Home can set storageId and start playback before recomposition.
                    val files = app.downloads(jellyfin?.storageId ?: storage ?: storageId)
                    val request =
                        TouchPlayback(route, source, jellyfin, files, settings, qualityFor(source), headset, handoff)
                    app.playback = request
                    launch(
                        Intent(this@MainActivity, PlaybackActivity::class.java).putExtra("playback", request.id),
                        request.id,
                    )
                }
                if (jellyfin != null) {
                    androidx.compose.runtime.DisposableEffect(jellyfin) {
                        app.jellyfinArtwork = jellyfin
                        PlaybackProgress.reconnect(jellyfin.storageId, picked)
                        bookmarkRetries.tryEmit(Unit)
                        onDispose { app.jellyfinArtwork = null }
                    }
                    val homePreferences = rememberHomePreferences(jellyfin.storageId)
                    val liveChannels = rememberLiveChannels(listOf(jellyfin), video, Jellyfin::liveChannels)
                    val liveTv = showsLiveTv(liveChannels, homePreferences)
                    val tabs =
                        remember(liveTv, homePreferences, homePreferences.liveTvPinned, homePreferences.libraries) {
                            buildList {
                                for (tab in allTabs) {
                                    if (tab.first == WatchlistPage) continue
                                    if (tab.first == DownloadsPage) addLibraries(homePreferences)
                                    if (tab.first == DownloadsPage && liveTv) addLiveTv(homePreferences)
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
                    var launched by retain(applied, jellyfin) { mutableStateOf<Pair<Long, Any>?>(null) }
                    val playback =
                        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                            playbackRevision++
                            val data = result.data ?: return@rememberLauncherForActivityResult
                            val source = launched ?: return@rememberLauncherForActivityResult
                            if (source.first == data.getLongExtra("playback", -1) && source.second === back.last()) {
                                val title = data.getStringExtra("title")
                                if (title != null) {
                                    otherVersion(title)
                                } else {
                                    advance = Advance(source.second, data.getStringExtra("next"))
                                }
                            }
                        }

                    fun playVideo(route: Video) =
                        openVideo(route) { intent, id ->
                            launched = id to back.last()
                            playback.launch(intent)
                        }
                    val play: (String, String?, Long) -> Unit = { id, part, offset ->
                        playVideo(JellyfinVideo(id, part, offset))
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
                                    back.removeAt(back.lastIndex)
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
                                    jellyfinPlayers(
                                        jellyfin,
                                        downloads,
                                        currentSettings,
                                        quality,
                                        app.settings,
                                        replace = { back[back.lastIndex] = it },
                                        exit = { route -> if (back.last() === route) back.removeAt(back.lastIndex) },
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
                var launched by retain(applied, viewerSession) { mutableStateOf<Pair<Long, Any>?>(null) }
                val playback =
                    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        val data = result.data ?: return@rememberLauncherForActivityResult
                        val source = launched ?: return@rememberLauncherForActivityResult
                        if (source.first == data.getLongExtra("playback", -1) && source.second === back.last()) {
                            val title = data.getStringExtra("title")
                            if (title != null) {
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
                        launched = id to back.last()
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
