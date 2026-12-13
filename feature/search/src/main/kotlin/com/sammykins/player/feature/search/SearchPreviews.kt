package com.sammykins.player.feature.search

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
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
) {
    PlayerTheme(profile = profile, input = input) {
        SearchScreen(
            state,
            listOf(NavDestination("Library", PlayerIcons.Library), NavDestination("Search", PlayerIcons.Search)),
            selected = 1,
            onSelect = {},
            editing = editing,
            onEditing = {},
            onQuery = {},
            onRetry = {},
            restore = null,
            voice = {},
            onOpenTitle = {},
        )
    }
}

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

@Preview(widthDp = 320, heightDp = 640, fontScale = 1.6f)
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
