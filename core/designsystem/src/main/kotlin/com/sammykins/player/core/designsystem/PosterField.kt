package com.sammykins.player.core.designsystem

import com.materialkolor.ktx.SampledPixels
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Geometry shared by every title at this aspect ratio. No artwork or viewer data in this cache. */
internal class PosterField(
    val width: Int,
    val height: Int,
) {
    private val x = DoubleArray(width * height)
    private val y = DoubleArray(x.size)
    private val light = DoubleArray(x.size)

    init {
        for (i in x.indices) {
            val u = (i % width).toDouble() / width
            val v = (i / width).toDouble() / height
            // Bend the colour boundaries, not the grain. The texture stays still across fades.
            x[i] = u + 0.35 * (0.17 * sin(5 * v + 3 * u) + 0.13 * sin(8 * v - 3 * u) + 0.055 * cos(13 * u + 8 * v))
            y[i] = v + 0.35 * (0.21 * cos(4 * u - 3 * v) + 0.16 * sin(8 * u + 4 * v) + 0.037 * cos(10 * v - 7 * u))
            light[i] = 0.78 + 0.18 * cos(u * 5 + v * 3.4 - 4.8) + 0.15 * cos(v * 8 + u * 4) - 0.14 * v
        }
    }

    fun render(
        mode: PosterBackground,
        sample: SampledPixels,
        colours: List<Int>,
        projector: Boolean,
    ): IntArray? {
        val pixels =
            when (mode) {
                PosterBackground.Grain -> if (colours.isEmpty()) return null else gradient(sample, colours)
                PosterBackground.Frosted -> softenedCrop(sample)
            }
        val frost = mode == PosterBackground.Frosted
        val saturation = if (frost) 1.19 else 1.32
        for (i in pixels.indices) {
            val pixel = pixels[i]
            val grey = 0.22 * pixel.red + 0.7 * pixel.green + 0.08 * pixel.blue
            val r = (grey + (pixel.red - grey) * saturation).coerceAtLeast(0.0)
            val g = (grey + (pixel.green - grey) * saturation).coerceAtLeast(0.0)
            val b = (grey + (pixel.blue - grey) * saturation).coerceAtLeast(0.0)
            // Roll off highlights so the quiet text role stays legible even on a white poster.
            val energy = sqrt(0.21 * r * r + 0.715 * g * g + 0.075 * b * b)
            var gain =
                if (frost) {
                    min(0.86, 109 / (energy + 33)) * (0.85 + light[i] * 0.08 - 0.18 * (i / width) / height)
                } else {
                    min(1.23, 112 / (energy + 33)) * light[i]
                }
            if (projector) gain *= 0.74
            val peak = gain * energy - 58
            if (peak > 0) gain = (58 + 14 * peak / (peak + 14)) / energy
            pixels[i] = rgb(7 + r * gain, 6 + g * gain, 9 + b * gain)
        }
        return pixels
    }

    private fun gradient(
        sample: SampledPixels,
        colours: List<Int>,
    ): IntArray {
        val stops = Array(colours.size) { anchor(sample, colours[it], it) }
        return IntArray(x.size) { i ->
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            var total = 0.0
            for (stop in stops) {
                val dx = stop.x - x[i]
                val dy = stop.y - y[i]
                val distance = 0.105 + dx * dx + dy * dy
                val weight = stop.weight / (distance * distance * distance)
                red += stop.colour.red * weight
                green += stop.colour.green * weight
                blue += stop.colour.blue * weight
                total += weight
            }
            rgb(red / total, green / total, blue / total)
        }
    }

    /** Crop once, then three separable box passes approximate the frosted poster without a live blur. */
    fun softenedCrop(sample: SampledPixels): IntArray {
        val scale = min(sample.width.toDouble() / width, sample.height.toDouble() / height)
        val left = (sample.width - width * scale) * 0.5
        val top = (sample.height - height * scale) * 0.41
        val pixels =
            IntArray(x.size) { i ->
                val sx = (left + (i % width + 0.5) * scale).toInt()
                val sy = (top + (i / width + 0.5) * scale).toInt()
                sample.pixels[sy * sample.width + sx]
            }
        // Keep the stand-in soft even at the top. Both passes use the original screen row.
        val base = (min(width, height) / 24.0).coerceAtLeast(1.0)
        val radii =
            DoubleArray(height) { row ->
                base * (0.78 + 0.72 * smooth((row + 0.5f) / height, 0.12f, 0.95f))
            }
        val scratch = IntArray(pixels.size)
        repeat(3) {
            blur(pixels, scratch, width, radii, vertical = false)
            blur(scratch, pixels, height, radii, vertical = true)
        }
        return pixels
    }
}

