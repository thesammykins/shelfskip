package com.sammykins.player.feature.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.model.DownloadQuality

private const val TV = "id:tv_1080p"

private class ProfileProvider : PreviewParameterProvider<DisplayProfile> {
    override val values = DisplayProfile.entries.asSequence()
}

/** A stand-in poster: a diagonal gradient, so the scheme and the blurred art follow it. */
private fun poster(
    from: Color,
    to: Color,
): ImageBitmap {
    val bitmap = ImageBitmap(160, 90)
    CanvasDrawScope().draw(
        Density(1f),
        LayoutDirection.Ltr,
        androidx.compose.ui.graphics
            .Canvas(bitmap),
        Size(160f, 90f),
    ) {
        drawRect(Brush.linearGradient(listOf(from, to), Offset.Zero, Offset(160f, 90f)))
    }
    return bitmap
}

private val Rows =
    listOf(
        DownloadRow(1, "Low Tide", 41_600_000_000, RowStatus.Ready, poster(Color(0xFFE0A070), Color(0xFF203A58))),
        DownloadRow(
            2,
            "Northbound · S1 E1",
            1_550_000_000,
            RowStatus.Ready,
            poster(Color(0xFF5A8FC4), Color(0xFF101820)),
            DownloadQuality.HD,
        ),
        DownloadRow(
            3,
            "Signal Fire",
            15_100_000_000,
            RowStatus.Downloading(0.42f),
            poster(Color(0xFFC4572A), Color(0xFF2A1010)),
        ),
        DownloadRow(4, "Velvet Hour", 22_300_000_000, RowStatus.Queued, poster(Color(0xFF8E3E8E), Color(0xFF181020))),
        DownloadRow(
            6,
            "Night Ferry",
            12_400_000_000,
            RowStatus.Paused(0.18f),
            poster(Color(0xFF2F6E8E), Color(0xFF0C1620)),
        ),
        DownloadRow(
            5,
            "Fieldwork",
            9_800_000_000,
            RowStatus.Failed(FailureReason.NotEnoughSpace),
            poster(Color(0xFF3E8E4F), Color(0xFF102014)),
        ),
    )

// Saved out of order on purpose: grouped() puts episode 2 before 10, Specials after season 2,
// and the episode saved before numbers were kept after the numbered ones.
private val Shows =
    run {
        val art = poster(Color(0xFF5A8FC4), Color(0xFF101820))

        fun episode(
            id: Int,
            name: String,
            season: Int?,
            number: Int?,
            status: RowStatus = RowStatus.Ready,
            viewing: Viewing = Viewing.Unwatched,
        ) = DownloadRow(
            id,
            name,
            1_550_000_000,
            status,
            art,
            episode = EpisodeOf("show", "Northbound", season, number),
            viewing = viewing,
        )
        listOf(
            DownloadRow(
                1,
                "Low Tide",
                41_600_000_000,
                RowStatus.Ready,
                poster(Color(0xFFE0A070), Color(0xFF203A58)),
                viewing = Viewing.Watched,
            ),
            episode(2, "Ice Road", 1, 10),
            episode(3, "Thaw", 2, 1, RowStatus.Downloading(0.42f), Viewing.InProgress(0.3f, 1_800_000)),
            episode(4, "The Crossing", 1, 2, viewing = Viewing.InProgress(0.65f, 900_000)),
            episode(5, "Behind the Ice", 0, 1),
            episode(6, "Whiteout", 1, null),
            episode(7, "Departure", 1, 1, viewing = Viewing.Watched),
        ).grouped()
    }

private val InternalStorage =
    Storage("Internal storage", downloadsBytes = 49_000_000_000, otherBytes = 9_000_000_000, freeBytes = 54_000_000_000)

@Composable
private fun Preview(
    profile: DisplayProfile,
    state: DownloadsState,
    layout: Layout = Layout.Backdrop,
    input: Input = Input.Remote,
    revealedKey: String? = null,
) {
    PlayerTheme(profile = profile, layout = layout, input = input) {
        DownloadsScreen(
            state = state,
            destinations =
                listOf(
                    NavDestination("Downloads", PlayerIcons.Download),
                    NavDestination("Settings", PlayerIcons.Settings),
                ),
            selected = 0,
            onSelect = {},
            onRowClick = {},
            onDeleteClick = { _, _ -> },
            onCancelDelete = {},
            actions = remember(revealedKey) { DeleteActions {}.apply { revealed = revealedKey } },
        )
    }
}

@Preview(device = TV)
@Composable
private fun DownloadsListPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(profile, DownloadsState.Ready(Rows, listOf(InternalStorage), offline = false))
}

