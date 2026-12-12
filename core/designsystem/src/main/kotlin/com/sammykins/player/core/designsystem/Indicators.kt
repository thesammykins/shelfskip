package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Nothing here takes focus, so Material's components are used as they are.

/** Download progress: Material's wavy bar, or the plain bar inside dense lists. */
@Composable
fun DownloadProgress(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    dense: Boolean = false,
) {
    if (dense) {
        LinearProgressIndicator(progress = progress, modifier = modifier.fillMaxWidth())
    } else {
        LinearWavyProgressIndicator(progress = progress, modifier = modifier.fillMaxWidth())
    }
}

/** Material's shape-morphing loading indicator. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Loading(modifier: Modifier = Modifier) {
    LoadingIndicator(modifier)
}

/** A profile avatar in a shape from the Expressive shape library. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Avatar(
    initial: String,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()).background(colors.tertiaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        PlayerText(initial.take(1).uppercase(), style = PlayerTheme.type.headline, color = colors.onTertiaryContainer)
    }
}
