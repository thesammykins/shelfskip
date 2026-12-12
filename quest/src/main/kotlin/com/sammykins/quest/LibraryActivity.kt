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
import com.sammykins.player.feature.player.PlayerStart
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

private class Details(
    val id: String,
    val season: Int? = null,
)

private class Group(
    val id: String,
)

private class Person(
    val credit: Credit,
)

class LibraryActivity : ComponentActivity() {
    private val app get() = application as QuestApplication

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val settings by app.settings.values.collectAsState(Settings())
            PlayerTheme(input = Input.Touch, panelTheme = settings.theme) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Box(Modifier.weight(1f)) { Catalog(settings) }
                    val video = app.video
                    video?.remote?.current?.let { control ->
                        key(video) {
                            NowPlaying(control.title, control.playing, control.toggle, ::showVideo, control.close)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Catalog(settings: Settings) {
        val session = app.session
        var userName by remember { mutableStateOf("") }
        var askAtLaunch by remember { mutableStateOf(session.askAtLaunch) }
        var connected by remember { mutableStateOf<PlexServer?>(null) }
        var switchServer by remember { mutableStateOf<(() -> Unit)?>(null) }
        var storageId by remember { mutableStateOf("") }
        var cached by remember { mutableStateOf<HomeSnapshot?>(null) }
        var pending by remember { mutableStateOf<((PlexServer) -> Unit)?>(null) }
        val back = remember { mutableStateListOf<Any>(Home()) }
        val downloads = app.downloads(storageId)
        val homePreferences = rememberHomePreferences(cached?.storageId ?: storageId)
        val tabs =
            remember(homePreferences.showWatchlist) {
                buildList {
                    add(NavDestination("Home", PlayerIcons.Home))
                    add(NavDestination("Library", PlayerIcons.Library))
                    add(NavDestination("Search", PlayerIcons.Search))
                    add(NavDestination("Downloads", PlayerIcons.Download))
                    if (homePreferences.showWatchlist) add(NavDestination("Watchlist", PlayerIcons.Bookmark))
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
            pending = null
        }
        val open: (Destination) -> Unit = {
            when (it) {
                is Destination.Details -> back.add(Details(it.titleId, it.season))
                is Destination.Group -> back.add(Group(it.groupId))
            }
        }
        val whenConnected: ((PlexServer) -> Unit) -> Unit = { action ->
            if (server == null) pending = action else action(server)
        }
        val select: (Int) -> Unit = { index ->
            if (server == null && back.last() == Downloads) {
                if (index != 3) back.removeAt(back.lastIndex)
            } else {
                whenConnected {
                    if (back.size > 1) back.removeAt(back.lastIndex)
                    when (index) {
                        1 -> back.add(Library)
                        2 -> back.add(Search)
                        3 -> back.add(Downloads)
                        tabs.lastIndex -> back.add(SettingsPage)
                        4 -> back.add(Watchlist)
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
            onBack = { if (back.size > 1) back.removeAt(back.lastIndex) else finish() },
            entryDecorators =
                listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
            entryProvider =
                entryProvider {
                    entry<Home> {
                        if (server == null) {
                            OnboardingRoute(
                                session,
                                onConnect = { active, name, choose ->
                                    userName = name
                                    switchServer = choose
                                    storageId = active.storageId
                                    app.artworkServer = active
                                    connected = active
                                    lifecycleScope.launch { syncBookmarks(applicationContext, active) }
                                    pending?.invoke(active)
                                    pending = null
                                    cached = null
                                },
                                onDownloads = {
                                    storageId = it
                                    back.add(Downloads)
                                },
                                onCachedHome = {
                                    cached = it
                                    if (it == null) pending = null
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
                                onOpen = { destination -> whenConnected { open(destination) } },
                                onResume = { title ->
                                    whenConnected {
                                        play(
                                            Video.Stream(
                                                it,
                                                title.id,
                                                resumeGuid = title.guid,
                                                resumeOffset = title.offsetMs,
                                            ),
                                        )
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
                                    play(Video.Stream(server, id, PlayerStart(part, ms), details))
                                },
                                onOpenTitle = { back.add(Details(it)) },
                                onOpenPerson = { back.add(Person(it)) },
                                onWatchChange = watched,
                                quality = settings.quality,
                                downloadQuality = settings.downloadQuality,
                                pickVersion = app.chooseVersion == route.id,
                                onPickVersion = { app.chooseVersion = null },
                                season = route.season,
                                onPlayExtra = { play(Video.Extra(server, it)) },
                            )
                        }
                        entry<Person> { route ->
                            val person = route.credit
                            PersonRoute(server, person.name, person.job, person.id) { back.add(Details(it)) }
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
                            )
                        }
                    }
                },
        )
    }
}
