package com.sammykins.player.core.downloads

import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.SubtitleSource
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path

sealed interface DownloadVolume {
    data object Internal : DownloadVolume

    data class Card(
        val uuid: String,
    ) : DownloadVolume {
        init {
            require(uuid.isNotBlank())
        }
    }
}

/** A source part and the requested output. Size is the original length or a conversion estimate. */
data class OriginalPart(
    val serverId: String,
    val partId: String,
    val size: Long,
    val quality: DownloadQuality = DownloadQuality.Original,
) {
    init {
        require(serverId.isNotBlank() && partId.isNotBlank() && size > 0)
    }
}

/** Copy the metadata and poster bytes while online. The metadata must not contain credentials. */
data class OfflineSnapshot(
    val title: String,
    val metadataJson: String,
    val poster: ByteArray?,
) {
    init {
        require(title.isNotBlank())
        require(poster == null || poster.size in 1..1_048_576)
    }
}

data class Download(
    val id: Int,
    val part: OriginalPart,
    val volume: DownloadVolume,
    val snapshot: OfflineSnapshot,
    val state: DownloadState,
    /** Waiting in, or being transferred by, the one job that saves a batch such as a season. */
    val batch: Boolean = false,
    val size: Long = part.size,
    internal val partialFile: Path? = null,
) {
    val downloadedAtMs get() = (state as? DownloadState.Ready)?.lastModifiedMs ?: 0L
}

sealed interface DownloadState {
    data object Queued : DownloadState

    data class WaitingForUnmetered(
        val bytes: Long,
    ) : DownloadState

    data class Downloading(
        val bytes: Long,
    ) : DownloadState

    data object Verifying : DownloadState

    /** Stopped by the viewer until they resume it. */
    data class Paused(
        val bytes: Long,
    ) : DownloadState

    data class Ready(
        val file: Path,
        val lastModifiedMs: Long = file.toFile().lastModified(),
    ) : DownloadState

    data class Failed(
        val reason: DownloadFailure,
    ) : DownloadState

    data object Unavailable : DownloadState
}

enum class DownloadFailure {
    Interrupted,
    Network,
    ServerRejected,
    InvalidResponse,
    NotEnoughSpace,
    OverLimit,
    Storage,
    SignInRequired,
    ConversionRefused,
}

class DownloadSourceFailure(
    val reason: DownloadFailure,
) : IOException()

/**
 * The adapter resolves the current original part URL through Plex (with `download=1`) on each call.
 * Use identity encoding and send `Range: bytes=<offset>-` when offset is positive. Return the raw
 * status and headers, even for rejection. Opening/reading must have finite network timeouts.
 * The engine calls this off the main thread. Use [DownloadSourceFailure] for a known failure;
 * other I/O exceptions are retryable interruptions.
 */
fun interface OriginalSource {
    suspend fun open(
        part: OriginalPart,
        offset: Long,
        snapshot: OfflineSnapshot,
    ): OriginalResponse
}

data class Replacement(
    val part: OriginalPart,
    val snapshot: OfflineSnapshot,
)

class OriginalResponse(
    val status: Int,
    val contentRange: String?,
    val contentLength: Long?,
    val contentEncoding: String?,
    val body: InputStream,
    /** Read after the original has transferred so only one thumbnail is in memory at a time. */
    val chapters: Sequence<DownloadChapter> = emptySequence(),
    /** A changed source always starts at byte zero, even if its size didn't change. */
    val replacement: Replacement? = null,
    val subtitles: List<SubtitleSource> = emptyList(),
    val verifyConversion: ((Path) -> Boolean)? = null,
) : Closeable {
    override fun close() = body.close()
}
