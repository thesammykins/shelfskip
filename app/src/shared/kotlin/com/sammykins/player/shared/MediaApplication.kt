package com.sammykins.player.shared

import android.app.Application
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Network
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.sammykins.player.core.downloads.DownloadChapter
import com.sammykins.player.core.downloads.DownloadEngine
import com.sammykins.player.core.downloads.DownloadFailure
import com.sammykins.player.core.downloads.DownloadJobOwner
import com.sammykins.player.core.downloads.DownloadSourceFailure
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.OfflineSnapshot
import com.sammykins.player.core.downloads.OriginalPart
import com.sammykins.player.core.downloads.OriginalResponse
import com.sammykins.player.core.downloads.OriginalSource
import com.sammykins.player.core.downloads.Replacement
import com.sammykins.player.core.downloads.offlineMetadata
import com.sammykins.player.core.downloads.openDownloads
import com.sammykins.player.core.downloads.originalPart
import com.sammykins.player.core.downloads.sourceStamp
import com.sammykins.player.core.downloads.titleAndPart
import com.sammykins.player.diagnostics.Area
import com.sammykins.player.diagnostics.DiagnosticLog
import com.sammykins.player.diagnostics.Diagnostics
import com.sammykins.player.feature.onboarding.PlexSession
import com.sammykins.player.feature.onboarding.savedJellyfin
import com.sammykins.player.feature.settings.ArtworkStore
import com.sammykins.player.feature.settings.PlayerSettings
import com.sammykins.player.feature.settings.SavedArtwork
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.SourceRefused
import com.sammykins.player.jellyfin.convertedDownload
import com.sammykins.player.jellyfin.subtitles
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.playback.ShowTrackPreferences
import com.sammykins.player.plex.ConversionRefused
import com.sammykins.player.plex.ConvertedMedia
import com.sammykins.player.plex.Located
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexSignInRequired
import com.sammykins.player.plex.plexSizedArtwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

