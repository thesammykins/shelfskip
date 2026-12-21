package com.sammykins.player.feature.player

import com.sammykins.player.jellyfin.CastConversion
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.SourceRefused
import com.sammykins.player.jellyfin.convert
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.Track
import com.sammykins.player.playback.CastRelay
import kotlin.math.abs

internal fun Jellyfin.castQualities(
    details: TitleDetails,
    original: MediaPart,
): List<CastQuality> {
    val duration = original.durationMs ?: details.title.durationMs
    val versions =
        details.versions.filter { version ->
            val file = version.parts.singleOrNull() ?: return@filter false
            file.id == original.id || (
                file.fileVideo?.stereo == original.fileVideo?.stereo &&
                    file.durationMs?.let { abs(it - duration) <= 2000 } == true
            )
        }
    return castQualities(details.copy(versions = versions), original) { file, container, quality, receiver ->
        if (quality == null) {
            val session = prepare { open(file, 0) }
            CastStream(CastRelay(receiver, session.url, calls, container), session)
        } else {
            val limit = if (quality == DownloadQuality.FullHD) StreamLimit.FullHD else StreamLimit.HD
            val audio =
                file.tracks.filterIsInstance<Track.Audio>().firstOrNull() ?: throw UnsupportedOperationException()
            val session = prepare { convert(file, limit, audio.id) }
            val conversion = prepare { CastConversion(session, limit) }
            val relay = CastRelay.hls(receiver, calls, conversion.playlist, conversion.segments, session::stopEncoding)
            CastStream(relay, session)
        }
    }
}

/** A refused or malformed source goes back to this receiver's picker, never to a silent downgrade. */
private inline fun <T> prepare(load: () -> T): T =
    try {
        load()
    } catch (e: SourceRefused) {
        throw UnsupportedOperationException(e)
    } catch (e: JellyfinError) {
        if (e.status !in listOf(400, 403, 404, 415)) throw e
        throw UnsupportedOperationException(e)
    } catch (e: IllegalArgumentException) {
        throw UnsupportedOperationException(e)
    }
