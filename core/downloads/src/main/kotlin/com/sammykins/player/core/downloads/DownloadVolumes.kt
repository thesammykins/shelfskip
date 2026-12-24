package com.sammykins.player.core.downloads

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import com.sammykins.player.model.StorageChoice
import com.sammykins.player.model.gigabytes
import java.io.File
import java.nio.file.Path

/** Storage that is in right now, under Android's own name for it, and how much of it is free. */
data class DownloadPlace(
    val volume: DownloadVolume,
    val name: String,
    val totalBytes: Long,
    val freeBytes: Long,
)

/** The places that are in, and the one chosen last. A card that is out is still the choice once it returns. */
data class DownloadTarget(
    val places: List<DownloadPlace> = emptyList(),
    private val chosen: DownloadVolume = DownloadVolume.Internal,
) {
    val volume get() = places.find { it.volume == chosen }?.volume ?: DownloadVolume.Internal

    /** Null while there is only one place to choose. */
    val choice: StorageChoice?
        get() {
            if (places.size < 2) return null
            return StorageChoice(
                places.map { "${it.name} · ${gigabytes(it.freeBytes)} free" },
                places.indexOfFirst { it.volume == volume },
            )
        }
}

/**
 * Call off the main thread. This device first, then each card that is in. Free space is measured
 * without asking Android to evict other caches, as the engine measures it.
 */
@Suppress("UsableSpace")
internal fun Context.downloadPlaces(): List<DownloadPlace> {
    val internal = DownloadVolume.Internal to ("This device" to noBackupFilesDir)
    val cards = cards().map { (uuid, card) -> DownloadVolume.Card(uuid) to card }
    return (listOf(internal) + cards).map { (volume, place) ->
        val (name, directory) = place
        DownloadPlace(volume, name, directory.totalSpace, directory.usableSpace)
    }
}

internal fun Context.downloadDirectory(volume: DownloadVolume): Path? =
    when (volume) {
        DownloadVolume.Internal -> noBackupFilesDir
        is DownloadVolume.Card -> cards()[volume.uuid]?.second
    }?.resolve("downloads")?.toPath()

/** Android exposes removable app-owned storage here, including the SD slot. */
private fun Context.cards(): Map<String, Pair<String, File>> {
    val storage = getSystemService(StorageManager::class.java)
    return getExternalFilesDirs(null)
        .filterNotNull()
        .mapNotNull { directory ->
            val volume = storage.getStorageVolume(directory) ?: return@mapNotNull null
            val uuid = volume.uuid ?: return@mapNotNull null
            if (!volume.isRemovable || volume.state != Environment.MEDIA_MOUNTED) return@mapNotNull null
            uuid to (volume.getDescription(this) to directory)
        }.toMap()
}
