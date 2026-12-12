package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware

@Composable
fun CatalogBackdrop(
    url: String?,
    modifier: Modifier = Modifier,
    cacheOnly: Boolean = false,
) {
    if (url != null) {
        val context = LocalContext.current
        val model =
            remember(context, url, cacheOnly) {
                if (cacheOnly) {
                    ImageRequest
                        .Builder(
                            context,
                        ).data(url)
                        .networkCachePolicy(CachePolicy.DISABLED)
                        .build()
                } else {
                    url
                }
            }
        AsyncImage(
            model,
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
fun CatalogThumbnail(
    url: String?,
    onImage: (ImageBitmap) -> Unit,
    modifier: Modifier = Modifier,
    cacheOnly: Boolean = false,
) {
    if (url == null) return
    val context = LocalContext.current
    val request =
        remember(context, url, cacheOnly) {
            ImageRequest
                .Builder(context)
                .data(url)
                .allowHardware(false) // The theme reads the poster pixels.
                .networkCachePolicy(if (cacheOnly) CachePolicy.DISABLED else CachePolicy.ENABLED)
                .build()
        }
    AsyncImage(
        request,
        contentDescription = null,
        modifier = modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        onSuccess = { (it.result.image as? BitmapImage)?.bitmap?.asImageBitmap()?.let(onImage) },
    )
}

@Composable
fun CatalogPoster(
    title: String,
    subtitle: String?,
    url: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onImage: (ImageBitmap) -> Unit = {},
) {
    Column(modifier) {
        val label = if (subtitle == null) title else "$title, $subtitle"
        MediaCard(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = focusModifier.fillMaxWidth().semantics { contentDescription = label },
        ) {
            Box(
                Modifier.fillMaxSize().background(PlayerTheme.colors.primaryContainer),
                contentAlignment = Alignment.BottomStart,
            ) {
                PlayerText(
                    title,
                    Modifier.padding(12.dp).clearAndSetSemantics {},
                    style = PlayerTheme.type.title,
                    color = PlayerTheme.colors.onPrimaryContainer,
                    maxLines = 3,
                )
                CatalogThumbnail(url, onImage)
            }
        }
        PlayerText(
            title,
            Modifier.padding(top = 8.dp).clearAndSetSemantics {},
            style = PlayerTheme.type.label,
            maxLines = 2,
        )
        if (subtitle != null) {
            PlayerText(
                subtitle,
                Modifier.clearAndSetSemantics {},
                style = PlayerTheme.type.caption,
                color = PlayerTheme.colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
