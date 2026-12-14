package com.sammykins.quest

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.sammykins.player.feature.player.PartyModel
import com.sammykins.player.feature.player.PartyRoute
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
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.shared.HomeActions
import com.sammykins.quest.spatial.NowPlaying
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Home

private data object Library

private data object Search

private data object Downloads

private data object Watchlist

private data object SettingsPage

private data object PartyPage

private class Details(
    val id: String,
    val season: Int? = null,
)

private class Group(
    val id: String,
)

private class Person(
    val credit: Credit,
    val title: String,
)

class LibraryActivity : ComponentActivity() {
    private val app get() = application as QuestApplication
    private val back = mutableStateListOf<Any>(Home())
    private var connected by mutableStateOf<PlexServer?>(null)
    private var freshLaunch = false

    private fun showVideo() {
        startActivity(
            Intent(this, VideoActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT),
        )
    }

    private fun play(video: Video) {
        app.video = video
        showVideo()
    }

    private fun openParty() {
        app.video
            ?.remote
            ?.current
            ?.close
            ?.invoke()
        app.video = null
        if (back.last() != PartyPage) back.add(PartyPage)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        freshLaunch = savedInstanceState == null
        setContent {
            val settings by app.settings.values.collectAsState(Settings())
            val party = rememberParty(connected?.takeIf { settings.parties }, settings.quality, ::openParty)
            // The library can stay open beside the video, including while it's starting or buffering.
            val video = app.video
            PlayerTheme(
                input = Input.Touch,
                panelTheme = settings.theme,
                background = null,
                playbackActive = video != null || (back.last() == PartyPage && party?.watching == true),
            ) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Box(Modifier.weight(1f)) { Catalog(settings, party) }
                    video?.remote?.current?.let { control ->
                        key(video) { NowPlaying(control, ::showVideo) }
                    }
                }
            }
        }
    }

    @Composable
    private fun Catalog(
        settings: Settings,
        party: PartyModel?,
    ) {
        val session = app.session
        val feedback = PlayerTheme.feedback
        var userName by remember { mutableStateOf("") }
        var askAtLaunch by remember { mutableStateOf(session.askAtLaunch) }
        var switchServer by remember { mutableStateOf<(() -> Unit)?>(null) }
        var storageId by remember { mutableStateOf("") }
        var cached by remember { mutableStateOf<HomeSnapshot?>(null) }
        val actions = remember { HomeActions() }
        val downloads = app.downloads(storageId)
        val homePreferences = rememberHomePreferences(cached?.storageId ?: storageId)
        val activeParty = party?.takeIf { it.active }
        val partyLabel = party?.label
        val tabs =
            remember(homePreferences.showWatchlist, partyLabel) {
                buildList {
                    add(NavDestination("Home", PlayerIcons.Home))
                    add(NavDestination("Library", PlayerIcons.Library))
                    add(NavDestination("Search", PlayerIcons.Search))
                    add(NavDestination("Downloads", PlayerIcons.Download))
                    if (homePreferences.showWatchlist) add(NavDestination("Watchlist", PlayerIcons.Bookmark))
                    if (partyLabel != null) add(NavDestination(partyLabel, PlayerIcons.Party))
                    add(NavDestination("Settings", PlayerIcons.Settings))
                }
            }
        val server = connected

        fun disconnect() {
            app.video
                ?.remote
                ?.current
                ?.close
                ?.invoke()
            app.video = null
            app.advance = null
            app.chooseVersion = null
            app.artworkServer = null
            switchServer = null
            connected = null
            storageId = ""
            userName = ""
            cached = null
            actions.finish()
        }
        val open: (Destination) -> Unit = {
            when (it) {
                is Destination.Details -> back.add(Details(it.titleId, it.season))
                is Destination.Group -> back.add(Group(it.groupId))
            }
        }
        val select: (Int) -> Unit = { index ->
            if (server == null && back.last() == Downloads) {
                if (index != 3) back.removeAt(back.lastIndex)
            } else {
                actions.whenConnected(server) {
                    if (back.size > 1) back.removeAt(back.lastIndex)
                    when (index) {
                        1 -> {
                            back.add(Library)
                        }

                        2 -> {
                            back.add(Search)
                        }

                        3 -> {
                            back.add(Downloads)
                        }

                        tabs.lastIndex -> {
                            back.add(SettingsPage)
                        }

                        else -> {
                            if (index == 4 &&
                                homePreferences.showWatchlist
                            ) {
                                back.add(Watchlist)
                            } else if (index != 0) {
                                openParty()
                            }
                        }
                    }
                }
            }
        }
        val watched: suspend (Title, Boolean) -> Unit = { title, value ->
            val active = checkNotNull(server)
            withContext(Dispatchers.IO) {
                PlaybackProgress(applicationContext, active.storageId).changeWatched { active.setWatched(title, value) }
            }
        }
        LaunchedEffect(app.chooseVersion, server) {
            val id = app.chooseVersion ?: return@LaunchedEffect
            if (server != null && (back.last() as? Details)?.id != id) back.add(Details(id))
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
                    entry<Home> {
                        var arrival by remember { mutableStateOf<HomeArrival?>(null) }

                        fun arrive(welcome: HomeArrival) {
                            if (cached != null) return
                            arrival = welcome.takeIf { freshLaunch }
                            freshLaunch = false
                        }

                        if (server == null) {
                            OnboardingRoute(
                                session,
                                onConnect = { (active, name, welcome), choose ->
                                    arrive(welcome)
                                    userName = name
                                    switchServer = choose
                                    storageId = active.storageId
                                    app.artworkServer = active
                                    connected = active
                                    lifecycleScope.launch { syncBookmarks(applicationContext, active) }
                                    actions.finish(active)
                                    cached = null
                                },
                                onDownloads = {
                                    freshLaunch = false
                                    storageId = it
                                    back.add(Downloads)
                                },
                                onCachedHome = { (snapshot, offlineId, welcome) ->
                                    if (welcome != null) arrive(welcome)
                                    cached = snapshot
                                    if (snapshot == null) actions.finish(offlineId = offlineId)
                                },
                                show = cached == null,
                            )
                        }
                        if (server != null || cached != null) {
                            HomeRoute(
                                server,
                                tabs,
                                0,
                                select,
                                arrival = arrival,
                                onOpen = { destination -> actions.whenConnected(server) { open(destination) } },
                                onResume = { title ->
                                    actions.resume(server, cached, title) { active, request ->
                                        if (activeParty != null) {
                                            activeParty.play(request.titleId)
                                            openParty()
                                        } else {
                                            play(Video.Stream(active, request.titleId, home = request))
                                        }
                                    }
                                },
                                cached = cached,
                                save = session::saveHome,
                                preferences = homePreferences,
                                onSwitchServer =
                                    switchServer?.let { choose ->
                                        {
                                            choose()
                                            disconnect()
                                        }
                                    },
                            )
                        }
                    }
                    entry<Downloads> {
                        DownloadsRoute(downloads, tabs, 3, select) { play(Video.Download(storageId, it, server)) }
                    }
                    if (server != null) {
                        entry<Library> { LibraryRoute(server, tabs, 1, select, open, watched) }
                        entry<Search> { SearchRoute(server, tabs, 2, select) { back.add(Details(it)) } }
                        entry<Watchlist> { WatchlistRoute(server, tabs, 4, select, open) }
                        entry<PartyPage> {
                            if (party != null) {
                                PartyRoute(party, settings.playback) {
                                    if (back.last() == PartyPage) back.removeAt(back.lastIndex)
                                }
                            }
                        }
                        entry<SettingsPage> {
                            SettingsRoute(
                                app.settings,
                                tabs,
                                tabs.lastIndex,
                                select,
                                userName = userName,
                                serverId = storageId,
                                askAtLaunch = askAtLaunch,
                                onAskAtLaunch = {
                                    askAtLaunch = !askAtLaunch
                                    session.askAtLaunch = askAtLaunch
                                },
                                onSwitchUser = {
                                    disconnect()
                                    session.switchUser()
                                    back.clear()
                                    back.add(Home())
                                },
                                onDownloadNetworkChange = { downloads.updateNetworkPolicy() },
                                showUpdates = false,
                                homeSettings = { HomeSettings(homePreferences) },
                                onParty = ::openParty,
                            )
                        }
                        entry<Details> { route ->
                            DetailsRoute(
                                server,
                                route.id,
                                downloads,
                                onPlay = {
                                    id,
                                    part,
                                    ms,
                                    details,
                                    ->
                                    if (activeParty != null) {
                                        activeParty.play(id, part, details)
                                        openParty()
                                    } else {
                                        play(Video.Stream(server, id, PlayerStart(part, ms), details))
                                    }
                                },
                                onOpenTitle = { back.add(Details(it)) },
                                onOpenPerson = { credit, title -> back.add(Person(credit, title)) },
                                onWatchChange = watched,
                                quality = settings.quality,
                                downloadQuality = settings.downloadQuality,
                                pickVersion = app.chooseVersion == route.id,
                                onPickVersion = { app.chooseVersion = null },
                                season = route.season,
                                partyStatus =
                                    if (activeParty !=
                                        null
                                    ) {
                                        { activeParty.TitleStatus() }
                                    } else {
                                        null
                                    },
                                onPlayExtra = { play(Video.Extra(server, it)) },
                            )
                        }
                        entry<Person> { route ->
                            PersonRoute(server, route.credit, route.title, onBack = { back.remove(route) }) {
                                back.add(Details(it))
                            }
                        }
                        entry<Group> { group ->
                            CollectionRoute(
                                server,
                                group.id,
                                settings.quality,
                                open,
                                onPlay = { id, part, ms, details ->
                                    play(Video.Stream(server, id, PlayerStart(part, ms), details, group = group.id))
                                },
                                advance = app.advance == group.id,
                                onAdvance = { app.advance = null },
                                onPartyPlay =
                                    activeParty?.let { model ->
                                        { details, part, rest ->
                                            model.play(details.title.id, part, details, rest)
                                            openParty()
                                        }
                                    },
                            )
                        }
                    }
                },
        )
    }
}
