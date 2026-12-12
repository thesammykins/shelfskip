package com.sammykins.player.core.downloads

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.nio.file.Path

/** Call off the main thread. Android exposes removable app-owned storage here, including the SD slot. */
fun downloadVolumes(context: Context): List<DownloadVolume> =
    listOf(DownloadVolume.Internal) + context.cardDirectories().keys.map(DownloadVolume::Card)

/** The size of the storage a volume's downloads live on, and how much of it is free. */
data class VolumeSpace(
    val totalBytes: Long,
    val freeBytes: Long,
)

/**
 * Call off the main thread. Null when the volume is not mounted, such as a card that is out. Free
 * space is measured without asking Android to evict other caches, as the engine measures it.
 */
@Suppress("UsableSpace")
fun downloadSpace(
    context: Context,
    volume: DownloadVolume,
): VolumeSpace? {
    val directory = context.downloadDirectory(volume)?.toFile() ?: return null
    // The downloads folder appears with the first download; its volume is the same as its parent's.
    val existing = generateSequence(directory) { it.parentFile }.firstOrNull { it.exists() } ?: return null
    return VolumeSpace(totalBytes = existing.totalSpace, freeBytes = existing.usableSpace)
}

internal fun Context.downloadDirectory(volume: DownloadVolume): Path? =
    when (volume) {
        DownloadVolume.Internal -> noBackupFilesDir.resolve("downloads").toPath()
        is DownloadVolume.Card -> cardDirectories()[volume.uuid]
    }

private fun Context.cardDirectories(): Map<String, Path> {
    val storage = getSystemService(StorageManager::class.java)
    return getExternalFilesDirs(null)
        .filterNotNull()
        .mapNotNull { directory ->
            val volume = storage.getStorageVolume(directory) ?: return@mapNotNull null
            val uuid = volume.uuid ?: return@mapNotNull null
            if (!volume.isRemovable || volume.state != Environment.MEDIA_MOUNTED) return@mapNotNull null
            uuid to directory.resolve("downloads").toPath()
        }.toMap()
}
