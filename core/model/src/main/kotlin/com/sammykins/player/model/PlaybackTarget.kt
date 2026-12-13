package com.sammykins.player.model

enum class Decoding { Hardware, Unknown, Fallback }

enum class RangeSupport { Native, Converted, Unknown, Unsupported }

/** A snapshot for one automatic choice. No capability is a veto on the only original. */
class PlaybackTarget(
    private val screen: Resolution = Resolution.UHD,
    private val range: (DynamicRange) -> RangeSupport = { RangeSupport.Unknown },
    private val decoding: (Track.Video) -> Decoding = { Decoding.Unknown },
    private val bandwidthKbps: Long? = null,
) {
    private inner class Candidate(
        val part: MediaPart,
    ) {
        private val video = part.video
        val resolution = video?.format?.resolution ?: Resolution.UNKNOWN
        val output = video?.let { range(it.format.range) } ?: RangeSupport.Unknown
        val nativeHdr = output == RangeSupport.Native && video?.format?.range != DynamicRange.Sdr
        val decoder = video?.let(decoding) ?: Decoding.Unknown
        val rate =
            part.bitrateKbps?.toLong() ?: part.size?.takeIf { it > 0 }?.let { bytes ->
                part.durationMs?.takeIf { it > 0 }?.let { (bytes * 8.0 / it).toLong() }
            }
    }

    internal fun best(parts: List<MediaPart>): MediaPart {
        val candidates = parts.map(::Candidate)
        // Averages miss peaks. Only prefer a smaller stream when it demonstrably fits with headroom.
        val budget = (bandwidthKbps ?: 0L) * 4 / 5
        val compareRates = candidates.any { it.rate in 1..budget } && candidates.any { (it.rate ?: 0) > budget }
        return candidates
            .minWith(
                compareBy<Candidate> { it.output == RangeSupport.Unsupported }
                    .thenBy { it.decoder == Decoding.Fallback }
                    .thenBy { compareRates && it.rate !in 1..budget }
                    .thenBy { it.decoder }
                    .thenBy { maxOf(it.resolution, screen) }
                    .thenBy { it.output }
                    .thenByDescending { it.nativeHdr }
                    .thenBy { it.resolution < screen },
            ).part
    }
}
