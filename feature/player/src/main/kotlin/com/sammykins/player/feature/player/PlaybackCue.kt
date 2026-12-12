package com.sammykins.player.feature.player

import com.sammykins.player.model.Marker
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues

internal sealed interface Cue {
    data class Skip(
        val marker: Marker,
    ) : Cue

    data class UpNext(
        val skipCredits: Marker.Credits? = null,
    ) : Cue
}

internal fun Marker.isActive(
    position: Long,
    duration: Long,
) = position in startMs..<(minOf(endMs, duration) - 1_000)

/** A final marker can open Up Next early. Otherwise, even the last seconds may contain story. */
internal fun cueAt(
    position: Long,
    markers: List<Marker>,
    duration: Long,
    preferences: PlaybackCues,
    offerNext: Boolean,
): Cue? {
    val finalCredits = markers.lastOrNull { it is Marker.Credits } as? Marker.Credits
    val manual =
        markers.firstOrNull {
            it.isActive(
                position,
                duration,
            ) && preferences.skipMode(it) == MarkerSkip.Manual
        }
    return when {
        offerNext && finalCredits?.final == true && position in finalCredits.startMs..<duration -> {
            Cue.UpNext(finalCredits.takeIf { it == manual })
        }

        manual != null -> {
            Cue.Skip(manual)
        }

        else -> {
            null
        }
    }
}
