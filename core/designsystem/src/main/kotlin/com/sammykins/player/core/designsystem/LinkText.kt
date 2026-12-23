package com.sammykins.player.core.designsystem

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import kotlin.math.roundToInt

/**
 * Text with links in it, each covering the characters in its range of [links]. Every link takes focus on its own and,
 * under focus, wears the row focus colours behind its words. [linkModifier] goes on each link's focus target, so a
 * caller can steer the remote between links.
 */
@Composable
fun LinkText(
    text: String,
    links: List<IntRange>,
    onLink: (Int) -> Unit,
    modifier: Modifier = Modifier,
    linkModifier: (Int) -> Modifier = { Modifier },
    style: TextStyle = PlayerTheme.type.body,
) {
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var focused by remember { mutableIntStateOf(-1) }
    val scheme = MaterialTheme.colorScheme
    val focus = showsFocus()
    val ink = PlayerTheme.colors.primary
    val annotated =
        remember(text, links, focused, focus, scheme, ink) {
            buildAnnotatedString {
                append(text)
                links.forEachIndexed { index, range ->
                    val span =
                        if (index == focused && focus) {
                            SpanStyle(color = scheme.inverseOnSurface)
                        } else {
                            SpanStyle(color = ink, textDecoration = TextDecoration.Underline)
                        }
                    addStyle(span, range.first, range.last + 1)
                }
            }
        }
    val density = LocalDensity.current
    val clear =
        ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
            pressedContainerColor = Color.Transparent,
        )
    val corner = with(density) { 4.dp.toPx() }
    Box(modifier) {
        Text(
            annotated,
            Modifier.drawBehind {
                val current = textLayout ?: return@drawBehind
                links.getOrNull(focused)?.takeIf { focus }?.let { range ->
                    segments(current, range).forEach {
                        // No padding past the glyphs, or the pill would hide punctuation such as a following comma.
                        drawRoundRect(scheme.inverseSurface, it.topLeft, it.size, CornerRadius(corner))
                    }
                }
            },
            color = LocalContentColor.current,
            style = style,
            onTextLayout = { textLayout = it },
        )
        links.forEachIndexed { index, range ->
            val words = text.substring(range.first, range.last + 1)
            // Every link has a focus target from the first frame. Its place is read while laying out, so it follows the
            // text without waiting for another composition.
            val parts = textLayout?.let { segments(it, range).size }?.coerceAtLeast(1) ?: 1
            repeat(parts) { part ->
                fun rect() = textLayout?.let { segments(it, range).getOrNull(part) } ?: Rect.Zero
                val place =
                    Modifier
                        .offset { rect().let { IntOffset(it.left.roundToInt(), it.top.roundToInt()) } }
                        .layout { measurable, _ ->
                            val r = rect()
                            val size = Constraints.fixed(r.width.roundToInt(), r.height.roundToInt())
                            val placeable = measurable.measure(size)
                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                        }
                if (part == 0) {
                    ClickSurface(
                        onClick = { onLink(index) },
                        modifier =
                            place
                                .then(linkModifier(index))
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        focused = index
                                    } else if (focused == index) {
                                        focused = -1
                                    }
                                }.semantics { contentDescription = "$words, link" },
                        cue = Cue.Open,
                        colors = clear,
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                    ) {}
                } else {
                    // A link that wraps answers a tap on its later lines too, but takes focus once.
                    Box(place.clearAndSetSemantics {}.pointerInput(index) { detectTapGestures { onLink(index) } })
                }
            }
        }
    }
}

/** One rectangle per line the range covers, in the text's own coordinates. */
private fun segments(
    layout: TextLayoutResult,
    range: IntRange,
): List<Rect> {
    val length = layout.layoutInput.text.length
    if (range.isEmpty() || range.last >= length) return emptyList()
    val first = layout.getLineForOffset(range.first)
    val last = layout.getLineForOffset(range.last)
    return (first..last).map { line ->
        val left = if (line == first) layout.getBoundingBox(range.first).left else layout.getLineLeft(line)
        val right = if (line == last) layout.getBoundingBox(range.last).right else layout.getLineRight(line)
        Rect(minOf(left, right), layout.getLineTop(line), maxOf(left, right), layout.getLineBottom(line))
    }
}

private class LinkLook : PreviewParameterProvider<Pair<DisplayProfile, PanelTheme>> {
    override val values =
        DisplayProfile.entries.asSequence().flatMap { profile -> PanelTheme.entries.map { profile to it } }
}

@Preview(widthDp = 420, heightDp = 220)
@Preview(widthDp = 320, heightDp = 300, fontScale = 1.6f)
@Composable
private fun LinkTextFocus(
    @PreviewParameter(LinkLook::class) look: Pair<DisplayProfile, PanelTheme>,
) = PlayerTheme(look.first, panelTheme = look.second) {
    val focus = remember { FocusRequester() }
    PlayerBackground {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val first = "This adds to 0.1.395, which brought Live TV, several Plex servers together and Direct Stream."
            LinkText(first, listOf(13..19), {}, linkModifier = { Modifier.focusRequester(focus) })
            val second = "See the changelog for every change, or download the immersive Quest APK."
            LinkText(second, listOf(8..16, 39..70), {})
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
