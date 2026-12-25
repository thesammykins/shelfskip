package com.sammykins.player.feature.player

import com.sammykins.player.jellyfin.JellyfinTracks
import com.sammykins.player.model.DirectStream
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.StreamProfile
import com.sammykins.player.model.Track
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.model.label
import com.sammykins.player.playback.CastRelay
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.plex.ConversionRefused
import com.sammykins.player.plex.PlexServer
import java.net.Inet4Address
import java.util.Locale

/** Snapshot the selected tracks on the sender. Only a confirmed choice may start a server session. */
internal class CastDelivery private constructor(
    val part: MediaPart,
    val profile: StreamProfile,
    val audio: Long,
    val subtitle: Long?,
    private val language: String?,
    private val text: String?,
) {
    fun choice(relay: (CastDelivery, Inet4Address) -> CastStream): CastQuality {
        val label: String
        val detail: String
        val playing: String
        when (profile) {
            is DirectStream -> {
                label = "Direct Stream"
                val format = profile.audio.format
                val codec =
                    when (format.codec) {
                        "ac3" -> "AC-3"
                        "eac3" -> "E-AC-3"
                        else -> "AAC"
                    }
                val channels =
                    when (format.channels) {
                        2 -> "Stereo"
                        6 -> "5.1"
                        8 -> "7.1"
                        else -> format.channels?.let { "$it ch" }
                    }
                val sound = if (profile.copyAudio) listOfNotNull(codec, channels).joinToString(" ") else "Stereo"
                detail = listOfNotNull(profile.video.format.resolution.label, language, sound).joinToString(" · ")
                playing = detail
            }

            is StreamLimit -> {
                label = "Up to ${profile.height}p"
                detail = listOfNotNull("Convert", "${profile.kbps / 1000} Mbps", text).joinToString(" · ")
                playing = listOfNotNull(language, "Stereo", text).joinToString(" · ")
            }
        }
        return CastQuality(label, detail, CastQuality.Format.Conversion, "$label\n$playing") { relay(this, it) }
    }

    companion object {
        fun forPart(
            part: MediaPart,
            audio: PlaybackTrack?,
            subtitle: PlaybackTrack?,
            limit: StreamLimit? = null,
        ): CastDelivery? {
            if (part.titleId == null || part.is3D) return null
            val sound = part.audioId(audio) ?: return null
            val caption = if (subtitle != null) part.captionId(subtitle) ?: return null else null
            // Burn-in needs a video encode. Never turn a request for Direct Stream into one.
            if (caption != null && limit == null) return null
            // Copied files may not match each other, and only the first would show its subtitles.
            if (part.rest.isNotEmpty() && (caption != null || limit == null)) return null
            val profile = limit ?: DirectStream.forPart(part, sound) ?: return null
            val track = part.tracks.filterIsInstance<Track.Audio>().singleOrNull { it.id == sound } ?: return null
            val text = subtitle?.let { it.language.displayName()?.let { name -> "$name subtitles" } ?: "Subtitles" }
            return CastDelivery(part, profile, sound, caption, track.language.displayName(), text)
        }
    }
}

private fun String?.displayName() = audioLanguage(this)?.let { Locale.forLanguageTag(it).displayLanguage }

private fun MediaPart.captionId(track: PlaybackTrack): Long? {
    if (track.onlineId != null) return null
    if (track.sidecarId != null) return sidecars.singleOrNull { it.id == track.sidecarId }?.id
    return captions(track).singleOrNull()?.id
}

/** The file's own subtitles that match [track]. */
private fun MediaPart.captions(track: PlaybackTrack): List<Track.Subtitle> {
    val codecs =
        when (track.mime) {
            "application/x-subrip" -> setOf("srt", "subrip")
            "text/x-ssa" -> setOf("ass", "ssa")
            "application/pgs" -> setOf("pgs", "pgssub", "hdmv_pgs_subtitle")
            "text/vtt" -> setOf("vtt", "webvtt")
            else -> return emptyList()
        }
    return tracks
        .filterIsInstance<Track.Subtitle>()
        .filter {
            it.codec?.lowercase() in codecs && it.forced == track.forced &&
                audioLanguage(it.language) == audioLanguage(track.language)
        }
}

/** What Jellyfin calls the tracks playing here. One it can't be sure of stays unknown. */
internal fun MediaPart.reported(
    playing: List<PlaybackTrack>,
    audio: PlaybackTrack?,
    subtitle: PlaybackTrack?,
): JellyfinTracks {
    // Nothing is selected before the file opens, which isn't the same as subtitles being off.
    if (playing.isEmpty()) return JellyfinTracks(null, null)

    // Tracks that look alike keep the file's order, so the second here is the second there.
    fun PlaybackTrack.among(streams: List<Track>): Long? {
        val alike =
            playing.filter {
                it.sidecarId == null && it.onlineId == null && it.mime == mime && it.channels == channels &&
                    it.forced == forced && audioLanguage(it.language) == audioLanguage(language)
            }
        return streams.getOrNull(alike.indexOf(this))?.id?.takeIf { alike.size == streams.size }
    }
    return JellyfinTracks(
        audio?.let { sound ->
            audioId(sound) ?: sound.among(
                tracks.filterIsInstance<Track.Audio>().filter {
                    it.format.channels == sound.channels && audioLanguage(it.language) == audioLanguage(sound.language)
                },
            )
        },
        if (subtitle == null) {
            JellyfinTracks.SUBTITLES_OFF
        } else {
            captionId(subtitle) ?: subtitle.among(captions(subtitle))
        },
    )
}

internal fun PlexServer.relay(
    delivery: CastDelivery,
    receiver: Inet4Address,
): CastStream {
    val conversion =
        try {
            castConversion(delivery.part, delivery.profile, delivery.audio, delivery.subtitle)
        } catch (e: ConversionRefused) {
            throw UnsupportedOperationException(e)
        }
    return CastStream(CastRelay.hls(receiver, calls, conversion.playlist, conversion.segments, conversion))
}
