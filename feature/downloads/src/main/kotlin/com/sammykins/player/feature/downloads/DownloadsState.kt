package com.sammykins.player.feature.downloads

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.sammykins.player.model.DownloadQuality

/** What the Downloads screen shows. */
@Immutable
sealed interface DownloadsState {
    data object Loading : DownloadsState

    /**
     * The downloads, oldest first, with each show's episodes together by season and number.
     * [storage] is this device, then each card that is in. [armed] freezes the scope shown in the dialog.
     */
    data class Ready(
        val rows: List<DownloadRow>,
        val storage: List<Storage>,
        val offline: Boolean,
        val armed: Removal? = null,
        val removalFailures: Int = 0,
    ) : DownloadsState
}

@Immutable
sealed interface Removal {
    val name: String

    data class Single(
        val id: Int,
        override val name: String,
        val bytes: Long?,
    ) : Removal

    data class Group(
        override val name: String,
        val showId: String,
        val season: Int?,
        val ids: Set<Int>,
        val bytes: Long,
        val includesSpecials: Boolean,
    ) : Removal
}

internal fun Int.seasonName() = if (this == 0) "Specials" else "Season $this"

internal fun EpisodeOf.groupName(season: Int?) = "$show · ${season?.seasonName() ?: "Whole show"}"

internal fun EpisodeOf.removal(
    rows: List<DownloadRow>,
    season: Int?,
): Removal.Group {
    val copies =
        rows.filter { row ->
            row.status == RowStatus.Ready && row.episode?.showId == showId &&
                (season == null || row.episode.season == season)
        }
    return Removal.Group(
        groupName(season),
        showId,
        season,
        copies.mapTo(mutableSetOf()) { it.id },
        copies.sumOf { it.sizeBytes },
        season == null && copies.any { it.episode?.season == 0 },
    )
}

@Immutable
data class DownloadRow(
    val id: Int,
    val title: String,
    val sizeBytes: Long,
    val status: RowStatus,
    val poster: ImageBitmap?,
    val quality: DownloadQuality = DownloadQuality.Original,
    /** The show and season it files under, or null for a film. */
    val episode: EpisodeOf? = null,
    val viewing: Viewing = Viewing.Unwatched,
)

/** Where an episode files: [season] 0 is Specials. Older downloads may lack the numbers. */
@Immutable
data class EpisodeOf(
    val showId: String,
    val show: String,
    val season: Int?,
    val number: Int?,
)

/** How far the title has been watched, kept apart from how far it has downloaded. */
@Immutable
sealed interface Viewing {
    data object Unwatched : Viewing

    data class InProgress(
        val fraction: Float,
        val leftMs: Long,
    ) : Viewing

    data object Watched : Viewing
}

/** A download's state as the screen words it. */
@Immutable
sealed interface RowStatus {
    data object Ready : RowStatus

    data object Queued : RowStatus

    data object WaitingForUnmetered : RowStatus

    data class Downloading(
        val progress: Float,
    ) : RowStatus

    data object Verifying : RowStatus

    /** Stopped by the viewer. */
    data class Paused(
        val progress: Float,
    ) : RowStatus

    data class Failed(
        val reason: FailureReason,
    ) : RowStatus

    /** On a microSD card that is out. */
    data object CardRemoved : RowStatus
}

/** Whether the viewer can stop it for now. */
internal val RowStatus.canPause
    get() = this == RowStatus.Queued || this == RowStatus.WaitingForUnmetered || this is RowStatus.Downloading

enum class FailureReason {
    Interrupted,
    Network,
    ServerRejected,
    InvalidResponse,
    NotEnoughSpace,
    OverLimit,
    Storage,
    ConversionRefused,
}

/** Somewhere downloads can go: what they take, what everything else takes, and what is free. */
@Immutable
data class Storage(
    val name: String,
    val downloadsBytes: Long,
    val otherBytes: Long,
    val freeBytes: Long,
)
