package com.sammykins.player.model

/** The contract for a server-prepared stream. Original goes straight to the file. */
sealed interface StreamProfile {
    // Apple players accept HEVC over HLS in fragmented MP4, not MPEG-TS.
    val fragmentedMp4 get() = this is DirectStream && video.codec == "hevc"

    fun accepts(
        width: Int,
        height: Int,
    ): Boolean
}

/** Repackage the selected tracks without ever resizing or encoding the video. */
class DirectStream private constructor(
    val video: Track.Video,
    val audio: Track.Audio,
    val copyAudio: Boolean,
) : StreamProfile {
    override fun accepts(
        width: Int,
        height: Int,
    ) = width == video.format.width && height == video.format.height

    companion object {
        fun forPart(
            part: MediaPart,
            audioId: Long,
            audioFailed: Boolean = false,
        ): DirectStream? {
            if (part.titleId == null || part.is3D) return null
            val video = part.tracks.filterIsInstance<Track.Video>().singleOrNull() ?: return null
            if (video.format.width <= 0 || video.format.height <= 0 ||
                video.codec !in setOf("h264", "hevc")
            ) {
                return null
            }
            val audio = part.tracks.filterIsInstance<Track.Audio>().singleOrNull { it.id == audioId } ?: return null
            val copy = !audioFailed && audio.format.codec in setOf("aac", "ac3", "eac3")
            return DirectStream(video, audio, copy)
        }
    }
}

/** Explicit limits for this viewing only. Direct play has no limit. */
enum class StreamLimit(
    val width: Int,
    val height: Int,
    val kbps: Int,
) : StreamProfile {
    FullHD(1920, 1080, 8000),
    HD(1280, 720, 4000),
    SD(854, 480, 1500),
    ;

    override fun accepts(
        width: Int,
        height: Int,
    ) = width in 1..this.width && height in 1..this.height

    fun reduces(part: MediaPart): Boolean {
        val format = part.video?.format ?: return false
        val rate = part.averageKbps
        return !part.is3D && (format.width > width || format.height > height) &&
            (rate == null || rate > kbps)
    }
}
