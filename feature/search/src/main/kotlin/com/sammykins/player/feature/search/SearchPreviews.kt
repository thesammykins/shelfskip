package com.sammykins.player.feature.search

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

private val sampleResults =
    SearchState.Results(
        "Signal",
        listOf(
            Title("1", "After the Signal", 0, 0, TitleKind.Movie(2025)),
            Title("2", "Signal Fire", 0, 0, TitleKind.Movie(2023)),
            Title("3", "The Signal Room", 0, 0, TitleKind.Show(2024)),
            Title("4", "The Last Signal", 0, 0, TitleKind.Episode("The Far Shore", 2, 4)),
        ),
    )

@Composable
private fun SearchPreview(
    state: SearchState,
    profile: DisplayProfile = DisplayProfile.Tv,
    editing: Boolean = false,
    input: Input = Input.Remote,
    servers: ServerFilter? = null,
) {
    PlayerTheme(profile = profile, input = input) {
        SearchScreen(
            state,
            listOf(
                NavDestination("Home", PlayerIcons.Home),
                NavDestination("Library", PlayerIcons.Library),
                NavDestination("Search", PlayerIcons.Search),
                NavDestination("Downloads", PlayerIcons.Download),
                NavDestination("Profiles", PlayerIcons.Account),
                NavDestination("Settings", PlayerIcons.Settings),
            ),
            selected = 2,
            onSelect = {},
            editing = editing,
            onEditing = {},
            onQuery = {},
            onRetry = {},
            restore = null,
            voice = {},
            servers = servers,
            onOpenTitle = {},
        )
    }
}

@Preview(widthDp = 320, heightDp = 640, fontScale = 2f)
@Preview(widthDp = 390, heightDp = 820)
@Composable
private fun SharedSearchPreview() {
    val machines = mapOf("a" to "Studio", "b" to "Loft")
    val title = sampleResults.titles.first()
    SearchPreview(
        sampleResults.copy(titles = machines.map { (id, name) -> title.copy(source = CatalogSource(id, name)) }),
        input = Input.Touch,
        servers = ServerFilter(machines, null, {}, emptyList(), {}, true, false),
    )
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PartialSearchPreview() =
    SearchPreview(
        sampleResults.copy(titles = listOf(sampleResults.titles.first().copy(source = CatalogSource("b", "Loft")))),
        servers =
            ServerFilter(
                mapOf("a" to "Studio", "b" to "Loft"),
                null,
                {},
                listOf("Studio is offline"),
                {},
                true,
                false,
            ),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchPromptPreview() = SearchPreview(SearchState.Prompt)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchLoadingPreview() = SearchPreview(SearchState.Loading("Signal"))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchEmptyPreview() = SearchPreview(SearchState.Empty("Orbits"))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchErrorPreview() = SearchPreview(SearchState.Error("Signal"))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchResultsPreview() = SearchPreview(sampleResults)

@Preview(widthDp = 320, heightDp = 640)
@Preview(widthDp = 320, heightDp = 640, fontScale = 1.6f)
@Preview(widthDp = 320, heightDp = 640, fontScale = 2f)
@Preview(widthDp = 360, heightDp = 720)
@Composable
private fun SearchPhonePreview() = SearchPreview(sampleResults, input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchEditingPreview() = SearchPreview(sampleResults, editing = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchProjectorPreview() = SearchPreview(sampleResults, DisplayProfile.Projector)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SearchGlassesPreview() = SearchPreview(sampleResults, DisplayProfile.Glasses)
