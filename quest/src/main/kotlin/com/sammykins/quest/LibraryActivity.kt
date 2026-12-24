package com.sammykins.quest

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.feature.collection.CollectionRoute
import com.sammykins.player.feature.collection.GroupDownloads
import com.sammykins.player.feature.collection.NextInQueue
import com.sammykins.player.feature.details.DetailsRoute
import com.sammykins.player.feature.downloads.DownloadsRoute
import com.sammykins.player.feature.home.HomeRoute
import com.sammykins.player.feature.home.HomeSettings
import com.sammykins.player.feature.home.ShelfRoute
import com.sammykins.player.feature.home.WatchlistRoute
import com.sammykins.player.feature.home.rememberHomePreferences
import com.sammykins.player.feature.library.LibraryRoute
import com.sammykins.player.feature.onboarding.OnboardingRoute
import com.sammykins.player.feature.person.PersonRoute
import com.sammykins.player.feature.person.SearchGroupRoute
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
import com.sammykins.player.model.Hub
import com.sammykins.player.model.SearchGroup
import com.sammykins.player.model.Title
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.shared.HomeActions
import com.sammykins.player.shared.PlaybackSystemBars
import com.sammykins.player.shared.PlexSaves
import com.sammykins.player.shared.SaveLibraries
import com.sammykins.quest.spatial.HorizonRail
import com.sammykins.quest.spatial.NowPlaying
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import metavrx.layout.compose.SpatialScene
import metavrx.uiset.compose.theme.UiSetTheme

private class Home

private data object Library

private data object Search

private data object Downloads

private data object Watchlist

private data object SettingsPage

private data object PartyPage

private data class ShelfPage(
    val id: String,
    val name: String,
)

private class Details(
    val id: String,
    val season: Int? = null,
)

private class Group(
    val id: String,
)

private class Found(
    val group: SearchGroup,
)

private class Person(
    val credit: Credit,
    val title: String,
)

internal class LibrarySession : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    val back = mutableStateListOf<Any>(Home())
    var connected by mutableStateOf<PlexServer?>(null)
    var userName by mutableStateOf("")
    var switchServer by mutableStateOf<(() -> Unit)?>(null)
    var storageId by mutableStateOf("")
    var cached by mutableStateOf<HomeSnapshot?>(null)
}

class CinemaScreen : LibraryActivity()

open class LibraryActivity : ComponentActivity() {
    private val app get() = application as QuestApplication
    private lateinit var library: LibrarySession
    private val back get() = library.back
    private val embedded get() = this is CinemaScreen
    private var freshLaunch = false

