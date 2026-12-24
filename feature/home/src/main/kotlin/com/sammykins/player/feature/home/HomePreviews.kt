package com.sammykins.player.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexChannelId
import java.time.Instant

// Made-up titles: no names from a real library.
private val sampleHubs =
    listOf(
        Hub(
            "continueWatching",
            "Continue Watching",
            listOf(
                Title(
                    "1",
                    "Low Tide",
                    6_720_000,
                    4_300_000,
                    TitleKind.Movie(2025),
                    "A lighthouse keeper on a failing island counts down the last season before the light goes dark.",
                ),
                Title("2", "The Pass", 2_880_000, 550_000, TitleKind.Episode("Northbound", 1, 4)),
                Title("3", "Signal Fire", 7_620_000, 6_170_000, TitleKind.Movie(2026)),
                Title("4", "Glasshouse", 6_300_000, 2_100_000, TitleKind.Movie(2024)),
                Title("5", "Night Ferry", 2_700_000, 900_000, TitleKind.Episode("Harbour Lights", 2, 7)),
                Title("6", "Paper Kites", 5_400_000, 3_000_000, TitleKind.Movie(2023)),
            ),
        ),
        Hub(
            "movie.recentlyadded",
            "Recently Added Movies",
            listOf("Kestrel", "Saltwater Hymn", "Velvet Hour", "Fieldwork", "Small Orbits", "Dust Choir", "Quiet Hours")
                .mapIndexed { index, name -> Title("m$index", name, 6_000_000, 0, TitleKind.Movie(2026 - index)) },
        ),
    )

// Focus rests on a playlist, so its hero and card show; a collection and a season sit beside it.
private val playlistHubs =
    sampleHubs +
        Hub(
            "home.playlists",
            "Playlists",
            listOf(
                Title("p1", "Rainy Sunday", 15_900_000, 0, TitleKind.Playlist(6)),
                Title("c1", "The Transit Saga", 0, 0, TitleKind.Collection(5)),
                Title("s1", "Season 2", 0, 0, TitleKind.Season("Northbound", 2, "show1")),
            ),
        )

internal class LayoutProvider : PreviewParameterProvider<Layout> {
    override val values = Layout.entries.asSequence()
}

private val sampleDestinations =
    listOf(
        NavDestination("Home", PlayerIcons.Home),
        NavDestination("Library", PlayerIcons.Library),
        NavDestination("Search", PlayerIcons.Search),
        NavDestination("Downloads", PlayerIcons.Download),
        NavDestination("Profiles", PlayerIcons.Account),
        NavDestination("Settings", PlayerIcons.Settings),
    )

internal data class HomeScene(
    val profile: DisplayProfile,
    val layout: Layout,
)

internal class HomeSceneProvider : PreviewParameterProvider<HomeScene> {
    override val values = DisplayProfile.entries.asSequence().flatMap { p -> Layout.entries.map { HomeScene(p, it) } }
}

@Composable
private fun HomePreview(
    state: HomeState,
    profile: DisplayProfile = DisplayProfile.Tv,
    layout: Layout = Layout.Backdrop,
    restore: ShelfPosition? = null,
    input: Input = Input.Remote,
    servers: ServerFilter? = null,
    grid: Boolean = false,
    live: LiveShelf? = null,
    destinations: List<NavDestination> = sampleDestinations,
) {
    PlayerTheme(profile = profile, layout = layout, input = input) {
        HomeScreen(
            state = state.withLive(live),
            live = live,
            destinations = destinations,
            selected = 0,
            onSelect = {},
            onRetry = {},
            restore = restore,
            servers = servers,
            artwork = { _, _, _ -> null },
            onOpenTitle = { _, _ -> },
            onResume = { _, _ -> },
            onSeeAll = { _, _ -> },
            grid = grid,
        )
    }
}

private val machines = mapOf("a" to "Studio", "b" to "Loft")
private val sharedHome =
    HomeState.Hubs(
        sampleHubs.map { hub ->
            val title = hub.titles.first()
            hub.copy(
                titles =
                    machines.map { (id, name) ->
                        val offset = if (id == "a") title.offsetMs else title.offsetMs / 2
                        title.copy(source = CatalogSource(id, name), offsetMs = offset)
                    },
            )
        },
    )
private val allServers = ServerFilter(machines, null, {}, emptyList(), {}, true, false)

@Preview(device = "id:tv_1080p")
@Composable
private fun SharedHomePreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = HomePreview(sharedHome, scene.profile, scene.layout, servers = allServers)

