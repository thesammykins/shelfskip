package com.sammykins.player.feature.player

import com.sammykins.player.jellyfin.CastConversion
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.SourceRefused
import com.sammykins.player.jellyfin.convert
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.playback.CastRelay
import com.sammykins.player.playback.PlaybackTrack
import java.net.Inet4Address
import kotlin.math.abs

internal fun Jellyfin.castQualities(
    details: TitleDetails,
    original: MediaPart,
    audio: PlaybackTrack?,
    subtitle: PlaybackTrack?,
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
    val matching = details.copy(versions = versions)
    return castQualities(matching, original, audio, subtitle, ::relay) { file, container, receiver ->
        val session = prepare { open(file, 0) }
        CastStream(CastRelay(receiver, session.url, calls, container), session)
    }
}

internal fun Jellyfin.relay(
    delivery: CastDelivery,
    receiver: Inet4Address,
): CastStream {
    val session = prepare { convert(delivery.part, delivery.profile, delivery.audio, delivery.subtitle) }
    val conversion =
        try {
            prepare { CastConversion(session, delivery.profile) }
        } catch (e: Exception) {
            session.stopEncoding()
            throw e
        }
    val relay = CastRelay.hls(receiver, calls, conversion.playlist, conversion.segments, session::stopEncoding)
    return CastStream(relay, session)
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
