package com.sammykins.player.core.downloads

import kotlinx.coroutines.flow.Flow

internal data class StoredDownload(
    val id: Int,
    val part: OriginalPart,
    val volume: DownloadVolume,
    val snapshot: OfflineSnapshot,
    val failure: DownloadFailure?,
    val batch: Boolean = false,
    val convertedBytes: Long? = null,
    val paused: Boolean = false,
)

internal data class MetadataChange(
    val id: Int,
    val before: String,
    val after: String,
)

internal interface DownloadStore {
    suspend fun insert(row: StoredDownload): Int

    suspend fun get(id: Int): StoredDownload?

    fun rows(serverId: String): Flow<List<StoredDownload>>

    suspend fun queue(batchOnly: Boolean): List<StoredDownload>

    suspend fun updateMetadata(changes: List<MetadataChange>)

    suspend fun otherCopies(
        id: Int,
        part: OriginalPart,
    ): List<StoredDownload>

    suspend fun replace(
        id: Int,
        replacement: Replacement,
    )

    suspend fun converted(
        id: Int,
        bytes: Long,
    )

    suspend fun failure(
        id: Int,
        reason: DownloadFailure?,
    )

    suspend fun batch(
        id: Int,
        member: Boolean,
    )

    suspend fun pause(
        id: Int,
        paused: Boolean,
    )

    suspend fun delete(id: Int)
}
