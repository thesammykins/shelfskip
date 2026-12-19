package com.sammykins.player.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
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
    val changes: String,
)

internal class IncompatibleInstallation : Exception()

private const val LATEST = "https://api.github.com/repos/thesammykins/shelfskip/releases/latest"
private const val DOWNLOAD = "https://github.com/thesammykins/shelfskip/releases/download"
private const val APK = "shelfskip.apk"
private const val ANDROID_SIGNER = "96196824701ada544b826d042ceade6b40cf2c746bf1d287f3a370714816a541"

private fun PackageInfo.isPublicAndroid(): Boolean {
    val signer = signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
    val fingerprint = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).toHexString()
    return packageName == "com.sammykins.player" && fingerprint == ANDROID_SIGNER
}

private inline fun <T> fetch(
    url: String,
    read: (InputStream) -> T,
): T {
    val connection = URL(url).openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "Shelfskip-Android")
        connection.useCaches = false
        return connection.inputStream.use(read)
    } finally {
        connection.disconnect()
    }
}

private fun metadata(url: String): String =
    fetch(url) { input ->
        val text = input.bufferedReader()
        val buffer = CharArray(256 * 1024)
        var count = 0
        while (count < buffer.size) {
            val n = text.read(buffer, count, buffer.size - count)
            if (n == -1) break
            count += n
        }
        require(count < buffer.size)
        String(buffer, 0, count)
    }

internal fun stableRelease(
    json: JSONObject,
    installed: Long,
): Release? {
    require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
    val tag = json.getString("tag_name")
    require(tag.matches(Regex("build-[1-9][0-9]*")))
    val build = tag.substringAfter('-').toInt()
    val assets = json.getJSONArray("assets")
    val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.single { it.getString("name") == APK }
    require(apk.getString("state") == "uploaded")
    if (build <= installed) return null
    val digest = apk.getString("digest")
    require(digest.matches(Regex("sha256:[0-9a-f]{64}")))
    val body = json.optString("body", "")
    val changes =
        body
            .lineSequence()
            .dropWhile { !it.trim().equals("## What changed", ignoreCase = true) }
            .drop(1)
            .takeWhile { !it.startsWith("## ") }
            .joinToString("\n")
            .trim()
            .ifBlank { body.substringBefore("\n## ").trim() }
            .replace("**", "")
            .replace("`", "")
    return Release(build, digest.substringAfter(':'), changes)
}

@Suppress("DEPRECATION") // The int-flags overloads also work on Android 10–12.
internal suspend fun newerRelease(context: Context): Release? =
    withContext(Dispatchers.IO) {
        val installed =
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
        if (!installed.isPublicAndroid()) throw IncompatibleInstallation()
        stableRelease(JSONObject(metadata(LATEST)), installed.longVersionCode)
    }

@Suppress("DEPRECATION")
internal suspend fun downloadRelease(
    context: Context,
    release: Release,
): Intent =
    withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(directory, APK)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val url = "$DOWNLOAD/build-${release.build}"
            val checksum = metadata("$url/SHA256SUMS").lineSequence().single { it.endsWith("  $APK") }
            require(checksum == "${release.sha256}  $APK")
            fetch("$url/$APK") { stream ->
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
            require(digest.digest().toHexString() == release.sha256)
            val pm = context.packageManager
            val archive = requireNotNull(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES))
            val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            if (!installed.isPublicAndroid()) throw IncompatibleInstallation()
            require(archive.isPublicAndroid())
            require(archive.longVersionCode == release.build.toLong())
            require(archive.longVersionCode > installed.longVersionCode)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }
