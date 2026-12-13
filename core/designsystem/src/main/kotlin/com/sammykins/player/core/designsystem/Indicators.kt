package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Nothing here takes focus, so Material's components are used as they are.

fun time(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    val minutes = (seconds % 3600 / 60).toString()
    val rest = (seconds % 60).toString().padStart(2, '0')
    return if (seconds >= 3600) "${seconds / 3600}:${minutes.padStart(2, '0')}:$rest" else "$minutes:$rest"
}

/** The dock's time scale, held still on a title. Round time left up, so a partial second never reads 0:00. */
@Composable
fun ResumeLine(
    position: Long,
    duration: Long,
    modifier: Modifier = Modifier,
) {
    if (position !in 1 until duration) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        LinearWavyProgressIndicator(
            progress = { position.toFloat() / duration },
            modifier = Modifier.weight(1f).height(16.dp),
            trackColor = Color.White.copy(alpha = 0.45f),
            waveSpeed = 0.dp,
            wavelength = 28.dp,
            stopSize = 0.dp,
        )
        PlayerText(
            "${time(duration - position + 999)} left",
            style = PlayerTheme.type.readout,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/** A still wave marks where you stopped. Only a running transfer or countdown moves. */
@Composable
fun MediaProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val wavelength = 20.dp
    LinearWavyProgressIndicator(
        progress = { fraction },
        modifier = modifier.fillMaxWidth().height(10.dp),
        trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
        gapSize = 3.dp,
        stopSize = 0.dp,
        wavelength = wavelength,
        waveSpeed = if (active && LocalMotion.current) wavelength else 0.dp,
    )
}

/** Material's shape-morphing loading indicator. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Loading(modifier: Modifier = Modifier) {
    LoadingIndicator(modifier)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun avatarShape(variant: Int): Shape =
    when (variant % 3) {
        1 -> MaterialShapes.Cookie4Sided
        2 -> MaterialShapes.Sunny
        else -> MaterialShapes.Cookie9Sided
    }.toShape()

/** Monograms use the same outline for the fill and the remote focus ring. */
@Composable
fun Avatar(
    initial: String,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    variant: Int = 0,
) {
    val colors = MaterialTheme.colorScheme
    val (base, ink) =
        when (variant % 3) {
            1 -> colors.primaryContainer to colors.onPrimaryContainer
            2 -> colors.secondaryContainer to colors.onSecondaryContainer
            else -> colors.tertiaryContainer to colors.onTertiaryContainer
        }
    Box(
        modifier.size(size).background(base, avatarShape(variant)),
        contentAlignment = Alignment.Center,
    ) {
        PlayerText(initial.uppercase(), style = PlayerTheme.type.headline, color = ink, maxLines = 1)
    }
}
