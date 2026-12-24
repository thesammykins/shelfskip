package com.sammykins.player.feature.player

import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.jellyfin.convert
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.DirectStream
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.StreamProfile
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.Track
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.playback.Incompatibility
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.plex.PlexServer
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import kotlin.math.abs

internal data class StreamQuality(
    val part: MediaPart,
    val profile: StreamProfile? = null,
) {
    val label =
        when (profile) {
            null -> part.fileVideo?.resolution.label ?: "Original"
            is DirectStream -> "Direct Stream"
            is StreamLimit -> "Up to ${profile.height}p"
        }
    val output =
        when (profile) {
            null -> "Original"
            is DirectStream -> if (profile.copyAudio) "Original video and audio" else "Original video · Stereo"
            is StreamLimit -> "$label · Stereo"
        }
    val detail =
        when (profile) {
            is DirectStream -> {
                output
            }

            is StreamLimit -> {
                "Convert · ${profile.kbps.mbps()} Mbps · Stereo"
            }

            null -> {
                listOfNotNull(
                    part.fileVideo?.resolution.label,
                    when (part.fileVideo?.range) {
                        DynamicRange.Hdr10 -> "HDR10"
                        DynamicRange.Hlg -> "HLG"
                        is DynamicRange.DolbyVision -> "Dolby Vision"
                        DynamicRange.Sdr -> "SDR"
                        else -> null
                    },
                    part.averageKbps?.let { "${it.mbps()} Mbps" },
                ).joinToString(" · ").ifEmpty { null }
            }
        }
}

private fun Number.mbps() = (toDouble() / 1000).toString().removeSuffix(".0")

internal val Incompatibility.description: String
    get() =
        when (this) {
            Incompatibility.Video -> "This device couldn’t decode the video."
            Incompatibility.Audio -> "This device couldn’t decode the audio."
            Incompatibility.Decoder -> "This device couldn’t decode this version."
            Incompatibility.Container -> "This player can’t read the original file format."
            Incompatibility.Hdr -> "This version can’t be shown correctly on this screen."
        }

internal val ConversionReason.description: String
    get() =
        when (this) {
            is ConversionReason.Incompatible -> {
                problem.description
            }

            is ConversionReason.SlowStream -> {
                val slower = minOf(measured.firstKbps, measured.secondKbps)
                val faster = maxOf(measured.firstKbps, measured.secondKbps)
                val rate = if (slower == faster) slower.mbps() else "${slower.mbps()}–${faster.mbps()}"
                "The stream delivered $rate Mbps. Original averages ${originalKbps.mbps()} Mbps."
            }
        }

internal data class QualityNotice(
    val title: String,
    val reason: String,
)

internal class OpenStream(
    val stream: Original.Stream,
    val session: JellyfinPlayback? = null,
    val conversion: Closeable? = null,
)

internal class OriginalUnavailable(
    val status: Int,
) : IOException()

/** A menu probe can go stale while Plex is transcoding. Check again before replacing working HLS. */
internal fun Original.Stream.checkRange() {
    val request =
        Request
            .Builder()
            .url(url)
            .header("Range", "bytes=0-0")
            .build()
    calls.newCall(request).execute().use {
        if (it.code != 206 || !it.body.source().request(1)) throw OriginalUnavailable(it.code)
    }
}

internal fun MediaPart.audioId(audio: PlaybackTrack?): Long? {
    val sounds = tracks.filterIsInstance<Track.Audio>()
    // An unsupported container can fail before Media3 exposes even the audio track.
    if (audio == null) return sounds.singleOrNull()?.id
    val matches = sounds.filter { audioLanguage(it.language) == audioLanguage(audio.language) }
    return (matches.singleOrNull() ?: matches.singleOrNull { it.format.channels == audio.channels })?.id
}

internal fun MediaPart.conversionAudio(
    audio: PlaybackTrack?,
    subtitle: PlaybackTrack?,
): Long? {
    if (is3D || titleId == null || fileVideo == null) return null
    if (subtitle != null && subtitle.onlineId == null &&
        // A converted split film is one stream, but its subtitles stay one file per part.
        (rest.isNotEmpty() || sidecars.none { it.id == subtitle.sidecarId })
    ) {
        return null
    }
    return audioId(audio)
}

internal class StreamSources(
    val details: TitleDetails,
    private val plex: PlexServer?,
    private val jellyfin: JellyfinPlayback?,
) {
    fun choices(
        current: StreamQuality,
        audio: PlaybackTrack?,
        subtitle: PlaybackTrack?,
        onUnavailable: (Int) -> Unit = {},
    ): List<StreamQuality> {
        val part = current.part
        val duration = part.durationMs ?: details.title.durationMs
        val files =
            details.versions
                .mapNotNull { it.parts.singleOrNull() }
                .filter { other ->
                    other.id != part.id && other.titleId != null && other.fileVideo?.resolution.label != null &&
                        other.edition
                            .orEmpty()
                            .trim()
                            .equals(part.edition.orEmpty().trim(), true) &&
                        other.is3D == part.is3D && other.fileVideo?.stereo == part.fileVideo?.stereo && duration > 0 &&
                        other.durationMs?.let { abs(it - duration) <= 2000 } == true &&
                        (audio == null || other.audioId(audio) != null) &&
                        (subtitle == null || subtitle.onlineId != null || other.hasSubtitle(subtitle))
                }.map { StreamQuality(it) }
                .distinctBy { it.label to it.detail }
        val options =
            buildList {
                if (current.profile != null) add(StreamQuality(part))
                add(current)
                addAll(files)
                if (audio == null) return@buildList
                val id = part.conversionAudio(audio, subtitle) ?: return@buildList
                for (limit in StreamLimit.entries) {
                    if (limit != current.profile && limit.reduces(part) &&
                        runCatching {
                            plex?.canConvert(part, limit, id) ?: (jellyfin?.server?.convert(part, limit, id) != null)
                        }.getOrDefault(false)
                    ) {
                        add(StreamQuality(part, limit))
                    }
                }
            }
        return options.distinctBy { it.label to it.detail }.filter { option ->
            option == current || option.profile != null ||
                runCatching { open(option, audio, 0) }
                    .onFailure {
                        if (option.part == part && it is OriginalUnavailable) onUnavailable(it.status)
                    }.isSuccess
        }
    }

    fun open(
        choice: StreamQuality,
        audio: PlaybackTrack?,
        position: Long,
    ): OpenStream {
        val (part, profile) = choice
        if (plex != null) {
            if (profile == null) return OpenStream(plex.stream(part).apply { checkRange() })
            val conversion = plex.convert(part, profile, requireNotNull(part.audioId(audio)))
            return OpenStream(
                Original.Stream(
                    conversion.variant,
                    plex.convertedCalls,
                    subtitles = if (part.rest.isEmpty()) plex.subtitles(part) else emptyList(),
                    video = part.fileVideo.takeIf { profile is DirectStream },
                    converted = true,
                ),
                conversion = conversion,
            )
        }
        val server = requireNotNull(jellyfin).server
        val session =
            if (profile == null) {
                server.open(part, position)
            } else {
                server.convert(part, profile, requireNotNull(part.audioId(audio)))
            }
        val file = session.part
        return OpenStream(
            Original
                .Stream(
                    session.url,
                    session.calls,
                    file.roles,
                    session.subtitles,
                    file.fileVideo.takeUnless { profile is StreamLimit },
                    file.originalLanguage,
                    converted = profile != null,
                    hasAudio = file.hasAudio,
                ).apply { if (profile == null) checkRange() },
            session,
            if (profile != null) Closeable { session.stopEncoding() } else null,
        )
    }

    private fun MediaPart.hasSubtitle(subtitle: PlaybackTrack) =
        tracks.filterIsInstance<Track.Subtitle>().any {
            audioLanguage(it.language) == audioLanguage(subtitle.language) &&
                it.forced == subtitle.forced
        } ||
            sidecars.any {
                audioLanguage(it.language) == audioLanguage(subtitle.language) &&
                    it.forced == subtitle.forced
            }
}
