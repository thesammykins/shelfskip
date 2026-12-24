package com.sammykins.player.feature.player

import android.content.Context
import android.util.Log
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.RemoteProgress
import com.sammykins.player.playback.Unsent
import com.sammykins.player.plex.PlayState
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "Bookmarks"

val bookmarkRetries = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
private val syncedViewers = MutableSharedFlow<String>()
val jellyfinBookmarksSynced = syncedViewers.asSharedFlow()

private fun Title.remote() = RemoteProgress(offsetMs, lastViewedAtMs, guid, watched, playCount, completionMs)

/** The place in [title], one of [details]' copies, that Plex hasn't received, or null when it holds the latest. */
internal fun PlaybackProgress.unsentPlace(
    details: TitleDetails,
    title: Title,
): Long? =
    pendingPosition(
        title.id,
        RemoteProgress(details.title.offsetMs, details.title.lastViewedAtMs, title.guid),
    )

/** The episode Up Next offers after [played] of [title], with the part to open and where to start it. */
internal fun PlexServer.upNext(
    journal: PlaybackProgress,
    title: Title,
    played: MediaPart?,
    quality: PlaybackQuality,
): Triple<TitleDetails, MediaPart, Long>? {
    fun place(details: TitleDetails): Long {
        val owner = quality.preferred(details.versions)?.let(details::owner) ?: details.title
        val unsent = (listOf(owner) + details.copies).firstNotNullOfOrNull { journal.unsentPlace(details, it) }
        val place = unsent ?: details.title.offsetMs
        return place.takeIf { it in 1 until details.title.durationMs } ?: 0
    }
    val next = nextEpisode(title.id, played, ::place) { quality.preferred(it.versions) } ?: return null
    val details = details(next.id)
    return quality.preferred(details.versions)?.let { Triple(details, it, place(details)) }
}

suspend fun syncBookmarks(
    context: Context,
    server: Jellyfin,
) = withContext(Dispatchers.IO) {
    val journal = PlaybackProgress(context, server.storageId)
    val ids = journal.unsent()
    if (ids.isEmpty()) return@withContext
    try {
        server.checkViewer()
    } catch (e: JellyfinError) {
        if (e.status != 401 && e.status != 403) throw e
        ids.forEach(journal::defer)
        return@withContext
    }
    var resolved = false
    for (id in ids) {
        try {
            lateinit var title: Title
            val sent =
                journal.sync(id, {
                    title = server.progressTitle(id)
                    title.remote()
                }, countOnStart = true) {
                    when (it) {
                        is Unsent.Watched -> {
                            server.saveProgress(title, 0, it.playCount, it.atMs)
                        }

                        is Unsent.Position -> {
                            server.saveProgress(
                                title,
                                it.ms.coerceAtMost(title.durationMs),
                                null,
                                it.atMs,
                            )
                        }
                    }
                }
            if (sent != null) resolved = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is JellyfinError && e.status in setOf(401, 403, 404, 410)) journal.defer(id)
            Log.w(TAG, "Jellyfin progress not sent")
        }
    }
    if (resolved) syncedViewers.emit(server.storageId)
}

/**
 * Sends every title's progress this box holds for [server], such as a pause or a finish while offline or
 * a checkpoint from a killed process, unless Plex has newer viewing from another device. Call on connect.
 */
suspend fun syncBookmarks(
    context: Context,
    server: PlexServer,
) = withContext(Dispatchers.IO) {
    val journal = PlaybackProgress(context, server.storageId)
    val session = UUID.randomUUID().toString()
    for (titleId in journal.unsent()) server.sync(journal, titleId, session)
}

/** Sends [titleId]'s unsent progress. A failure leaves it in [journal] for the next pause or connect. */
internal fun PlexServer.sync(
    journal: PlaybackProgress,
    titleId: String,
    session: String,
    throughMs: Long = Long.MAX_VALUE,
) {
    try {
        lateinit var title: Title
        val sent =
            journal.sync(titleId, {
                val details = details(titleId).cut(titleId)
                title = details.title
                // Plex counts each edition's viewings by itself, so follow the count of the copy that played.
                val count = details.copies.firstOrNull { it.id == titleId }?.playCount ?: title.playCount
                title.remote().copy(playCount = count, copies = details.copies.associate { it.id to it.guid })
            }, throughMs) {
                when (it) {
                    is Unsent.Watched -> setWatched(title, true, everyCut = false)
                    is Unsent.Position -> report(title, it.ms.coerceAtMost(title.durationMs), PlayState.PAUSED, session)
                }
            }
        sent?.let { Log.i(TAG, if (it) "Sent progress" else "Plex holds newer viewing; kept it") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is PlexHttpException && e.status in setOf(401, 403, 404, 410)) journal.defer(titleId)
        Log.w(TAG, "Progress not sent: ${e.message}")
    }
}