@Preview(device = TV)
@Composable
private fun ShowsPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(profile, DownloadsState.Ready(Shows, listOf(InternalStorage), offline = false))
}

@Preview(device = TV)
@Composable
private fun RefusedPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    val refused = Rows[1].copy(status = RowStatus.Failed(FailureReason.ConversionRefused))
    Preview(profile, DownloadsState.Ready(listOf(refused), listOf(InternalStorage), offline = false))
}

@Preview(widthDp = 360, heightDp = 800)
@Composable
private fun MeteredPhonePreview() {
    val waiting = Rows[3].copy(status = RowStatus.WaitingForUnmetered)
    Preview(
        DisplayProfile.Tv,
        DownloadsState.Ready(listOf(waiting), listOf(InternalStorage), offline = false),
        input = Input.Touch,
    )
}

@Preview(widthDp = 1280, heightDp = 800)
@Composable
private fun TabletPreview() =
    Preview(
        DisplayProfile.Tv,
        DownloadsState.Ready(Rows, listOf(InternalStorage), offline = false),
        input = Input.Touch,
    )

@Preview(widthDp = 360, heightDp = 740)
@Preview(widthDp = 320, heightDp = 720, fontScale = 1.6f)
@Preview(widthDp = 1000, heightDp = 640)
@Composable
private fun ConfirmTouchPreview() =
    DialogPreview(input = Input.Touch) {
        DeleteConfirmation(Rows.first().removal(), {}, {})
    }

@Preview(widthDp = 360, heightDp = 800)
@Composable
private fun ShowsTouchPreview() =
    Preview(DisplayProfile.Tv, DownloadsState.Ready(Shows, listOf(InternalStorage), false), input = Input.Touch)

@Preview(widthDp = 360, heightDp = 800)
@Composable
private fun RemovalFailurePreview() =
    Preview(
        DisplayProfile.Tv,
        DownloadsState.Ready(Shows, listOf(InternalStorage), false, removalFailures = 1),
        input = Input.Touch,
    )

@Preview(widthDp = 360, heightDp = 800)
@Composable
private fun RevealedPreview() =
    Preview(
        DisplayProfile.Tv,
        DownloadsState.Ready(Shows, listOf(InternalStorage), false),
        input = Input.Touch,
        revealedKey = "Ready offline:null:show",
    )

@Preview(widthDp = 360, heightDp = 800)
@Preview(widthDp = 320, heightDp = 720, fontScale = 1.6f)
@Composable
private fun DeleteShowPreview() =
    DialogPreview(input = Input.Touch) {
        DeleteConfirmation(Shows.firstNotNullOf { it.episode }.removal(Shows, null), {}, {})
    }

@Preview(device = TV)
@Composable
private fun DeleteSeasonPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = DialogPreview(profile = profile) {
    DeleteConfirmation(Shows.firstNotNullOf { it.episode }.removal(Shows, 1), {}, {})
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DeleteEpisodePreview() =
    DialogPreview {
        val row = Rows.first().copy(title = "Coastlines · Season 1 · E06 · Across the Southern Ocean")
        DeleteConfirmation(row.removal(), {}, {})
    }

@Preview(device = TV)
@Composable
private fun MeteredTvPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    val waiting = Rows[1].copy(status = RowStatus.WaitingForUnmetered)
    Preview(profile, DownloadsState.Ready(listOf(waiting), listOf(InternalStorage), offline = false))
}

@Preview(device = TV)
@Composable
private fun DeleteArmedPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    DialogPreview(profile = profile) { DeleteConfirmation(Rows.first().removal(), {}, {}) }
}

@Preview(device = TV)
@Composable
private fun OfflinePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(
        profile,
        DownloadsState.Ready(Shows.filter { it.status == RowStatus.Ready }, listOf(InternalStorage), offline = true),
    )
}

@Preview(device = TV)
@Composable
private fun OfflineEmptyPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(
        profile,
        DownloadsState.Ready(emptyList(), listOf(InternalStorage.copy(downloadsBytes = 0)), offline = true),
    )
}

@Preview(device = TV)
@Composable
private fun EmptyPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(
        profile,
        DownloadsState.Ready(emptyList(), listOf(InternalStorage.copy(downloadsBytes = 0)), offline = false),
    )
}

@Preview(device = TV)
@Composable
private fun LoadingPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(profile, DownloadsState.Loading)
}

/** The page as one floating panel, as Automatic gives it in glasses. */
@Preview(device = TV)
@Composable
private fun FloatingPreview() {
    Preview(
        DisplayProfile.Glasses,
        DownloadsState.Ready(Rows, listOf(InternalStorage), offline = false),
        Layout.Floating,
    )
}
