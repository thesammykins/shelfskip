package com.sammykins.player.core.designsystem

import android.graphics.Matrix
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.sin

private val expand = CubicBezierEasing(0.3f, 0f, 0.22f, 1f)

internal fun smooth(
    time: Float,
    start: Float,
    end: Float,
): Float {
    val t = ((time - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** The bars and play point in PlayerIcons.Shelfskip, centred in its 36 × 32 viewport. */
internal class OpeningMark(
    private val unit: Float,
    private val landing: Landing?,
) {
    private val bars =
        listOf(Rect(-16.5f, -9.5f, -11.5f, 9.5f), Rect(-9.5f, -12.5f, -4.5f, 12.5f), Rect(0f, -13.5f, 17.5f, 13.5f))
    private val stops = floatArrayOf(0f, 0.25f, 0.55f, 1f)
    private val opacity = floatArrayOf(0.4f, 0.7f, 1f)
    private val lift = floatArrayOf(6f, 17f, 10f)
    private val mask = Path()
    private val shader = landing?.let { ImageShader(it.image) }
    private val brush = shader?.let { ShaderBrush(it) }
    private val matrix = Matrix()

    fun DrawScope.draw(
        anchor: Offset,
        color: Color,
        phase: Float,
        time: Float,
    ) {
        // Clear the wordmark before crossing it, then land before the underlying controls fade in.
        val gather = expand.transform(((time - 64f) / 240f).coerceIn(0f, 1f))
        val open = expand.transform(((time - 136f) / 344f).coerceIn(0f, 1f))
        val arrive = expand.transform(((time - 390f) / 330f).coerceIn(0f, 1f))
        val join = smooth(time, 455f, 720f)
        val origin = lerp(anchor, center, gather)
        val width = minOf(360.dp.toPx(), size.width * 0.78f, size.height * 1.4f)
        val window = Rect(center - Offset(width / 2, width / 4), Size(width, width / 2))
        val crop = if (landing == null) window else lerp(window, landing.bounds, arrive)
        val gap = lerp(12.dp.toPx(), 0f, join)
        val span = crop.width - 2 * gap
        val radius = lerp(2.5f * unit, 24.dp.toPx(), open)
        val inside = lerp(radius, 0f, join)
        val outer = if (landing?.expanded == true) 32.dp.toPx() else 12.dp.toPx()
        val far = if (landing?.expanded == true) 16.dp.toPx() else outer
        val rtl = layoutDirection == LayoutDirection.Rtl
        mask.rewind()
        for ((index, bar) in bars.withIndex()) {
            val cycle = (phase + 1530 - index * 113) % 1530
            val beat = if (cycle < 506) sin(PI * cycle / 506).toFloat() else 0f
            val pulse = beat * beat * (1f - smooth(time, 0f, 180f))
            val left = origin.x + (bar.left + pulse * if (index == 2) 3.5f else -1f) * unit
            val half = (bar.bottom + if (index == 2) 0f else 3 * pulse) * unit
            val source = Rect(left, origin.y - half, left + bar.width * unit, origin.y + half)
            val offset = crop.left + gap * index
            val bounce = sin(PI * smooth(time, 112f + 35 * index, 412f + 35 * index)).toFloat() * lift[index] * density
            val pane = Rect(offset + stops[index] * span, crop.top, offset + stops[index + 1] * span, crop.bottom)
            val rect = lerp(source, pane, open).translate(0f, -bounce)
            val l = if (index == 0) lerp(radius, if (rtl) far else outer, arrive) else inside
            val r = if (index == 2) lerp(radius, if (rtl) outer else far, arrive) else inside
            if (index == 2) {
                mask.point(rect, open, l, r)
            } else {
                val a = CornerRadius(l)
                val b = CornerRadius(r)
                mask.addRoundRect(RoundRect(rect, a, b, b, a))
            }
            if (open == 0f) {
                val brighten = maxOf(pulse * 0.6f, smooth(time, 36f, 136f))
                drawPath(mask, color, alpha = lerp(opacity[index], 1f, brighten))
                mask.rewind()
            }
        }
        if (open == 0f) return
        val picture = smooth(time, 162f, 358f)
        drawPath(mask, color, alpha = 1f - picture)
        if (landing == null || shader == null || brush == null) return
        // One shader spans all three windows. Drawing the path keeps the curved edges antialiased.
        val image = landing.image
        val scale = maxOf(crop.width / image.width, (crop.height + 44.dp.toPx() * (1 - arrive)) / image.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(crop.center.x - image.width * scale / 2, crop.center.y - image.height * scale / 2)
        shader.setLocalMatrix(matrix)
        drawPath(mask, brush, alpha = picture)
        if (landing.expanded && arrive > 0f) {
            val bottom = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), crop.top, crop.bottom)
            val side = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), crop.left, crop.right)
            drawPath(mask, bottom, alpha = 0.8f * arrive)
            drawPath(mask, side, alpha = 0.67f * arrive)
        }
    }
}

/** Split the rounded tip into two tangent curves. The edge between them grows into the poster's side. */
private fun Path.point(
    rect: Rect,
    open: Float,
    left: Float,
    right: Float,
) {
    val a = lerp(3f / 17.5f * rect.width, left, open)
    val b = lerp(1.5f / 27f * rect.height, left, open)
    val corner = (1 - open) * rect.height / 18f
    val edge = (1 - open) * 10.5f / 27f * rect.height
    val near = lerp(1.5f / 17.5f * rect.width, right, open)
    val tip = lerp(rect.height / 2, right, open)
    moveTo(rect.left, rect.top + b)
    quadraticTo(rect.left, rect.top - corner, rect.left + a, rect.top + corner / 3)
    lineTo(rect.right - near, rect.top + edge)
    quadraticTo(rect.right, rect.top + edge + corner, rect.right, rect.top + tip)
    lineTo(rect.right, rect.bottom - tip)
    quadraticTo(rect.right, rect.bottom - edge - corner, rect.right - near, rect.bottom - edge)
    lineTo(rect.left + a, rect.bottom - corner / 3)
    quadraticTo(rect.left, rect.bottom + corner, rect.left, rect.bottom - b)
    close()
}
