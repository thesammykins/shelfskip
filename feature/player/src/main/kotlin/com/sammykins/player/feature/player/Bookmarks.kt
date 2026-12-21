package com.sammykins.player.feature.player

import android.content.Context
import android.util.Log
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.Title
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.RemoteProgress
import com.sammykins.player.playback.Unsent
import com.sammykins.player.plex.PlayState
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "Bookmarks"

val bookmarkRetries = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

private fun Title.remote() = RemoteProgress(offsetMs, lastViewedAtMs, guid, watched, playCount, completionMs)

suspend fun syncBookmarks(
    context: Context,
    server: Jellyfin,
) = withContext(Dispatchers.IO) {
    val journal = PlaybackProgress(context, server.storageId)
    val ids = journal.unsent()
    if (ids.isEmpty()) return@withContext
    server.checkViewer()
    for (id in ids) {
        try {
            lateinit var title: Title
            journal.sync(id, {
                title = server.details(id).title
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Log.w(TAG, "Jellyfin progress not sent")
        }
    }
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
                title = details(titleId).title
                title.remote()
            }, throughMs) {
                when (it) {
                    is Unsent.Watched -> setWatched(title, true)
                    is Unsent.Position -> report(title, it.ms.coerceAtMost(title.durationMs), PlayState.PAUSED, session)
                }
            }
        sent?.let { Log.i(TAG, if (it) "Sent progress" else "Plex holds newer viewing; kept it") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Progress not sent: ${e.message}")
    }
}
