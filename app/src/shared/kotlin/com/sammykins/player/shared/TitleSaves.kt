package com.sammykins.player.shared

import android.util.Log
import com.sammykins.player.core.downloads.OfflineSnapshot
import com.sammykins.player.core.downloads.SaveSource
import com.sammykins.player.core.downloads.offlineMetadata
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.downloadQualities
import com.sammykins.player.jellyfin.skipMarkers
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexServer
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "TitleSaves"

class PlexSaves(
    private val server: PlexServer,
) : SaveSource {
    private val posters = Posters()

    override fun find(title: Title): Pair<TitleDetails, List<MediaPart>>? {
        val details =
            try {
                server.resolveTitle(title.id, title.guid)
            } catch (error: PlexHttpException) {
                if (error.status == 404) return null else throw error
            }
        return details to details.versions.flatMap { it.parts }
    }

    override fun qualities() = DownloadQuality.entries

    override fun snapshot(
        title: Title,
        part: MediaPart,
        details: TitleDetails?,
        next: Title?,
    ): OfflineSnapshot {
        val id = part.titleId ?: title.id
        val found = details ?: optional { server.details(id) }
        val version = found?.versions?.firstOrNull { version -> version.parts.any { it.id == part.id } }
        val following = next ?: if (title.kind is TitleKind.Episode) optional { server.nextEpisode(id, part) } else null
        val poster = posters.of(title) { server.calls.poster(server.artworkUrl(it, 200, 300)) }
        return offline(title, part, found, version?.markers.orEmpty(), following, poster)
    }
}

class JellyfinSaves(
    private val server: Jellyfin,
) : SaveSource {
    private val posters = Posters()

    override fun find(title: Title) = server.detailsWithDownloads(title.id)

    override fun qualities() = server.downloadQualities()

    override val seriesLinks get() = server::seriesLinks

    override fun snapshot(
        title: Title,
        part: MediaPart,
        details: TitleDetails?,
        next: Title?,
    ): OfflineSnapshot {
        val found = details ?: optional { server.details(part.titleId ?: title.id) }
        val owner = found?.owner(part) ?: title
        val chapters = found?.versions?.firstOrNull { part in it.parts }?.chapters
        val markers = chapters?.let { optional { server.skipMarkers(part, it, owner.durationMs) } }
        val following = next ?: optional { server.nextEpisode(owner) }
        val poster = posters.of(title) { server.calls.poster(server.artworkUrl(it, 360, 540)) }
        return offline(title, part, found, markers.orEmpty(), following, poster)
    }
}

private fun offline(
    title: Title,
    part: MediaPart,
    details: TitleDetails?,
    markers: List<Marker>,
    next: Title?,
    poster: ByteArray?,
): OfflineSnapshot {
    val id = part.titleId ?: title.id
    val owner = details?.owner(part) ?: title
    // Resume follows the latest viewing across copies. Identity and completion belong to the selected file.
    val viewing = details?.cut(id)?.title ?: title
    val saved = owner.copy(offsetMs = viewing.offsetMs.coerceAtMost(owner.durationMs), watched = viewing.watched)
    return OfflineSnapshot(title.name, offlineMetadata(saved, id, markers, next, part, details?.wholeFiles), poster)
}

private fun Call.Factory.poster(url: HttpUrl): ByteArray? =
    newCall(Request.Builder().url(url).build()).execute().use {
        if (!it.isSuccessful || it.body.contentType()?.type != "image") {
            null
        } else {
            it.peekBody(1_048_577).bytes().takeIf { bytes -> bytes.size in 1..1_048_576 }
        }
    }

/** A season's episodes share one poster, so read it once. One that couldn't be read is tried again. */
private class Posters {
    private var last: Pair<Artwork, ByteArray>? = null

    fun of(
        title: Title,
        read: (Artwork) -> ByteArray?,
    ): ByteArray? {
        val artwork = title.poster ?: return null
        last?.takeIf { it.first == artwork }?.let { return it.second }
        return optional { read(artwork) }?.also { last = artwork to it }
    }
}

/** Something a download can be saved without, such as its markers; a failed lookup leaves it out. */
private inline fun <T> optional(read: () -> T): T? =
    try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Saving a download without some offline details", e)
        null
    }
