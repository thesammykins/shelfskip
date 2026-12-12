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

@Composable
internal fun StatsPanel(
    stats: PlaybackStats,
    captionsAtTop: Boolean,
    bytes: Long?,
    durationMs: Long,
) {
    val resolution = if (stats.width != null && stats.height != null) "${stats.width} × ${stats.height}" else null
    val range =
        when (val range = stats.range) {
            DynamicRange.Hdr10 -> "HDR10"
            DynamicRange.Hlg -> "HLG"
            DynamicRange.Sdr -> "SDR"
            is DynamicRange.DolbyVision -> range.profile?.let { "Dolby Vision P$it" } ?: "Dolby Vision"
            null -> null
        }
    val codec = stats.videoCodec.takeUnless { it == "Dolby Vision" && range != null }
    val header = listOfNotNull(codec, resolution, range).joinToString(" · ").ifEmpty { "Video unavailable" }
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
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PlayerText(header, style = type, color = PlayerTheme.colors.primary)
                if (compact) {
                    PlayerText("$source · $rateLabel $bitrate", style = numbers)
                    PlayerText("Nominal $nominal · Rendered $rendered", style = numbers)
                    PlayerText("Dropped $drops · Buffer $buffer", style = numbers)
                } else {
                    @Composable
                    fun Reading(
                        label: String,
                        value: String,
                    ) {
                        Row {
                            PlayerText(
                                label,
                                Modifier.width(100.dp),
                                style = type,
                                color = PlayerTheme.colors.onSurfaceVariant,
                            )
                            PlayerText(value, style = numbers)
                        }
                    }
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
}
