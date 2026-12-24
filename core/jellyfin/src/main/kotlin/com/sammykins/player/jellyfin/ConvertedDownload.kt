package com.sammykins.player.jellyfin

import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SubtitleSource
import okhttp3.Request
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import kotlin.math.abs

private const val PACKET = 188
private const val AUDIO_BITS = 384_000

/** A smaller copy that Jellyfin makes as it downloads. Nobody knows its size until it ends. */
class ConvertedDownload internal constructor(
    val body: InputStream,
    /** The file's text subtitles, including those a conversion leaves out. */
    val subtitles: List<SubtitleSource>,
    private val durationMs: Long,
) {
    /** A conversion that fails partway ends like a finished one, so go by how long the file at [path] runs. */
    fun matches(path: String): Boolean =
        RandomAccessFile(path, "r").use { file ->
            val length = file.transportStreamMs() ?: return false
            abs(length - durationMs) < 10_000
        }
}

/** What this viewer may save. The stream address doesn't check whether they may ask for conversions. */
fun Jellyfin.downloadQualities(): List<DownloadQuality> {
    val policy = policy()

    fun may(setting: String) = policy.text(setting) == "true"
    return when {
        !may("EnableContentDownloading") -> emptyList()
        may("EnableVideoPlaybackTranscoding") && may("EnableAudioPlaybackTranscoding") -> DownloadQuality.entries
        else -> listOf(DownloadQuality.Original)
    }
}

fun Jellyfin.convertedDownload(
    part: MediaPart,
    quality: DownloadQuality,
): ConvertedDownload {
    require(quality != DownloadQuality.Original)
    if (quality !in downloadQualities()) throw SourceRefused("Conversion is disabled for this viewer")
    val item = requireNotNull(part.titleId)
    val source = get("Items/$item").rows("MediaSources").single { it.text("Id") == part.id }
    val device = "download"
    val session = UUID.randomUUID().toString()
    val url =
        url(
            "Videos/$item/stream.ts",
            "static" to "false",
            "context" to "Static",
            "mediaSourceId" to part.id,
            "deviceId" to device,
            "playSessionId" to session,
            "videoCodec" to "h264",
            "audioCodec" to "aac",
            // The track this viewer's language settings pick.
            "audioStreamIndex" to source.text("DefaultAudioStreamIndex"),
            "maxAudioChannels" to "6",
            "audioBitRate" to AUDIO_BITS.toString(),
            "maxWidth" to quality.width.toString(),
            "maxHeight" to quality.height.toString(),
            "videoBitRate" to (quality.kbps * 1000 - AUDIO_BITS).toString(),
        )
    // The first bytes of a slow conversion can take a while.
    val response = patient(60).newCall(Request.Builder().url(url).build()).execute()
    if (!response.isSuccessful) {
        response.close()
        throw JellyfinError(response.code, authentication = false)
    }
    val body =
        object : FilterInputStream(response.body.byteStream()) {
            override fun close() {
                super.close()
                val stop = url("Videos/ActiveEncodings", "deviceId" to device, "playSessionId" to session)
                val request =
                    Request
                        .Builder()
                        .url(stop)
                        .delete()
                        .build()
                calls.newCall(request).execute().close()
            }
        }
    val subtitles = source.rows("MediaStreams").sidecars()
    return ConvertedDownload(body, subtitles(part.copy(sidecars = subtitles)), requireNotNull(part.durationMs))
}

/** From a transport stream's first clock reference to its last, or null when this isn't one. */
private fun RandomAccessFile.transportStreamMs(): Long? {
    fun clocks(from: Long): List<Pair<Int, Long>> {
        val bytes = ByteArray(minOf(length() - from, 5_000L * PACKET).toInt())
        seek(from)
        readFully(bytes)

        fun byte(at: Int) = bytes[at].toInt() and 0xff
        return (0..bytes.size - PACKET step PACKET).mapNotNull { p ->
            if (byte(p) != 0x47) throw IOException("Not a transport stream")
            val clocked = byte(p + 3) and 0x20 != 0 && byte(p + 4) >= 7 && byte(p + 5) and 0x10 != 0
            if (!clocked) return@mapNotNull null
            val base =
                (6..9).fold(0L) { sum, i -> (sum shl 8) or byte(p + i).toLong() } shl 1 or (byte(p + 10) shr 7).toLong()
            ((byte(p + 1) and 0x1f shl 8) or byte(p + 2)) to base / 90
        }
    }
    val packets = length() / PACKET
    return try {
        val (stream, start) = clocks(0).firstOrNull() ?: return null
        val end = clocks((packets - 5_000).coerceAtLeast(0) * PACKET).last { it.first == stream }.second
        end - start
    } catch (_: IOException) {
        null
    } catch (_: NoSuchElementException) {
        null
    }
}
