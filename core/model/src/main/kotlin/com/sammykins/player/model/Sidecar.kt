package com.sammykins.player.model

import java.io.IOException

data class Sidecar(
    val id: Long,
    val format: Format,
    val language: String?,
    val label: String?,
    val forced: Boolean,
    val sdh: Boolean,
) {
    enum class Format { Srt, WebVtt }
}

/** Read only on a loader thread. A companion can disappear independently of its movie. */
class SubtitleSource(
    val track: Sidecar,
    private val load: () -> ByteArray?,
) {
    fun read(): ByteArray? =
        try {
            load()?.takeIf { data ->
                // A proxy can return an HTML error page with status 200.
                val header = data.decodeToString(0, minOf(data.size, 512)).removePrefix("\uFEFF")
                data.size in 1..MAX_BYTES &&
                    when (track.format) {
                        Sidecar.Format.WebVtt -> header.startsWith("WEBVTT")
                        Sidecar.Format.Srt -> "-->" in header
                    }
            }
        } catch (_: IOException) {
            null
        }

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}
