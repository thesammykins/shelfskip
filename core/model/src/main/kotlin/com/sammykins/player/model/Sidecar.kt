package com.sammykins.player.model

import java.io.IOException
import java.nio.ByteBuffer

data class Sidecar(
    val id: Long,
    val format: Format,
    val language: String?,
    val label: String?,
    val forced: Boolean,
    val sdh: Boolean,
) {
    enum class Format(
        val extension: String,
    ) {
        Srt("srt"),
        WebVtt("vtt"),
        Ass("ass"),
        Ssa("ssa"),
        Smi("smi"),
        ;

        companion object {
            fun fromCodec(codec: String?): Format? =
                when (codec?.lowercase()) {
                    "srt", "subrip" -> Srt
                    "vtt", "webvtt" -> WebVtt
                    "ass" -> Ass
                    "ssa" -> Ssa
                    "smi", "sami" -> Smi
                    else -> null
                }
        }
    }
}

/** Read only on a loader thread. A companion can disappear independently of its movie. */
class SubtitleSource(
    track: Sidecar,
    private val load: () -> ByteArray?,
) {
    private val input = track.format

    // Playback and the offline manifest both describe the bytes returned by read().
    val track = if (input == Sidecar.Format.Smi) track.copy(format = Sidecar.Format.WebVtt) else track

    fun read(): ByteArray? =
        try {
            load()?.takeIf { it.size in 1..MAX_BYTES }?.let { data ->
                // A proxy can return an HTML error page with status 200.
                val header = data.decodeToString(0, minOf(data.size, 512)).removePrefix("\uFEFF")
                when (input) {
                    Sidecar.Format.WebVtt -> data.takeIf { header.startsWith("WEBVTT") }
                    Sidecar.Format.Srt -> data.takeIf { "-->" in header }
                    Sidecar.Format.Ass, Sidecar.Format.Ssa -> data.takeIf { data.document().isSubtitleScript() }
                    Sidecar.Format.Smi -> data.document().samiToWebVtt(track.language)
                }
            }
        } catch (_: IOException) {
            null
        }

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}

// Media3 and NextLib recognise UTF-16 only with a byte order mark.
private fun ByteArray.document(): String {
    val bytes = ByteBuffer.wrap(this)
    if (size >= 2 && (bytes.getChar(0) == '\uFEFF' || bytes.getChar(0) == '\uFFFE')) {
        return Charsets.UTF_16
            .newDecoder()
            .decode(bytes)
            .toString()
    }
    return decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
}

private val scriptTime = Regex("""(\d{1,4}):([0-5]?\d):([0-5]?\d)[.:](\d{1,2})""")

private fun String.centiseconds(): Long? {
    val (h, m, s, cs) = scriptTime.matchEntire(trim())?.destructured ?: return null
    return ((h.toLong() * 60 + m.toInt()) * 60 + s.toInt()) * 100 + cs.toInt()
}

/** NextLib forwards the script to libass but reads its duration with Media3 first. */
private fun String.isSubtitleScript(): Boolean {
    val lines = lineSequence().iterator()
    val header = lines.asSequence().firstOrNull { it.isNotBlank() && !it.startsWith(';') }
    if (!header?.trim().equals("[Script Info]", true)) return false
    if (!lines.asSequence().any { it.trim().equals("[Events]", true) }) return false
    var fields = emptyList<String>()
    var timed = false
    for (line in lines) {
        if (line.startsWith("Format:")) {
            fields =
                line
                    .substringAfter(':')
                    .lowercase()
                    .split(',')
                    .map { it.trim() }
            if ("text" !in fields) return false
        }
        if (!line.startsWith("Dialogue:")) continue
        if (fields.isEmpty()) return false
        val values = line.substringAfter(':').split(',', limit = fields.size)
        if (values.size != fields.size) continue
        val start = values.getOrNull(fields.indexOf("start"))?.centiseconds() ?: return false
        val end = values.getOrNull(fields.indexOf("end"))?.centiseconds() ?: return false
        if (end > start) timed = true
    }
    return timed
}

/** An online result. Download only on explicit selection. */
class SubtitleMatch(
    val track: Sidecar,
    val provider: String?,
    val download: suspend () -> SubtitleSource,
)
