package com.sammykins.player.feature.player

import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.jellyfin.convert
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.Track
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.plex.PlexServer
import okhttp3.Request
import java.io.Closeable
import kotlin.math.abs

internal data class StreamQuality(
    val part: MediaPart,
    val limit: StreamLimit? = null,
) {
    val label = limit?.let { "Up to ${it.height}p" } ?: part.fileVideo?.resolution.label ?: "Original"
    val detail =
        limit?.let { "Convert · ${it.kbps.mbps()} Mbps" } ?: listOfNotNull(
            when (part.fileVideo?.range) {
                DynamicRange.Hdr10 -> "HDR10"
                DynamicRange.Hlg -> "HLG"
                is DynamicRange.DolbyVision -> "Dolby Vision"
                DynamicRange.Sdr -> "SDR"
                else -> null
            },
            part.bitrateKbps?.takeIf { it > 0 }?.let { "${it.mbps()} Mbps" },
        ).joinToString(" · ").ifEmpty { null }

    private fun Int.mbps() = (this / 1000.0).toString().removeSuffix(".0")
}

internal class OpenStream(
    val stream: Original.Stream,
    val session: JellyfinPlayback? = null,
    val conversion: Closeable? = null,
)

internal class StreamSources(
    val details: TitleDetails,
    private val plex: PlexServer?,
    private val jellyfin: JellyfinPlayback?,
) {
    fun choices(
        current: StreamQuality,
        audio: PlaybackTrack?,
        subtitle: PlaybackTrack?,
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
                        other.fileVideo?.stereo == part.fileVideo?.stereo && duration > 0 &&
                        other.durationMs?.let { abs(it - duration) <= 2000 } == true &&
                        (audio == null || other.audioId(audio) != null) &&
                        (subtitle == null || subtitle.onlineId != null || other.hasSubtitle(subtitle))
                }.map { StreamQuality(it) }
                .distinctBy { it.label to it.detail }
        val options =
            buildList {
                add(current)
                if (current.limit != null) add(StreamQuality(part))
                addAll(files)
                if (subtitle != null && subtitle.onlineId == null && subtitle.sidecarId == null) return@buildList
                val id = part.audioId(audio) ?: return@buildList
                for (limit in StreamLimit.entries) {
                    if (limit != current.limit && limit.reduces(part) &&
                        runCatching {
                            plex?.canConvert(part, limit, id) ?: (jellyfin?.server?.convert(part, limit, id) != null)
                        }.getOrDefault(false)
                    ) {
                        add(StreamQuality(part, limit))
                    }
                }
            }
        return options.distinctBy { it.label to it.detail }.filter { option ->
            option == current || option.limit != null ||
                runCatching {
                    val stream = open(option, audio, 0).stream
                    val request =
                        Request
                            .Builder()
                            .url(stream.url)
                            .header("Range", "bytes=0-0")
                            .build()
                    stream.calls
                        .newCall(request)
                        .execute()
                        .use { it.code == 206 && it.body.source().request(1) }
                }.getOrDefault(false)
        }
    }

    fun open(
        choice: StreamQuality,
        audio: PlaybackTrack?,
        position: Long,
    ): OpenStream {
        val part = choice.part
        val limit = choice.limit
        if (plex != null) {
            if (limit == null) return OpenStream(plex.stream(part))
            val conversion = plex.convert(part, limit, requireNotNull(part.audioId(audio)))
            return OpenStream(
                Original.Stream(conversion.variant, plex.convertedCalls, subtitles = plex.subtitles(part)),
                conversion = conversion,
            )
        }
        val server = requireNotNull(jellyfin).server
        val session =
            if (limit ==
                null
            ) {
                server.open(part, position)
            } else {
                server.convert(part, limit, requireNotNull(part.audioId(audio)))
            }
        val file = session.part
        return OpenStream(
            Original.Stream(
                session.url,
                session.calls,
                file.roles,
                session.subtitles,
                file.fileVideo.takeIf { limit == null },
                file.originalLanguage,
            ),
            session,
        )
    }

    private fun MediaPart.audioId(audio: PlaybackTrack?): Long? {
        if (audio == null) return null
        val matches =
            tracks.filterIsInstance<Track.Audio>().filter {
                audioLanguage(it.language) ==
                    audioLanguage(audio.language)
            }
        return (matches.singleOrNull() ?: matches.singleOrNull { it.format.channels == audio.channels })?.id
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
