package com.sammykins.player.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PanelOver
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.playback.PlaybackStats
import java.util.Locale

private val DynamicRange.DolbyVision.profileName get() = "Dolby Vision ${profile?.let { "P$it" } ?: "profile unknown"}"

private fun DynamicRange?.description(): String =
    when (this) {
        DynamicRange.Hdr10 -> {
            "HDR10"
        }

        DynamicRange.Hlg -> {
            "HLG"
        }

        DynamicRange.Sdr -> {
            "SDR"
        }

        is DynamicRange.DolbyVision -> {
            val layer =
                when {
                    profile == 5 -> "No compatible base"
                    base != null -> "${base.description()} base"
                    else -> "Base unknown"
                }
            "$profileName · $layer"
        }

        null -> {
            "Unknown"
        }
    }

@Composable
internal fun StatsPanel(
    stats: PlaybackStats,
    captionsAtTop: Boolean,
    bytes: Long?,
    durationMs: Long,
) {
    val resolution = if (stats.width != null && stats.height != null) "${stats.width} × ${stats.height}" else null
    val file = stats.file
    val size = file?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width} × ${it.height}" }
    val header = listOfNotNull("File", size, file?.range.description()).joinToString(" · ")
    val dv = stats.range as? DynamicRange.DolbyVision
    val input =
        when {
            dv == null -> stats.videoCodec ?: "Unknown"
            dv == file?.range -> dv.profileName
            else -> dv.description()
        }
    val decoder = stats.decoder
    val codec =
        when (decoder?.mime) {
            "video/hevc" -> "HEVC"
            "video/avc" -> "H.264"
            "video/dolby-vision" -> "Dolby Vision"
            else -> decoder?.mime?.removePrefix("video/")
        }
    val screen = stats.screen
    val supported = screen?.hdrTypes?.joinToString()?.ifEmpty { "No HDR" } ?: "HDR unknown"
    val fallback =
        when (stats.fallback) {
            PlaybackStats.Fallback.VideoDecoderError -> "Decoder failed · Retried in software"
            PlaybackStats.Fallback.DolbyVisionNotAdvertised -> "Base layer · Mode has no Dolby Vision"
            PlaybackStats.Fallback.BaseReasonUnknown -> "Base layer · Reason unknown"
            PlaybackStats.Fallback.DecoderOutputsSdr -> "Decoder reports SDR from HDR input"
            null -> null
        }
    val nominal = stats.nominalFps?.let { "%.3f".format(Locale.ROOT, it).trimEnd('0').trimEnd('.') + " fps" } ?: "—"
    val rendered = stats.renderedFps?.let { "%.1f fps".format(Locale.ROOT, it) } ?: "—"
    val drops = stats.droppedFrames?.toString() ?: "—"
    val buffer = "%.1f s".format(Locale.ROOT, stats.bufferedMs / 1000.0)
    val source = stats.source?.name ?: "—"
    val rate =
        stats.averageVideoBitsPerSecond?.let { "Video avg" to it.toDouble() }
            ?: bytes?.takeIf { it > 0 && durationMs > 0 }?.let { "File avg" to it * 8000.0 / durationMs }
    val bitrate = rate?.let { "%.1f Mb/s".format(Locale.ROOT, it.second / 1_000_000) } ?: "—"
    val rateLabel = rate?.first ?: "Bitrate"
    val compact = touch()
    val type = if (compact) PlayerTheme.type.caption else PlayerTheme.type.label
    val numbers = type.copy(fontFeatureSettings = "tnum")
    Box(Modifier.fillMaxSize(), contentAlignment = if (captionsAtTop) Alignment.BottomStart else Alignment.TopStart) {
        Panel(over = PanelOver.Video) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 2.dp),
            ) {
                PlayerText(header, style = type, color = PlayerTheme.colors.primary)

                @Composable
                fun Reading(
                    label: String,
                    value: String,
                ) {
                    Row {
                        PlayerText(
                            label,
                            Modifier.width(if (compact) 94.dp else 116.dp),
                            style = type,
                            color = PlayerTheme.colors.onSurfaceVariant,
                        )
                        PlayerText(value, style = numbers)
                    }
                }
                Reading(
                    "Input",
                    listOfNotNull(resolution, input, stats.inputTransfer ?: "Transfer unknown").joinToString(" · "),
                )
                Reading("Decoder", listOfNotNull(codec, decoder?.name).joinToString(" · ").ifEmpty { "Unknown" })
                Reading("Supports", screen?.let { "${it.width} × ${it.height} · $supported" } ?: "Unknown")
                if (fallback != null) Reading("Fallback", fallback)
                Reading("HDR policy", screen?.conversionPolicy ?: "Unknown")
                Reading("Decoder out", decoder?.outputTransfer ?: "Unknown")
                Reading("Panel", "Unknown")
                screen?.hdrSdrRatio?.let { Reading("HDR/SDR ratio", "%.2f×".format(Locale.ROOT, it)) }
                Reading("Source", source)
                Reading(rateLabel, bitrate)
                Reading("Nominal", nominal)
                Reading("Rendered", rendered)
                Reading(
                    "Dropped",
                    when (stats.droppedFrames) {
                        null -> "—"
                        1 -> "1 frame"
                        else -> "$drops frames"
                    },
                )
                Reading("Buffer", buffer)
            }
        }
    }
}