@Preview(device = "id:pixel_9")
@Composable
private fun SharedPhonePreview() = HomePreview(sharedHome, input = Input.Touch, servers = allServers)

@Preview(widthDp = 360, heightDp = 740)
@Composable
private fun OfflineSelectionPreview() =
    HomePreview(
        HomeState.Empty,
        input = Input.Touch,
        servers = ServerFilter(machines, "a", {}, listOf("Studio is offline"), {}, false, false),
    )

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeHubsPreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = HomePreview(HomeState.Hubs(sampleHubs), scene.profile, scene.layout)

private val airingAt = Instant.ofEpochSecond(1_767_640_320)

private fun sampleChannels(listed: Boolean = true): LiveShelf {
    val shows = mapOf("Coral" to "Estuary", "Range" to "The Coast Road and Everything Beyond It")
    val channels =
        shows.keys.mapIndexed { i, name -> LiveChannel(PlexChannelId("a", 1, name), listOf("71", "83")[i], name) }
    val programmes =
        channels.associate {
            it.key to
                Programme(it.id, "p", shows.getValue(it.name), airingAt.minusSeconds(720), airingAt.plusSeconds(1080))
        }
    return LiveShelf(channels, { airingAt }, { programmes[it].takeIf { listed } }) {}
}

private val pinnedDestinations =
    sampleDestinations.toMutableList().apply {
        add(3, NavDestination("Live TV", PlayerIcons.LiveTv, pinned = true, onPin = {}))
    }

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeLivePreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = HomePreview(
    HomeState.Hubs(sampleHubs),
    scene.profile,
    scene.layout,
    restore = ShelfPosition(LIVE_TV, "a/1/Coral", 0),
    live = sampleChannels(),
    destinations = pinnedDestinations,
)

@Preview(device = "id:pixel_9")
@Preview(widthDp = 360, heightDp = 720, fontScale = 1.6f)
@Composable
private fun HomeLivePhonePreview() =
    HomePreview(
        HomeState.Empty,
        input = Input.Touch,
        live = sampleChannels(),
        destinations = pinnedDestinations,
    )

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeLiveUnlistedPreview() = HomePreview(HomeState.Empty, live = sampleChannels(listed = false))

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeWatchlistPreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = HomePreview(
    HomeState.Hubs(listOf(sampleHubs.first(), Hub("account.watchlist", "Watchlist", sampleHubs.last().titles))),
    scene.profile,
    scene.layout,
    restore = ShelfPosition(WATCHLIST, "m0", 0),
)

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeContinueWatchingPreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = HomePreview(HomeState.Hubs(sampleHubs.take(1)), scene.profile, scene.layout)

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeLoadingPreview() = HomePreview(HomeState.Loading)

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeErrorPreview() = HomePreview(HomeState.Error)

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeEmptyPreview() = HomePreview(HomeState.Empty)

@Preview(device = "id:tv_1080p")
@Composable
private fun HomePlaylistsPreview(
    @PreviewParameter(LayoutProvider::class) layout: Layout,
) = HomePreview(HomeState.Hubs(playlistHubs), layout = layout, restore = ShelfPosition("home.playlists", "p1", 0))

private val jellyfinHubs =
    listOf(
        Hub(
            NEXT_UP,
            "Next Up",
            listOf("Northbound", "Harbour Lights").mapIndexed { i, show ->
                Title("n$i", "The Crossing", 2_700_000, 0, TitleKind.Episode(show, 1, i + 2))
            },
        ),
        sampleHubs.last().copy(name = "Movies", order = "Recently added", more = true),
    )
private val seeAll = ShelfPosition(jellyfinHubs.last().id, SEE_ALL, 0)

@Preview(device = "id:tv_1080p")
@Composable
private fun HomeSeeAllPreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = HomePreview(HomeState.Hubs(jellyfinHubs), scene.profile, scene.layout, restore = seeAll)

@Preview(device = "id:pixel_9")
@Composable
private fun HomeSeeAllPhonePreview() = HomePreview(HomeState.Hubs(jellyfinHubs), restore = seeAll, input = Input.Touch)

@Preview(device = "id:pixel_9_pro_fold")
@Composable
private fun HomeSeeAllFoldPreview() = HomePreview(HomeState.Hubs(jellyfinHubs), restore = seeAll, input = Input.Touch)

