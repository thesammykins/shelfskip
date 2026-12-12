package com.sammykins.player.feature.player

import com.sammykins.player.core.downloads.Download
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.originalPart
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexSignInRequired
import kotlinx.coroutines.flow.first
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import javax.net.ssl.SSLException

/** Keep only the viewer-scoped identity and bookmark, never artwork or a playable URL. */
class HomeResume(
    val storageId: String,
    title: Title,
) {
    val titleId = title.id
    internal val guid = title.guid
    internal val offsetMs = title.offsetMs
    private val kind = title.kind
    private val part = title.resumePart

    internal suspend fun local(
        downloads: Downloads,
        quality: PlaybackQuality,
    ): Download? {
        val source = part?.takeIf { quality.accepts(it.resolution) } ?: return null
        if (storageId.isBlank() || titleId.isBlank()) return null
        val original = originalPart(storageId, titleId, source.id, source.size)
        val row =
            downloads.all.first().singleOrNull { it.part == original && it.state is DownloadState.Ready } ?: return null
        // The card or the file can have changed since the last emission.
        val current = downloads.get(row.id) ?: return null
        if (current.part != original || current.state !is DownloadState.Ready ||
            current.size != original.size
        ) {
            return null
        }
        val saved =
            try {
                JSONObject(current.snapshot.metadataJson)
            } catch (_: JSONException) {
                return null
            }
        if (saved.opt("titleId") != titleId || saved.opt("source") != source.stamp || saved.opt("guid") != guid ||
            saved.optLong("durationMs") <= 0
        ) {
            return null
        }
        val matches =
            when (kind) {
                is TitleKind.Movie -> {
                    !saved.has("showId") && !saved.has("episode") && !saved.has("season")
                }

                is TitleKind.Episode -> {
                    !kind.showId.isNullOrBlank() && kind.season != null && kind.episode != null &&
                        saved.opt("showId") == kind.showId && saved.opt("season") == kind.season &&
                        saved.opt("episode") == kind.episode
                }

                else -> {
                    false
                }
            }
        return current.takeIf { matches }
    }
}

internal fun IOException.allowsOfflineResume(): Boolean =
    when (this) {
        is PlexSignInRequired, is SSLException -> false
        is PlexHttpException -> !conflictingTitle && (status == 404 || status == 408 || status in 500..599)
        else -> true
    }
