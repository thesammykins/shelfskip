package com.sammykins.player.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

class UpdateFiles : FileProvider()

internal data class Release(
    val build: Int,
    val sha256: String,
)

private const val RELEASES = "https://github.com/thesammykins/not-infuse-builds/releases"

private inline fun <T> fetch(
    path: String,
    read: (InputStream) -> T,
): T {
    val connection = URL("$RELEASES/$path").openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.useCaches = false
        return connection.inputStream.use(read)
    } finally {
        connection.disconnect()
    }
}

@Suppress("DEPRECATION") // The int-flags overloads also work on Android 10–12.
internal suspend fun newerRelease(context: Context): Release? =
    withContext(Dispatchers.IO) {
        val json =
            fetch("latest/download/build.json") { input ->
                val text = input.bufferedReader()
                val buffer = CharArray(4096)
                var count = 0
                while (count < buffer.size) {
                    val n = text.read(buffer, count, buffer.size - count)
                    if (n == -1) break
                    count += n
                }
                require(count < buffer.size)
                JSONObject(String(buffer, 0, count))
            }
        val release = Release(json.getInt("versionCode"), json.getString("sha256"))
        require(release.build > 0 && release.sha256.matches(Regex("[0-9a-f]{64}")))
        release.takeIf { it.build > context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }
    }

@Suppress("DEPRECATION")
internal suspend fun downloadRelease(
    context: Context,
    release: Release,
): Intent =
    withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(directory, "not-infuse.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            fetch("download/build-${release.build}/not-infuse.apk") { stream ->
                apk.outputStream().buffered().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 256L * 1024 * 1024)
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                    }
                }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == release.sha256)
            val pm = context.packageManager
            val archive = requireNotNull(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES))
            val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            require(archive.packageName == installed.packageName)
            require(archive.longVersionCode == release.build.toLong())
            require(archive.longVersionCode > installed.longVersionCode)
            val current = requireNotNull(installed.signingInfo).apkContentsSigners.single()
            require(current in requireNotNull(archive.signingInfo).signingCertificateHistory)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }
