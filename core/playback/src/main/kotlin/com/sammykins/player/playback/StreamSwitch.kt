package com.sammykins.player.playback

import com.sammykins.player.model.audioLanguage
import kotlin.math.abs

/**
 * Media3 plays on without a track it has no decoder for. Name the first kind that has no playable track.
 * It leaves out a codec it can't name, so a [pictured] file can load with sound alone and an [audible] one in silence.
 */
internal fun skippedTrack(
    video: List<Boolean>,
    audio: List<Boolean>,
    pictured: Boolean,
    audible: Boolean,
): Incompatibility? =
    when {
        video.isEmpty() && pictured && audio.isNotEmpty() -> Incompatibility.Video
        video.isNotEmpty() && video.none { it } -> Incompatibility.Video
        audio.isEmpty() && audible && video.isNotEmpty() -> Incompatibility.Audio
        audio.isNotEmpty() && audio.none { it } -> Incompatibility.Audio
        else -> null
    }

/** An unreadable container never offered its subtitles, so the viewer's settings still decide. */
internal fun PlaybackState.hidesText(
    subtitle: PlaybackTrack?,
    disabled: Boolean,
) = if (incompatibleOriginal == Incompatibility.Container) disabled else subtitle == null

/** Reject a rendered candidate if it lost the viewing position or any selected track. */
internal fun replacementTracks(
    requestedMs: Long,
    renderedMs: Long,
    converted: Boolean,
    audio: PlaybackTrack?,
    subtitle: PlaybackTrack?,
    available: List<PlaybackTrack>,
): List<PlaybackTrack>? {
    if (abs(renderedMs - requestedMs) > 2000L) return null
    val (sounds, text) = available.filter { it.onlineId == null }.partition { it.mime?.startsWith("audio/") == true }
    val sound =
        when {
            // The server has already selected the original track by ID and downmixed it.
            converted -> sounds.singleOrNull() ?: return null

            audio != null -> sounds.match(audio) ?: return null

            else -> null
        }
    val captions =
        when {
            subtitle == null -> null
            converted -> text.singleOrNull { it.sidecarId != null && it.sidecarId == subtitle.sidecarId } ?: return null
            else -> text.match(subtitle) ?: return null
        }
    return listOfNotNull(sound, captions)
}

private fun List<PlaybackTrack>.match(wanted: PlaybackTrack): PlaybackTrack? {
    if (wanted.sidecarId != null) singleOrNull { it.sidecarId == wanted.sidecarId }?.let { return it }
    val matches =
        filter {
            audioLanguage(it.language) == audioLanguage(wanted.language) && it.commentary == wanted.commentary &&
                it.forced == wanted.forced && it.sdh == wanted.sdh
        }
    return matches.singleOrNull()
        ?: matches.singleOrNull { it.label == wanted.label && it.channels == wanted.channels }
}
