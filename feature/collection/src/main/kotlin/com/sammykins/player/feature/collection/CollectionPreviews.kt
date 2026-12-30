package com.sammykins.player.feature.collection

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.model.EpisodeCounts
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleGroup
import com.sammykins.player.model.TitleKind

private val films =
    listOf("The Last Transit", "After the Signal", "Night Current", "A Map of the Coast", "The Second Orbit")
        .mapIndexed { index, name ->
            Title("$index", name, 6_600_000, 0, TitleKind.Movie(2018 + index), watched = index == 0)
        }

private val collection =
    TitleGroup(
        Title(
            "c",
            "The Transit Saga",
            0,
            0,
            TitleKind.Collection(films.size),
            summary = "Five films following one crew across the outer colonies.",
        ),
        films,
    )

private val shows =
    TitleGroup(
        Title("s", "Comfort Shows", 0, 0, TitleKind.Collection(3)),
        listOf(
            Title("s0", "Quiet Hours", 0, 0, TitleKind.Show(2010), episodeCounts = EpisodeCounts.of(12, 4)),
            Title("s1", "The Far Shore", 0, 0, TitleKind.Show(2011)),
            Title(
                "s2",
                "Season 2",
                0,
                0,
                TitleKind.Season("Harbour Lights", 2, "h"),
                episodeCounts = EpisodeCounts.of(8, 1),
            ),
        ),
    )

private val playlist =
    TitleGroup(
        Title("p", "Rainy Sunday", 0, 0, TitleKind.Playlist(3)),
        listOf(
            Title("e1", "Pilot", 2_700_000, 900_000, TitleKind.Episode("Quiet Hours", 1, 1)),
            films[2],
            films[3],
        ),
    )

@Composable
private fun CollectionPreview(
    state: CollectionState,
    profile: DisplayProfile = DisplayProfile.Tv,
    input: Input = Input.Remote,
) {
    PlayerTheme(profile = profile, input = input) {
        CollectionScreen(state, restore = null, onRetry = {}, onBack = {}, onPlay = {}, artwork = {
            _,
            _,
            _,
            ->
            null
        }, onOpen = {})
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionFilmsPreview() = CollectionPreview(CollectionState.Ready(collection))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionShowsPreview() = CollectionPreview(CollectionState.Ready(shows))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionPlaylistPreview() = CollectionPreview(CollectionState.Ready(playlist))

@Preview(widthDp = 360, heightDp = 760)
@Preview(widthDp = 320, heightDp = 640, fontScale = 1.6f)
@Composable
private fun PlaylistPhonePreview() = CollectionPreview(CollectionState.Ready(playlist), input = Input.Touch)

@Preview(widthDp = 411, heightDp = 640)
@Composable
private fun CollectionPhonePreview() = CollectionPreview(CollectionState.Ready(collection), input = Input.Touch)

@Preview(widthDp = 411, heightDp = 640)
@Composable
private fun CollectionPhoneLoadingPreview() = CollectionPreview(CollectionState.Loading, input = Input.Touch)

@Preview(widthDp = 411, heightDp = 640)
@Composable
private fun CollectionPhoneErrorPreview() = CollectionPreview(CollectionState.Error, input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionEmptyPreview() =
    CollectionPreview(CollectionState.Ready(TitleGroup(Title("x", "Empty", 0, 0, TitleKind.Playlist(0)), emptyList())))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionStartingPreview() = CollectionPreview(CollectionState.Ready(collection, starting = true))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionLoadingPreview() = CollectionPreview(CollectionState.Loading)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionErrorPreview() = CollectionPreview(CollectionState.Error)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionProjectorPreview() =
    CollectionPreview(CollectionState.Ready(collection), DisplayProfile.Projector)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CollectionGlassesPreview() = CollectionPreview(CollectionState.Ready(collection), DisplayProfile.Glasses)
