package com.sammykins.player.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PreviewDestinations
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.EpisodeCounts
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

private val sampleSections =
    listOf(LibrarySection("1", "Movies", SectionKind.Movies), LibrarySection("2", "TV shows", SectionKind.Shows))
private val sampleTitles =
    listOf(
        "The Last Transit",
        "After the Signal",
        "Night Current",
        "A Map of the Coast",
        "The Second Orbit",
        "The Far Shore",
        "Quiet Hours",
    ).mapIndexed {
        index,
        name,
        ->
        Title(
            "$index",
            name,
            6_000_000,
            if (index ==
                0
            ) {
                2_400_000
            } else {
                0
            },
            TitleKind.Movie(2024 - index),
            watched = index == 1,
        )
    }

private fun browse(page: LibraryState.Page) = LibraryState.Browse(sampleSections, sampleSections.first(), page)

private val shows =
    sampleTitles
        .mapIndexed { index, title ->
            val left = listOf(4, 0, 38, null, 997, 1, 5)[index]
            val total = listOf(10, 7, 38, 24, 1200, 6, null)[index]
            title.copy(kind = TitleKind.Show(2024 - index), episodeCounts = EpisodeCounts.of(total, left))
        }.let {
            LibraryState.Browse(
                sampleSections,
                sampleSections.last(),
                LibraryState.Page.Titles(it, LibraryState.More.End),
                LibraryQuery(LibrarySort.Released),
            )
        }

@Composable
private fun LibraryPreview(
    state: LibraryState,
    profile: DisplayProfile = DisplayProfile.Tv,
    input: Input = Input.Remote,
    servers: ServerFilter? = null,
    list: Boolean = false,
) {
    PlayerTheme(
        profile = profile,
        input = input,
        backButton = profile == DisplayProfile.Glasses && input == Input.Touch,
    ) {
        LibraryScreen(
            state,
            PreviewDestinations,
            selected = 1,
            onSelect = {},
            onSection = {},
            onViewport = { _, _ -> },
            onMore = {},
            onRetry = {},
            restore = null,
            servers = servers,
            list = list,
            onOpenTitle = {},
        )
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryListPreview() = LibraryPreview(shows, list = true)

@Preview(widthDp = 960, heightDp = 600)
@Composable
private fun LibraryHeadsetPreview() = LibraryPreview(shows, DisplayProfile.Glasses, Input.Touch)

@Preview(widthDp = 360, heightDp = 760)
@Preview(widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
private fun LibraryShowsPreview() = LibraryPreview(shows, input = Input.Touch)

@Preview(widthDp = 320, heightDp = 640, fontScale = 2f)
@Preview(widthDp = 390, heightDp = 820)
@Composable
private fun FilteredLibraryPreview() =
    LibraryPreview(
        browse(
            LibraryState.Page.Titles(
                sampleTitles.map {
                    it.copy(source = CatalogSource("b", "Loft"))
                },
                LibraryState.More.End,
            ),
        ),
        input = Input.Touch,
        servers = ServerFilter(mapOf("a" to "Studio", "b" to "Loft"), "b", {}, emptyMap(), {}, true, false),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryLoadingPreview() = LibraryPreview(LibraryState.Loading)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryErrorPreview() = LibraryPreview(LibraryState.Error)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryNoSectionsPreview() = LibraryPreview(LibraryState.NoLibraries)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibrarySectionLoadingPreview() = LibraryPreview(browse(LibraryState.Page.Loading))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibrarySectionErrorPreview() = LibraryPreview(browse(LibraryState.Page.Error))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibrarySectionEmptyPreview() = LibraryPreview(browse(LibraryState.Page.Empty))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryTitlesPreview() =
    LibraryPreview(browse(LibraryState.Page.Titles(sampleTitles, LibraryState.More.End)))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryMorePreview() =
    LibraryPreview(browse(LibraryState.Page.Titles(sampleTitles.take(3), LibraryState.More.Available(60))))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryMoreLoadingPreview() =
    LibraryPreview(browse(LibraryState.Page.Titles(sampleTitles.take(3), LibraryState.More.Loading(60))))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryMoreErrorPreview() =
    LibraryPreview(browse(LibraryState.Page.Titles(sampleTitles.take(3), LibraryState.More.Error(60))))

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryProjectorPreview() =
    LibraryPreview(browse(LibraryState.Page.Titles(sampleTitles, LibraryState.More.End)), DisplayProfile.Projector)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LibraryGlassesPreview() =
    LibraryPreview(browse(LibraryState.Page.Titles(sampleTitles, LibraryState.More.End)), DisplayProfile.Glasses)

@Preview(widthDp = 360, heightDp = 760)
@Preview(widthDp = 320, heightDp = 640)
@Preview(widthDp = 320, heightDp = 640, fontScale = 1.6f)
@Preview(widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
private fun LibraryPhonePreview() =
    LibraryPreview(
        browse(
            LibraryState.Page.Titles(sampleTitles, LibraryState.More.End),
        ).copy(query = LibraryQuery(LibrarySort.LastWatched, hdr = true)),
        input = Input.Touch,
    )

@Preview(widthDp = 320, heightDp = 480)
@Composable
private fun FiltersPreview() =
    DialogPreview {
        FilterOptions(LibraryQuery(unwatched = true), {}, {}, {})
    }
