package com.sammykins.player.plex

import com.sammykins.player.model.Marker

/** PMS LibraryVideoPlayedAtBehaviour. A chapter guessed by the player is never a server marker. */
internal class VideoCompletion(
    threshold: Int?,
    behaviour: Int?,
) {
    private val percent = threshold?.takeIf { it in 1..100 } ?: 90
    private val mode = behaviour?.takeIf { it in 0..3 } ?: 3

    fun position(
        duration: Long,
        markers: List<Marker>,
    ): Long? {
        if (duration <= 0) return null
        val threshold = duration / 100 * percent + (duration % 100 * percent + 99) / 100
        val credits = markers.filterIsInstance<Marker.Credits>().filter { it.startMs in 1 until duration }
        val first = credits.minOfOrNull { it.startMs } ?: return threshold
        return when (mode) {
            0 -> threshold
            1 -> credits.filter { it.final }.maxOfOrNull { it.startMs } ?: threshold
            2 -> first
            else -> minOf(first, threshold)
        }
    }
}