@Preview(device = "id:tv_1080p")
@Composable
private fun ShelfPagePreview() = HomePreview(HomeState.Hubs(jellyfinHubs.takeLast(1)), grid = true)

@Preview(device = "id:pixel_9")
@Composable
private fun ShelfPagePhonePreview() =
    HomePreview(HomeState.Hubs(jellyfinHubs.takeLast(1)), input = Input.Touch, grid = true)

@Preview(device = "id:pixel_9")
@Composable
private fun HomePhonePreview() = HomePreview(HomeState.Hubs(playlistHubs), input = Input.Touch)

@Preview(widthDp = 360, heightDp = 720, fontScale = 1.6f)
@Composable
private fun HomeLargeTextPreview() =
    HomePreview(HomeState.Hubs(sampleHubs), restore = ShelfPosition(CONTINUE_WATCHING, "2", 1), input = Input.Touch)

@Preview(device = "id:pixel_9_pro_fold")
@Composable
private fun HomeFoldOpenPreview() = HomePreview(HomeState.Hubs(playlistHubs), input = Input.Touch)

@Preview(widthDp = 360, heightDp = 650)
@Preview(widthDp = 360, heightDp = 650, fontScale = 1.6f)
@Preview(device = "id:pixel_9_pro_fold")
@Composable
private fun HomeSettingsPreview() = ShelfEditor(DisplayProfile.Tv, Input.Touch)

@Preview(widthDp = 360, heightDp = 650)
@Composable
private fun JellyfinSettingsPreview() = ShelfEditor(DisplayProfile.Tv, Input.Touch, "films")

@Preview(device = "id:tv_1080p")
@Composable
private fun JellyfinSettingsTvPreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) {
    if (scene.layout == Layout.Backdrop) ShelfEditor(scene.profile, Input.Remote, "films")
}

@Composable
private fun ShelfEditor(
    profile: DisplayProfile,
    input: Input,
    library: String? = null,
) = DialogPreview(profile = profile, input = input) {
    val preferences =
        remember {
            val hidden = Shelf("shows", visible = false, order = ShelfOrder.Unwatched)
            HomePreferences(HomeLayout(menu = true, shelves = mapOf(hidden.id to hidden))) {}.apply {
                val libraries = listOf("films" to "Films", "shows" to "Shows", "kids" to "Kids")
                discover(
                    if (library ==
                        null
                    ) {
                        playlistHubs.withLive(sampleChannels())
                    } else {
                        libraries.map { (id, name) -> Hub(id, name, emptyList()) }
                    },
                )
            }
        }
    HomeSettings(preferences, {}, library != null, library ?: CONTINUE_WATCHING)
}

@Preview(device = "id:tv_1080p")
@Composable
private fun CustomHomePreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = CustomHome(scene, Input.Remote)

@Preview(device = "id:pixel_9")
@Composable
private fun CustomPhonePreview() = CustomHome(HomeScene(DisplayProfile.Tv, Layout.Backdrop), Input.Touch)

@Preview(device = "id:tv_1080p")
@Composable
private fun WatchlistDestinationPreview(
    @PreviewParameter(HomeSceneProvider::class) scene: HomeScene,
) = CustomHome(scene, Input.Remote, watchlist = true)

@Composable
private fun CustomHome(
    scene: HomeScene,
    input: Input,
    watchlist: Boolean = false,
) {
    val movies = sampleHubs.last().id
    val layout =
        HomeLayout(
            menu = true,
            shelves =
                listOf(
                    Shelf(movies, wide = true, limit = 5),
                    Shelf(CONTINUE_WATCHING, wide = false),
                ).associateBy { it.id },
            order = listOf(movies, CONTINUE_WATCHING),
        )
    val hubs =
        if (watchlist) {
            listOf(
                Hub(WATCHLIST, "Watchlist", sampleHubs.last().titles),
            )
        } else {
            layout.display(sampleHubs)
        }
    PlayerTheme(profile = scene.profile, layout = scene.layout, input = input) {
        HomeScreen(
            state = HomeState.Hubs(hubs),
            layout = layout,
            destinations =
                sampleDestinations.toMutableList().apply {
                    add(
                        4,
                        NavDestination("Watchlist", PlayerIcons.Bookmark),
                    )
                },
            selected = if (watchlist) 4 else 0,
            grid = watchlist,
            onSelect = {},
            onRetry = {},
            restore = null,
            artwork = { _, _, _ -> null },
            onOpenTitle = { _, _ -> },
            onResume = { _, _ -> },
        )
    }
}
