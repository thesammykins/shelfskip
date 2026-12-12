package com.sammykins.player.probe.report

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import org.json.JSONObject
import java.io.File

/**
 * Storage volumes, the folders this app may write on each, their free space and the filesystem
 * under each, which decides whether a file over 4 GB fits on a card.
 */
internal fun storageSection(context: Context): JSONObject {
    val storageManager = context.getSystemService(StorageManager::class.java)
    val mounts = mounts()
    val volumes =
        storageManager.storageVolumes.toJsonArray { volume ->
            val json =
                JSONObject()
                    .put("description", volume.getDescription(context))
                    .put("primary", volume.isPrimary)
                    .put("removable", volume.isRemovable)
                    .put("emulated", volume.isEmulated)
                    .put("state", volume.state)
            if (Build.VERSION.SDK_INT >= 30) {
                volume.directory?.let { json.put("directory", it.path) }
            }
            json
        }
    val appFolders =
        context.getExternalFilesDirs(null).filterNotNull().toJsonArray { folder ->
            val stat = StatFs(folder.path)
            JSONObject()
                .put("path", folder.path)
                .put("totalBytes", stat.totalBytes)
                .put("availableBytes", stat.availableBytes)
                .put("filesystem", filesystemFor(folder, mounts))
        }
    return JSONObject()
        .put("volumes", volumes)
        .put("appFolders", appFolders)
        .put(
            "mountedFilesystems",
            mounts
                .filter {
                    it.second.startsWith("/storage") ||
                        it.second.startsWith("/mnt/media_rw")
                }.toJsonArray { "${it.second} ${it.third}" },
        )
}

/** Mount points from `/proc/self/mounts` as (device, mount point, filesystem type). */
private fun mounts(): List<Triple<String, String, String>> =
    File("/proc/self/mounts").readLines().mapNotNull { line ->
        val parts = line.split(' ')
        if (parts.size < 3) null else Triple(parts[0], parts[1], parts[2])
    }

/** The filesystem of the longest mount point containing [folder]. Shared storage reports `fuse`. */
private fun filesystemFor(
    folder: File,
    mounts: List<Triple<String, String, String>>,
): String? =
    mounts
        .filter { folder.path == it.second || folder.path.startsWith(it.second.trimEnd('/') + "/") }
        .maxByOrNull { it.second.length }
        ?.third
