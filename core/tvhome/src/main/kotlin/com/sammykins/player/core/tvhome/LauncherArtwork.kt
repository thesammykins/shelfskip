package com.sammykins.player.core.tvhome

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import com.sammykins.player.model.Title
import com.sammykins.player.plex.PlexServer
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class LauncherArtwork(
    private val context: Context,
) {
    private val directory = File(context.cacheDir, "tvhome")

    fun poster(
        server: PlexServer,
        title: Title,
    ): Uri? {
        val art = title.poster ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest("${server.identifier}:${art.path}".toByteArray())
        val file = File(directory, "${hash.toHexString()}.jpg")
        return try {
            if (!file.isFile) {
                val request = Request.Builder().url(server.artworkUrl(art, 320, 480)).build()
                server.calls.newCall(request).execute().use { response ->
                    if (!response.isSuccessful || response.body.contentType()?.type != "image") return null
                    val source = response.body.source()
                    if (source.request(2_000_001)) return null
                    directory.mkdirs()
                    val pending = File(directory, "pending")
                    pending.writeBytes(source.readByteArray())
                    if (!pending.renameTo(file)) return null
                }
            }
            val uri = uri(file)
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            context.packageManager.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY).forEach { launcher ->
                context.grantUriPermission(
                    launcher.activityInfo.packageName,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            uri
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun retain(used: Set<Uri>) {
        directory.listFiles()?.forEach { file ->
            val uri = uri(file)
            if (uri !in used) {
                context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                file.delete()
            }
        }
    }

    private fun uri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.tvhome.artwork", file)
}