abstract class MediaApplication :
    Application(),
    SingletonImageLoader.Factory,
    DownloadJobOwner {
    /**
     * The connected server with a given identifier. Whoever owns sign-in sets this in [onCreate] from
     * the stored sign-in, so a download job the system resumes in a fresh process can reach Plex.
     * Until then transfers fail as network errors and their jobs retry.
     */
    @Volatile
    var plexServer: (suspend (serverId: String) -> PlexServer)? = null

    /** The viewer selected by the Activity, read by the process-wide artwork loader. */
    @Volatile
    var artworkServer: PlexServer? = null

    @Volatile
    var jellyfinArtwork: Jellyfin? = null

    // A card that comes into view mid-fetch can reuse the same viewer-scoped download.
    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: Context): ImageLoader {
        val calls =
            Call.Factory { request ->
                artworkServer?.let { session.directory?.artworkServer(request.url) }?.calls?.newCall(request)
                    ?: jellyfinArtwork?.takeIf { it.ownsArtwork(request.url) }?.calls?.newCall(request)
                    ?: throw IOException("Artwork server is not connected")
            }
        return ImageLoader
            .Builder(context)
            .diskCache { artworkCache }
            .components {
                add(ArtworkSaver { settings.values.first().savedArtwork })
                add(ArtworkSizer { plexSizedArtwork(it) ?: jellyfinArtwork?.sizedArtwork(it) })
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { calls },
                        concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                    ),
                )
            }.build()
    }

    // Coil opens this from its own threads, so reading the stored choice there never holds up a frame.
    private val artworkCache by lazy {
        ArtworkCache(cacheDir) {
            when (runBlocking { settings.values.first().savedArtwork }) {
                SavedArtwork.Library -> LIBRARY_CACHE
                SavedArtwork.Home -> HOME_CACHE
                SavedArtwork.None -> 0L
            }
        }
    }

    val artwork =
        object : ArtworkStore {
            override suspend fun size() = withContext(Dispatchers.IO) { artworkCache.size }

            override suspend fun clear() = withContext(Dispatchers.IO) { artworkCache.clear() }
        }

    internal suspend fun libraryDue(key: String): Boolean {
        while (!artworkCache.dropOldArtwork()) delay(100)
        return artworkCache.libraryDue(key)
    }

    internal fun librarySaved(key: String) = artworkCache.librarySaved(key)

    private fun watchArtworkSetting() {
        CoroutineScope(Dispatchers.IO).launch {
            settings.values.map { it.savedArtwork }.distinctUntilChanged().drop(1).collect {
                // A smaller limit may drop files that a library had counted as saved.
                artworkCache.forgetLibraries()
                artworkCache.recheck()
            }
        }
    }

    /** This box's Plex sign-in, shared by the activity and download jobs. */
    val session: PlexSession by lazy { PlexSession(this, onSignOut = ::onSignOut) }

    protected abstract fun onSignOut()

    override fun onCreate() {
        super.onCreate()
        recordDiagnostics()
        ShowTrackPreferences.preload(this)
        watchArtworkSetting()
        plexServer = { id -> withContext(Dispatchers.IO) { session.server(id) } }
    }

    /**
     * Keeps the local record behind the report a person can choose to share. A crash is written
     * before the system's own handler ends the process.
     */
    private fun recordDiagnostics() {
        val log = DiagnosticLog(File(filesDir, "diagnostics/events"))
        Diagnostics.log = log
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                log.recordNow(Area.App, "crash") { thrown(error) }
            } catch (_: Throwable) {
                // The crash being reported matters more than the note about it.
            }
            next?.uncaughtException(thread, error)
        }
        log.record(Area.App, "started")
    }

    /** Theme, layout and display profile. MainActivity themes from it; the Settings screen edits it. */
    val settings: PlayerSettings by lazy { PlayerSettings(this) }

    override val downloadEngine: DownloadEngine by lazy {
        openDownloads(this, {
            settings.values
                .first()
                .downloadLimit.bytes
        }, originals())
    }
    private val libraries = mutableMapOf<String, Downloads>()

    fun downloads(storageId: String): Downloads =
        libraries.getOrPut(storageId) {
            Downloads(this, downloadEngine, storageId) { settings.values.first().unmeteredDownloads }
        }

    override fun downloadSource(network: Network): OriginalSource = originals(network)

    private fun originals(network: Network? = null) =
        OriginalSource { original, offset, snapshot ->
            try {
                if (original.serverId.startsWith("jellyfin_")) {
                    val saved =
                        savedJellyfin(original.serverId) ?: throw DownloadSourceFailure(DownloadFailure.SignInRequired)
                    val server =
                        network?.let { saved.onNetwork(it.socketFactory) { host -> it.getAllByName(host).toList() } }
                            ?: saved
                    return@OriginalSource server.openOriginal(original, offset, snapshot)
                }
                val connected = plexServer?.invoke(original.serverId) ?: throw PlexSignInRequired()
                val server =
                    network?.let { connected.onNetwork(it.socketFactory) { host -> it.getAllByName(host).toList() } }
                        ?: connected
                if (server.storageId != original.serverId) throw PlexSignInRequired()
                openDownload(server, original, offset, snapshot)
            } catch (error: JellyfinError) {
                if (error.status == 401) throw DownloadSourceFailure(DownloadFailure.SignInRequired)
                if (error.status in 400..499 &&
                    error.status != 429
                ) {
                    throw DownloadSourceFailure(DownloadFailure.ServerRejected)
                }
                throw error
            } catch (_: ConversionRefused) {
                throw DownloadSourceFailure(DownloadFailure.ConversionRefused)
            } catch (_: SourceRefused) {
                throw DownloadSourceFailure(DownloadFailure.ConversionRefused)
            } catch (_: PlexSignInRequired) {
                throw DownloadSourceFailure(DownloadFailure.SignInRequired)
            } catch (error: PlexHttpException) {
                if (error.status in 400..499 && error.status != 429) {
                    throw DownloadSourceFailure(DownloadFailure.ServerRejected)
                }
                throw error
            }
        }

    private fun Jellyfin.openOriginal(
        original: OriginalPart,
        offset: Long,
        snapshot: OfflineSnapshot,
    ): OriginalResponse {
        val (id, partId) = original.titleAndPart
        checkViewer()
        val (details, downloadable) = detailsWithDownloads(id)
        val part =
            downloadable.singleOrNull { it.titleId == id }
                ?: throw DownloadSourceFailure(DownloadFailure.ServerRejected)
        val source =
            try {
                JSONObject(snapshot.metadataJson).optString("source")
            } catch (_: JSONException) {
                throw DownloadSourceFailure(DownloadFailure.InvalidResponse)
            }
        if (part.id != partId || source != part.sourceStamp()) {
            throw DownloadSourceFailure(DownloadFailure.ServerRejected)
        }
        val chapters =
            details.versions.first { part in it.parts }.chapters.asSequence().map {
                DownloadChapter(it.startMs, it.name, null)
            }
        if (original.quality != DownloadQuality.Original) {
            val copy = convertedDownload(part, original.quality)
            return OriginalResponse(200, null, null, null, copy.body, chapters, subtitles = copy.subtitles) {
                copy.matches(it.toString())
            }
        }
        if (part.size != original.size) throw DownloadSourceFailure(DownloadFailure.ServerRejected)
        val response = download(id, if (part.key == part.id) 0 else offset)
        return OriginalResponse(
            response.code,
            response.header("Content-Range"),
            response.header("Content-Length")?.toLongOrNull(),
            response.header("Content-Encoding"),
            response.body.byteStream(),
            chapters,
            subtitles = subtitles(part),
        )
    }

    private suspend fun openDownload(
        server: PlexServer,
        original: OriginalPart,
        offset: Long,
        snapshot: OfflineSnapshot,
        failedKey: String? = null,
    ): OriginalResponse {
        val (titleId, partId) = original.titleAndPart
        val saved =
            try {
                JSONObject(snapshot.metadataJson)
            } catch (_: JSONException) {
                throw DownloadSourceFailure(DownloadFailure.InvalidResponse)
            }
        val found =
            server.locate(titleId, partId, failedKey, saved.opt("rendition") as? String, saved.opt("guid") as? String)
                as? Located.Found ?: throw DownloadSourceFailure(DownloadFailure.ServerRejected)
        val part = found.part
        val title = found.details.cut(titleId).title
        val version = found.details.versions.single { it.parts.singleOrNull() == part }
        val size = part.size?.takeIf { it > 0 } ?: throw DownloadSourceFailure(DownloadFailure.InvalidResponse)
        val target =
            originalPart(
                server.storageId,
                title.id,
                part.id,
                original.quality.estimate(title.durationMs, size),
            ).copy(quality = original.quality)
        val replacement =
            if (target != original || saved.optString("source") != part.sourceStamp() ||
                failedKey != null
            ) {
                val fresh =
                    JSONObject(
                        offlineMetadata(title, title.id, version.markers, null, part, found.details.wholeFiles),
                    )
                fresh.put("next", saved.optJSONObject("next"))
                Replacement(target, snapshot.copy(title = title.name, metadataJson = fresh.toString()))
            } else {
                null
            }
        if (original.quality != DownloadQuality.Original) {
            val media = server.downloadQueue.open(title.id, part.id, original.quality)
            return OriginalResponse(
                200,
                null,
                media.bytes,
                null,
                media.body,
                replacement = replacement,
                subtitles = server.subtitles(part),
            ) {
                media.matches(it.toString())
            }
        }
        val request =
            Request
                .Builder()
                .url(server.partUrl(part, download = true))
                .header("Accept-Encoding", "identity")
        if (offset > 0 && replacement == null) request.header("Range", "bytes=$offset-")
        val response = server.calls.newCall(request.build()).execute()
        if (failedKey == null && response.code in setOf(404, 410, 416)) {
            response.close()
            return openDownload(server, target, 0, replacement?.snapshot ?: snapshot, part.key)
        }
        return OriginalResponse(
            response.code,
            response.header("Content-Range"),
            response.header("Content-Length")?.toLongOrNull(),
            response.header("Content-Encoding"),
            response.body.byteStream(),
            version.chapters.asSequence().map { chapter ->
                DownloadChapter(chapter.startMs, chapter.name, chapter.image?.let { server.chapterThumbnail(it) })
            },
            replacement,
            subtitles = server.subtitles(part),
        )
    }
}

private fun ConvertedMedia.matches(path: String): Boolean {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(path)
        val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
        val video =
            tracks.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return false
        video.getInteger(MediaFormat.KEY_WIDTH, 0) == width && video.getInteger(MediaFormat.KEY_HEIGHT, 0) == height &&
            kotlin.math.abs(video.getLong(MediaFormat.KEY_DURATION, 0L) / 1000 - durationMs) < 2000 &&
            tracks.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } finally {
        extractor.release()
    }
}

private fun PlexServer.chapterThumbnail(artwork: Artwork): ByteArray? =
    try {
        val request = Request.Builder().url(artworkUrl(artwork, 336, 189)).build()
        calls.newCall(request).execute().use { response ->
            if (!response.isSuccessful || response.body.contentType()?.type != "image") return@use null
            val source = response.body.source()
            if (source.request(1_048_577)) null else source.readByteArray().takeIf { it.isNotEmpty() }
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