// A 20 × 20 sample gives each colour a centre of mass. Spread nearby centres a little so a small
// patch of sky or a brightly lit face can still colour a corner of the screen.
private val offsetX = doubleArrayOf(0.06, -0.14, 0.13, -0.18, 0.15)
private val offsetY = doubleArrayOf(-0.12, 0.11, -0.09, 0.09, -0.08)
private val importance = doubleArrayOf(1.6, 1.2, 0.7, 0.5, 0.4)

private class Stop(
    val colour: Int,
    val x: Double,
    val y: Double,
    val weight: Double,
)

private fun anchor(
    sample: SampledPixels,
    colour: Int,
    index: Int,
): Stop {
    var sumX = 0.0
    var sumY = 0.0
    var sum = 0.0
    for (row in 0 until 20) {
        val y = (2 * row + 1) * sample.height / 40
        for (col in 0 until 20) {
            val x = (2 * col + 1) * sample.width / 40
            val pixel = sample.pixels[y * sample.width + x]
            val r = pixel.red - colour.red
            val g = pixel.green - colour.green
            val b = pixel.blue - colour.blue
            val distance = 640.0 + r * r + g * g + b * b
            val weight = 1 / (distance * distance)
            sumX += x * weight
            sumY += y * weight
            sum += weight
        }
    }
    val x = (sumX * 100 / (sum * sample.width)).roundToInt()
    val y = (sumY * 100 / (sum * sample.height)).roundToInt()
    val chroma = maxOf(colour.red, colour.green, colour.blue) - minOf(colour.red, colour.green, colour.blue)
    return Stop(
        colour,
        (0.5 + (x - 50) / 44.0 + offsetX[index]).coerceIn(0.035, 0.965),
        (0.5 + (y - 50) / 46.0 + offsetY[index]).coerceIn(0.04, 0.96),
        importance[index] * (0.15 + min(chroma / 128.0, 1.0)),
    )
}

/** Write transposed so the next pass reads the other axis in order. */
private fun blur(
    input: IntArray,
    output: IntArray,
    width: Int,
    radii: DoubleArray,
    vertical: Boolean,
) {
    val height = input.size / width
    for (row in 0 until height) {
        val start = row * width
        var left = -radii[if (vertical) 0 else row].toInt()
        var right = left
        var red = 0
        var green = 0
        var blue = 0
        for (i in 0 until width) {
            val radius = radii[if (vertical) i else row]
            val whole = radius.toInt()
            // The radius grows by less than one pixel per row, so both ends only advance.
            while (right <= i + whole) {
                val add = input[start + right++.coerceIn(0, width - 1)]
                red += add.red
                green += add.green
                blue += add.blue
            }
            while (left < i - whole) {
                val drop = input[start + left++.coerceAtLeast(0)]
                red -= drop.red
                green -= drop.green
                blue -= drop.blue
            }
            // Fractional end samples avoid bands when a small crop is enlarged to TV size.
            val a = input[start + (left - 1).coerceAtLeast(0)]
            val b = input[start + right.coerceAtMost(width - 1)]
            val fraction = radius - whole
            val count = 2 * radius + 1
            output[i * height + row] =
                rgb(
                    (red + fraction * (a.red + b.red)) / count,
                    (green + fraction * (a.green + b.green)) / count,
                    (blue + fraction * (a.blue + b.blue)) / count,
                )
        }
    }
}

private val Int.red get() = this shr 16 and 255
private val Int.green get() = this shr 8 and 255
private val Int.blue get() = this and 255

private fun rgb(
    red: Double,
    green: Double,
    blue: Double,
): Int =
    (255 shl 24) or (round(red).toInt().coerceAtMost(255) shl 16) or
        (round(green).toInt().coerceAtMost(255) shl 8) or round(blue).toInt().coerceAtMost(255)
