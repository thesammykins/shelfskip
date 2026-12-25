package com.sammykins.player.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class UpdateFiles : FileProvider()

internal data class Release(
    val build: Int,
    val sha256: String,
    val changes: String,
)

/** What a finished check found. Neither answer is a failure. */
internal sealed interface Check {
    data class Newer(
        val release: Release,
    ) : Check

    /** Nothing to install: [installed] is the latest release, or newer than [latest]. */
    data class Current(
        val installed: Long,
        val latest: Int,
    ) : Check
}

/** Why a check, download or install stopped, so the screen can say what to do next. */
internal sealed interface UpdateProblem {
    /** GitHub didn't answer, or the download dropped. */
    data object Offline : UpdateProblem

    /** GitHub limits checks from one network address. [until] is when it lifts, in epoch milliseconds, if GitHub said. */
    data class Limited(
        val until: Long?,
    ) : UpdateProblem

    /** The release is listed but its APK or checksums aren't uploaded yet. */
    data class Publishing(
        val build: Int,
    ) : UpdateProblem

    /** The file failed its checksum, signer or version check, so it was deleted. */
    data object Mismatch : UpdateProblem

    /** Nothing on this device opens APKs. */
    data object NoInstaller : UpdateProblem

    /** GitHub answered with something this version doesn't understand. */
    data class Unexpected(
        val detail: String,
    ) : UpdateProblem
}

internal class UpdateFailure(
    val problem: UpdateProblem,
) : Exception(problem.toString())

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
    missing: UpdateProblem,
    read: (InputStream, Long) -> T,
): T {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "Shelfskip-Android")
        connection.useCaches = false
        val code = connection.responseCode
        val remaining = connection.getHeaderField("X-RateLimit-Remaining")
        when {
            code in 200..299 -> {
                return connection.inputStream.use { read(it, connection.contentLengthLong) }
            }

            // Unsigned GitHub API calls share 60 an hour per network address, so a busy network runs out.
            code == 429 || (code == 403 && remaining == "0") -> {
                val reset = connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
                val retry =
                    connection.getHeaderField("Retry-After")?.toLongOrNull()?.let {
                        System.currentTimeMillis() +
                            it * 1000
                    }
                throw UpdateFailure(UpdateProblem.Limited(reset ?: retry))
            }

            code == 404 -> {
                throw UpdateFailure(missing)
            }

            else -> {
                throw UpdateFailure(UpdateProblem.Unexpected("HTTP $code"))
            }
        }
    } finally {
        connection.disconnect()
    }
}

private fun metadata(
    url: String,
    missing: UpdateProblem,
): String =
    fetch(url, missing) { input, _ ->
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
): Check {
    require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
    val tag = json.getString("tag_name")
    require(tag.matches(Regex("build-[1-9][0-9]*")))
    val build = tag.substringAfter('-').toInt()
    if (build <= installed) return Check.Current(installed, build)
    val assets = json.getJSONArray("assets")
    val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.singleOrNull { it.getString("name") == APK }
    // GitHub lists a release before its uploads finish.
    if (apk?.getString("state") != "uploaded") throw UpdateFailure(UpdateProblem.Publishing(build))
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
    return Check.Newer(Release(build, digest.substringAfter(':'), changes))
}

@Suppress("DEPRECATION") // The int-flags overloads also work on Android 10–12.
private fun installedPublic(context: Context): PackageInfo {
    val installed = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    if (!installed.isPublicAndroid()) throw IncompatibleInstallation()
    return installed
}

internal suspend fun checkRelease(context: Context): Check =
    withContext(Dispatchers.IO) {
        val installed = installedPublic(context)
        stableRelease(JSONObject(metadata(LATEST, UpdateProblem.Unexpected("No release"))), installed.longVersionCode)
    }

private fun File.updateApk() = File(File(this, "updates"), APK)

/** Downloads [release], checks it against GitHub's digest, SHA256SUMS, the pinned signer and its build, and returns the installer. */
@Suppress("DEPRECATION")
internal suspend fun downloadRelease(
    context: Context,
    release: Release,
    progress: (percent: Int) -> Unit = {},
): Intent =
    withContext(Dispatchers.IO) {
        // A download that was left behind can still be waiting on its connection, so it never shares this one's file.
        val folder = context.cacheDir.updateApk().parentFile!!
        folder.deleteRecursively()
        folder.mkdirs()
        val apk = File.createTempFile("download", ".apk", folder)
        val digest = MessageDigest.getInstance("SHA-256")
        val publishing = UpdateProblem.Publishing(release.build)

        fun mismatch(): Nothing = throw UpdateFailure(UpdateProblem.Mismatch)
        try {
            val url = "$DOWNLOAD/build-${release.build}"
            val checksum = metadata("$url/SHA256SUMS", publishing).lineSequence().singleOrNull { it.endsWith("  $APK") }
            if (checksum != "${release.sha256}  $APK") mismatch()
            fetch("$url/$APK", publishing) { stream, length ->
                apk.outputStream().buffered().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    var shown = -1
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > 256L * 1024 * 1024) mismatch()
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        val percent = if (length > 0) (total * 100 / length).toInt().coerceAtMost(99) else -1
                        if (percent != shown) progress(percent).also { shown = percent }
                    }
                }
            }
            if (digest.digest().toHexString() != release.sha256) mismatch()
            val archive =
                context.packageManager.getPackageArchiveInfo(
                    apk.path,
                    PackageManager.GET_SIGNING_CERTIFICATES,
                )
            val installed = installedPublic(context)
            if (archive == null || !archive.isPublicAndroid()) mismatch()
            if (archive.longVersionCode != release.build.toLong()) mismatch()
            if (archive.longVersionCode <= installed.longVersionCode) mismatch()
            val verified = context.cacheDir.updateApk()
            if (!apk.renameTo(verified)) throw IOException("Couldn't keep the update")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", verified)
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }

internal sealed class UpdateState(
    val label: String,
    val changes: String = "",
) {
    data object Idle : UpdateState("Check for update")

    data object Checking : UpdateState("Checking…")

    data class Current(
        val installed: Long,
        val latest: Int,
    ) : UpdateState("Up to date · Check again")

    class Available(
        val release: Release,
    ) : UpdateState("Download 0.1.${release.build}", release.changes)

    class Downloading(
        val release: Release,
        /** 0 to 99, or -1 when GitHub didn't send a length. */
        val percent: Int = -1,
    ) : UpdateState(if (percent < 0) "Downloading…" else "Downloading… $percent%", release.changes)

    class Ready(
        val release: Release,
        val installer: Intent,
    ) : UpdateState("Install update", release.changes)

    data object Incompatible : UpdateState("Different signing key")

    /**
     * Pressing again retries what failed: the installer when it was missing, the download when [release] is set,
     * otherwise the check.
     */
    class Failed(
        val problem: UpdateProblem,
        val release: Release? = null,
    ) : UpdateState(
            when {
                problem is UpdateProblem.NoInstaller -> "Install update"
                release == null -> "Try again"
                problem is UpdateProblem.Offline || problem is UpdateProblem.Mismatch -> "Download again"
                else -> "Try again"
            },
            release?.changes.orEmpty(),
        )
}

/** The App updates row: one press checks, downloads, then hands the file to Android's installer. */
internal class AppUpdater(
    private val scope: CoroutineScope,
) {
    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set

    /** The last verified download, kept so a missing installer can be tried again without downloading. */
    private var verified: UpdateState.Ready? = null

    /** The release being downloaded, so a failure says which download stopped. Null while checking. */
    private var downloading: Release? = null

    fun press(context: Context) {
        val app = context.applicationContext
        when (val now = state) {
            UpdateState.Checking, is UpdateState.Downloading, UpdateState.Incompatible -> {}

            is UpdateState.Ready -> {
                install(context, now)
            }

            is UpdateState.Available -> {
                fetch(app, now.release)
            }

            is UpdateState.Failed -> {
                val ready = verified
                if (now.problem is UpdateProblem.NoInstaller &&
                    ready != null
                ) {
                    install(context, ready)
                } else {
                    check(app, now.release)
                }
            }

            UpdateState.Idle, is UpdateState.Current -> {
                check(app, null)
            }
        }
    }

    private fun install(
        context: Context,
        ready: UpdateState.Ready,
    ) {
        val app = context.applicationContext
        if (!app.cacheDir.updateApk().exists()) {
            // Android can clear the cache while the viewer is away.
            fetch(app, ready.release)
            return
        }
        state =
            try {
                context.startActivity(ready.installer)
                ready
            } catch (_: ActivityNotFoundException) {
                UpdateState.Failed(UpdateProblem.NoInstaller, ready.release)
            } catch (e: SecurityException) {
                UpdateState.Failed(UpdateProblem.Unexpected(e.message ?: "Installer refused the file"), ready.release)
            }
    }

    /**
     * Asks GitHub for the latest release. Retrying a failed download of [retry] downloads it again only while it is
     * still the latest, so a release that was replaced or withdrawn meanwhile is never fetched.
     */
    private fun check(
        app: Context,
        retry: Release?,
    ) {
        state = UpdateState.Checking
        run {
            when (val found = checkRelease(app)) {
                is Check.Newer -> {
                    val stillLatest = found.release.build == retry?.build
                    if (stillLatest) download(app, found.release) else UpdateState.Available(found.release)
                }

                is Check.Current -> {
                    UpdateState.Current(found.installed, found.latest)
                }
            }
        }
    }

    /** Starts downloading at once, so the row says so before the work begins and a second press does nothing. */
    private fun fetch(
        app: Context,
        release: Release,
    ) {
        state = UpdateState.Downloading(release)
        run { download(app, release) }
    }

    private suspend fun download(
        app: Context,
        release: Release,
    ): UpdateState {
        state = UpdateState.Downloading(release)
        downloading = release
        verified = null
        val installer =
            downloadRelease(app, release) { percent ->
                scope.launch { if (state is UpdateState.Downloading) state = UpdateState.Downloading(release, percent) }
            }
        return UpdateState.Ready(release, installer).also { verified = it }
    }

    private fun run(work: suspend () -> UpdateState) {
        downloading = null
        scope.launch {
            state =
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IncompatibleInstallation) {
                    UpdateState.Incompatible
                } catch (e: UpdateFailure) {
                    UpdateState.Failed(e.problem, downloading)
                } catch (_: IOException) {
                    UpdateState.Failed(UpdateProblem.Offline, downloading)
                } catch (e: Exception) {
                    // A malformed feed: JSON, tag or digest shape.
                    UpdateState.Failed(UpdateProblem.Unexpected(e::class.simpleName ?: "error"), downloading)
                }
        }
    }
}
