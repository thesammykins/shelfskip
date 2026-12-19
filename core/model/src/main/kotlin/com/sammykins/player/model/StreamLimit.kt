package com.sammykins.player.model

/** Explicit limits for this viewing only. Direct play has no limit. */
enum class StreamLimit(
    val width: Int,
    val height: Int,
    val kbps: Int,
) {
    FullHD(1920, 1080, 8000),
    HD(1280, 720, 4000),
    SD(854, 480, 1500),
    ;

    fun reduces(part: MediaPart): Boolean {
        val format = part.video?.format ?: return false
        val rate =
            part.bitrateKbps?.takeIf { it > 0 } ?: part.size?.let { bytes ->
                part.durationMs?.takeIf { it > 0 }?.let { (bytes * 8.0 / it).toInt() }
            }
        return format.stereo == null && (format.width > width || format.height > height) &&
            (rate == null || rate > kbps)
    }
}