    private fun play(video: Video) {
        app.video = video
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
        if (embedded != (app.cinema != null)) return finish()
        if (embedded) {
            window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
            window.setBackgroundDrawableResource(android.R.color.transparent)
        }
        freshLaunch = savedInstanceState == null && app.library == null
        library = app.library ?: LibrarySession().also { app.library = it }
        setContent {
            val preferences by app.settings.values.collectAsState(null)
            val settings = preferences ?: return@setContent
            val party = rememberParty(library.connected?.takeIf { settings.parties }, settings.quality, ::openParty)
            val video = app.video
            val cinema = app.cinema
            if (embedded != (cinema != null)) return@setContent
            var split by remember(video) { mutableStateOf(false) }
            val browsing = video == null || if (cinema != null) cinema.browsing else split
            if (embedded || video != null) PlaybackSystemBars(window, immersive = true)
            PlayerTheme(
                profile = DisplayProfile.Glasses,
                input = Input.Touch,
                panelTheme = settings.theme,
                background = null,
                playbackActive = video != null || (back.last() == PartyPage && party?.watching == true),
            ) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (cinema != null && browsing) BrowseGrip(cinema, "top")
                    Row(Modifier.weight(1f)) {
                        // Keep navigation, scroll positions and the connection alive behind the film.
                        val pane = if (browsing) Modifier.weight(1f) else Modifier.layout { _, _ -> layout(0, 0) {} }
                        if (embedded) {
                            UiSetTheme { Row(pane) { Catalog(settings, party, browsing) } }
                        } else {
                            Box(pane) {
                                SpatialScene(theme = { UiSetTheme { it() } }) {
                                    Row(Modifier.fillMaxSize()) { Catalog(settings, party, browsing) }
                                }
                            }
                        }
                        if (!embedded && video != null) {
                            Box(Modifier.weight(1f)) { app.QuestPlayback(video, settings) }
                        }
                    }
                    if (cinema != null && browsing) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            if (video == null) {
                                PlayerButton(ButtonAction("Leave cinema", { cinema.leaveRequested = true }))
                            } else {
                                PlayerButton(ButtonAction("Video", { cinema.browsing = false }))
                            }
                        }
                        BrowseGrip(cinema, "bottom")
                    }
                    if (!embedded) {
                        video?.remote?.current?.let { control ->
                            key(video) {
                                NowPlaying(control, split, { split = !split }) {
                                    video.resumeOnAttach = control.playing
                                    startActivity(
                                        Intent(this@LibraryActivity, CinemaActivity::class.java)
                                            .setAction(Intent.ACTION_MAIN)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                    transferring = true
                                    finishAndRemoveTask()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private var transferring = false

    override fun onDestroy() {
        if (::library.isInitialized && !embedded && isFinishing && !transferring) {
            app.closeLibrary()
        }
        super.onDestroy()
    }

    @Composable
    private fun RowScope.Catalog(
        settings: Settings,
        party: PartyModel?,
        browsing: Boolean,
    ) {
        val session = app.session
        val feedback = PlayerTheme.feedback
        var connected by library::connected
        var userName by library::userName
        var askAtLaunch by remember { mutableStateOf(session.askAtLaunch) }
        var switchServer by library::switchServer
        var storageId by library::storageId
        var cached by library::cached
        val actions = remember { HomeActions() }
        val downloads = app.downloads(storageId)
        val homePreferences = rememberHomePreferences(cached?.storageId ?: storageId)
        val activeParty = party?.takeIf { it.active }
        val partyLabel = party?.label
        val destinations =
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
        app.SaveLibraries(listOfNotNull(server))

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
                actions.whenConnected(server, cached) {
                    while (back.size > 1) back.removeAt(back.lastIndex)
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

                        destinations.lastIndex -> {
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
                PlaybackProgress(
                    applicationContext,
                    active.storageId,
                ).changeWatched(value) { active.setWatched(title, value) }
            }
        }
        LaunchedEffect(app.chooseVersion, server) {
            val id = app.chooseVersion ?: return@LaunchedEffect
            if (server != null && (back.last() as? Details)?.id != id) back.add(Details(id))
        }
        val route = back.last()
        if (browsing && route != PartyPage && (server != null || cached != null || route == Downloads)) {
            val selected =
                when (route) {
                    is Home, is ShelfPage -> PlayerIcons.Home
                    Library -> PlayerIcons.Library
                    Search -> PlayerIcons.Search
                    Downloads -> PlayerIcons.Download
                    Watchlist -> PlayerIcons.Bookmark
                    SettingsPage -> PlayerIcons.Settings
                    else -> null
                }
            HorizonRail(
                inline = embedded,
                tabs = if (server == null && route == Downloads) emptyList() else destinations,
                selected = selected,
                onSelect = select,
                onBack = if (back.size > 1) ({ back.removeAt(back.lastIndex) }) else null,
            )
        }
        // The spatial rail owns navigation even when Horizon places it inline.
        val tabs = emptyList<NavDestination>()
        NavDisplay(
            backStack = back,
            modifier = Modifier.weight(1f),
            onBack = {
                if (back.size > 1) {
                    feedback.play(Cue.Back)
                    back.removeAt(back.lastIndex)
                } else if (embedded && app.video != null) {
                    app.cinema?.browsing = false
                } else if (embedded) {
                    app.cinema?.leaveRequested = true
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
                            arrival = welcome.takeIf { freshLaunch || it.setup }
                            freshLaunch = false
                        }

                        if (server == null) {
                            CompositionLocalProvider(LocalViewModelStoreOwner provides library) {
                                OnboardingRoute(
                                    session,
                                    onLinkCode = { code ->
                                        val opening = app.linkCode == null && code != null
                                        app.linkCode = code
                                        // Horizon allows one immersive activity per process. Keep pairing in the
                                        // library window while a download is playing or Cinema is closing.
                                        if (opening && app.video == null && app.cinema == null) {
                                            startActivity(
                                                Intent(this@LibraryActivity, PairingActivity::class.java)
                                                    .setAction(Intent.ACTION_MAIN)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    },
                                    onConnect = { (active, name, welcome), choose ->
                                        arrive(welcome)
                                        userName = name
                                        switchServer = choose
                                        storageId = active.storageId
                                        app.artworkServer = active
                                        connected = active
                                        lifecycleScope.launch {
                                            syncBookmarks(applicationContext, active)
                                            app.downloads(active.storageId).refreshFiles(
                                                active.storageId,
                                                active::savedFile,
                                            )
                                        }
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
                        }
                        if (server != null || cached != null) {
                            HomeRoute(
                                server,
                                tabs,
                                0,
                                select,
                                arrival = arrival,
                                onOpen = { destination -> actions.whenConnected(server, cached) { open(destination) } },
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
                                onSeeAll = { hub ->
                                    actions.whenConnected(server, cached) { back.add(ShelfPage(hub.id, hub.name)) }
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
                        DownloadsRoute(downloads, tabs, 3, select, { session.server(storageId).sections() }) {
                            play(Video.Download(storageId, it, server))
                        }
                    }
                    if (server != null) {
                        entry<Library> { LibraryRoute(server, tabs, 1, select, open, watched) }
                        entry<Search> {
                            SearchRoute(server, tabs, 2, select, {
                                back.add(
                                    if (it.kind ==
                                        SearchGroup.Kind.Collection
                                    ) {
                                        Group(it.ids.single())
                                    } else {
                                        Found(it)
                                    },
                                )
                            }) { back.add(Details(it)) }
                        }
                        entry<Found> { route ->
                            SearchGroupRoute(
                                route.group,
                                "Plex",
                                { server.titles(route.group) },
                                { art, w, h -> server.artworkUrl(art, w, h).toString() },
                                onBack = { back.remove(route) },
                            ) { back.add(Details(it.id)) }
                        }
                        entry<Watchlist> { WatchlistRoute(server, tabs, 4, select, open) }
                        entry<ShelfPage> { route ->
                            val shelf = remember(server) { PlexShelf(server) }
                            ShelfRoute(
                                shelf,
                                Hub(route.id, route.name, emptyList()),
                                tabs,
                                select,
                                homePreferences,
                            ) { _, it -> open(it) }
                        }
                        entry<PartyPage> {
                            if (party != null) {
                                PartyRoute(party, settings.playback, {
                                    if (back.last() !=
                                        Library
                                    ) {
                                        back.add(Library)
                                    }
                                }) {
                                    if (back.last() == PartyPage) back.removeAt(back.lastIndex)
                                }
                            }
                        }
                        entry<SettingsPage> {
                            SettingsRoute(
                                app.settings,
                                tabs,
                                destinations.lastIndex,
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
                                    library.viewModelStore.clear()
                                    session.switchUser()
                                    back.clear()
                                    back.add(Home())
                                },
                                onDownloadNetworkChange = { downloads.updateNetworkPolicy() },
                                artwork = app.artwork,
                                showUpdates = false,
                                homeSettings = { close -> HomeSettings(homePreferences, close) },
                                onParty = ::openParty,
                            )
                        }
                        entry<Details> { route ->
                            DetailsRoute(
                                server,
                                route.id,
                                downloads,
                                remember(server) { PlexSaves(server) },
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
                                onOpenTitle = { back.add(Details(it.id)) },
                                onOpenShow = { back.add(Details(it.titleId, it.season)) },
                                onBack = { back.remove(route) },
                                onOpenPerson = { credit, title -> back.add(Person(credit, title)) },
                                onWatchChange = watched,
                                quality = settings.quality,
                                downloadQuality = settings.downloadQuality,
                                pickVersion = app.chooseVersion == route.id,
                                onPickVersion = { app.chooseVersion = null },
                                season = route.season,
                                onTogether =
                                    party?.takeIf { it.canInvite }?.let { model ->
                                        { title ->
                                            model.watchTogether(title)
                                            openParty()
                                        }
                                    },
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
                                back.add(Details(it.id))
                            }
                        }
                        entry<Group> { group ->
                            val advance = remember(app.advance) { NextInQueue(null).takeIf { app.advance == group.id } }
                            CollectionRoute(
                                server,
                                group.id,
                                settings.quality,
                                open,
                                onPlay = { id, part, ms, details, _ ->
                                    play(Video.Stream(server, id, PlayerStart(part, ms), details, group = group.id))
                                },
                                advance = advance,
                                onAdvance = { app.advance = null },
                                onBack = { back.remove(group) },
                                downloads =
                                    GroupDownloads(
                                        downloads,
                                        remember(server) { PlexSaves(server) },
                                        settings.downloadQuality,
                                    ),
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
