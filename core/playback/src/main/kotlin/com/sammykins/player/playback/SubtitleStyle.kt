package com.sammykins.player.playback

import android.graphics.Color
import android.util.TypedValue
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.sammykins.player.core.playback.R

data class SubtitleStyle(
    val size: Size = Size.Original,
    val colour: Colour = Colour.Original,
    val background: Background = Background.Original,
    val position: Position = Position.Original,
) {
    enum class Size(
        val scale: Float,
    ) {
        Small(0.8f),
        Original(1f),
        Large(1.25f),
        ExtraLarge(1.5f),
    }

    enum class Colour { Original, White, Yellow, Cyan }

    enum class Background { Original, None, Translucent, Black }

    enum class Position { Original, Raised, Top }
}

/** Render a text cue through the same view and placement rules as playback, at a readable sample size. */
@OptIn(UnstableApi::class)
@Composable
fun SubtitleSample(
    style: SubtitleStyle,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
) {
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    Box(modifier.fillMaxWidth().height(108.dp * scale).clip(RoundedCornerShape(16.dp))) {
        Image(
            painterResource(R.drawable.subtitle_scene),
            null,
            Modifier.matchParentSize(),
            contentScale = ContentScale.Crop,
        )
        if (visible) {
            AndroidView(
                factory = { SubtitleView(it) },
                modifier = Modifier.matchParentSize(),
                update = { view ->
                    val cue = Cue.Builder().setText("There’s the last of the light.").build()
                    view.applyStyle(style)
                    view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, 17f * style.size.scale)
                    view.setCues(style.place(listOf(cue)))
                },
            )
        }
    }
}

@OptIn(UnstableApi::class)
internal fun SubtitleView.applyStyle(style: SubtitleStyle) {
    val original = CaptionStyleCompat.DEFAULT
    val foreground =
        when (style.colour) {
            SubtitleStyle.Colour.Original -> original.foregroundColor
            SubtitleStyle.Colour.White -> Color.WHITE
            SubtitleStyle.Colour.Yellow -> Color.YELLOW
            SubtitleStyle.Colour.Cyan -> Color.CYAN
        }
    val background =
        when (style.background) {
            SubtitleStyle.Background.Original -> original.backgroundColor
            SubtitleStyle.Background.None -> Color.TRANSPARENT
            SubtitleStyle.Background.Translucent -> 0x99000000.toInt()
            SubtitleStyle.Background.Black -> Color.BLACK
        }
    setApplyEmbeddedStyles(
        style.colour == SubtitleStyle.Colour.Original && style.background == SubtitleStyle.Background.Original,
    )
    setApplyEmbeddedFontSizes(style.size == SubtitleStyle.Size.Original)
    setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * style.size.scale)
    val edge = if (background == Color.TRANSPARENT) CaptionStyleCompat.EDGE_TYPE_OUTLINE else original.edgeType
    setStyle(CaptionStyleCompat(foreground, background, original.windowColor, edge, Color.BLACK, original.typeface))
}

@OptIn(UnstableApi::class)
internal fun SubtitleStyle.place(cues: List<Cue>): List<Cue> {
    if (position == SubtitleStyle.Position.Original && size == SubtitleStyle.Size.Original) return cues
    return cues.map { cue ->
        val builder = cue.buildUpon()
        // NextLib supplies cropped libass and image cues, anchored at their top left.
        // Scale their bounds, never the video or the bitmap pixels themselves.
        if (cue.bitmap != null && cue.size > 0 && cue.bitmapHeight > 0) {
            val factor = minOf(size.scale, 1f / maxOf(cue.size, cue.bitmapHeight))
            val width = cue.size * factor
            val height = cue.bitmapHeight * factor
            val x = cue.position + (cue.size - width) / 2
            val y =
                when (position) {
                    SubtitleStyle.Position.Original -> cue.line + (cue.bitmapHeight - height) / 2
                    SubtitleStyle.Position.Raised -> cue.line + cue.bitmapHeight - height - 0.12f
                    SubtitleStyle.Position.Top -> 0.06f
                }
            builder
                .setSize(width)
                .setBitmapHeight(height)
                .setPosition(x.coerceIn(0f, (1f - width).coerceAtLeast(0f)))
                .setLine(y.coerceIn(0f, (1f - height).coerceAtLeast(0f)), Cue.LINE_TYPE_FRACTION)
        } else {
            when (position) {
                SubtitleStyle.Position.Original -> {
                    Unit
                }

                SubtitleStyle.Position.Raised -> {
                    builder
                        .setLine(
                            0.8f,
                            Cue.LINE_TYPE_FRACTION,
                        ).setLineAnchor(Cue.ANCHOR_TYPE_END)
                }

                SubtitleStyle.Position.Top -> {
                    builder
                        .setLine(
                            0.06f,
                            Cue.LINE_TYPE_FRACTION,
                        ).setLineAnchor(Cue.ANCHOR_TYPE_START)
                }
            }
        }
        builder.build()
    }
}
