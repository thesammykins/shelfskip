package com.sammykins.player.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A format a title is in, shown by its mark: resolution, HDR type or audio. */
enum class FormatLogo {
    Uhd,
    FullHd,
    Hd,
    Sd,
    DolbyVision,
    Hdr10,
    Hlg,
    Sdr,
    DolbyAtmos,
    DolbyTrueHd,
    DolbyDigitalPlus,
    DolbyDigital,
    DtsHdMa,
    Dts,
}

/**
 * A format's badge. Resolutions are Material's own resolution symbols; Dolby formats carry the
 * Dolby logo with the format's name in capitals beside it, as Dolby's lockups do; the rest are
 * the format's name set in a ruled box of the same height.
 */
@Composable
fun FormatBadge(
    logo: FormatLogo,
    modifier: Modifier = Modifier,
) {
    val tint = MaterialTheme.colorScheme.onSurface
    when (logo) {
        FormatLogo.Uhd -> {
            Glyph(FormatGlyphs.Uhd, modifier)
        }

        FormatLogo.FullHd -> {
            Glyph(FormatGlyphs.FullHd, modifier)
        }

        FormatLogo.Hd -> {
            Glyph(FormatGlyphs.Hd, modifier)
        }

        FormatLogo.Sd -> {
            Glyph(FormatGlyphs.Sd, modifier)
        }

        FormatLogo.DolbyVision -> {
            Dolby("VISION", modifier)
        }

        FormatLogo.DolbyAtmos -> {
            Dolby("ATMOS", modifier)
        }

        FormatLogo.DolbyTrueHd -> {
            Dolby("TRUEHD", modifier)
        }

        FormatLogo.DolbyDigitalPlus -> {
            Dolby("DIGITAL PLUS", modifier)
        }

        FormatLogo.DolbyDigital -> {
            Dolby("DIGITAL", modifier)
        }

        FormatLogo.Hdr10 -> {
            Ruled(modifier) {
                Icon(FormatGlyphs.Hdr, contentDescription = "HDR10", Modifier.height(11.dp), tint = tint)
                Name("10")
            }
        }

        FormatLogo.Hlg -> {
            FormatBadge("HLG", modifier)
        }

        FormatLogo.Sdr -> {
            FormatBadge("SDR", modifier)
        }

        FormatLogo.DtsHdMa -> {
            FormatBadge("DTS-HD MA", modifier)
        }

        FormatLogo.Dts -> {
            FormatBadge("DTS", modifier)
        }
    }
}

/** A format with no mark of its own, such as AAC, named in the same ruled box. */
@Composable
fun FormatBadge(
    name: String,
    modifier: Modifier = Modifier,
) {
    Ruled(modifier) { Name(name) }
}

private val BadgeHeight = 28.dp
private const val DOLBY_ASPECT = 1000f / 253f

@Composable
private fun Glyph(
    glyph: ImageVector,
    modifier: Modifier = Modifier,
) {
    Icon(
        glyph,
        contentDescription = glyph.name,
        modifier.height(BadgeHeight).aspectRatio(glyph.viewportWidth / glyph.viewportHeight),
        tint = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun Dolby(
    name: String,
    modifier: Modifier = Modifier,
) {
    Ruled(modifier) {
        Icon(
            FormatGlyphs.Dolby,
            contentDescription = "Dolby",
            Modifier.height(13.dp).aspectRatio(DOLBY_ASPECT),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Name(name, light = true)
    }
}

@Composable
private fun Ruled(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .height(BadgeHeight)
            .border(BorderStroke(1.5.dp, colors.onSurface), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun Name(
    name: String,
    light: Boolean = false,
) {
    PlayerText(
        name,
        style =
            PlayerTheme.type.label.copy(
                fontSize = 13.sp,
                lineHeight = 13.sp,
                fontWeight = if (light) FontWeight.Medium else FontWeight.Bold,
                letterSpacing = if (light) 1.5.sp else 0.5.sp,
            ),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}

/** Material Symbols' resolution and HDR glyphs cropped to their box, and the Dolby logo. */
private object FormatGlyphs {
    val Uhd =
        symbol(
            "4K",
            "M520-360h60v-90l70 90h70l-90-120 90-120h-70l-70 90v-90h-60v240Zm-140 0h60v-60h40v-60h-40v-120h-60v120h" +
                "-60v-120h-60v180h120v60ZM200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 " +
                "23.5T840-760v560q0 33-23.5 56.5T760-120H200Z",
            listOf(120f, -840f, 840f, -120f),
        )
    val FullHd =
        symbol(
            "1080p",
            "M380-360h60v-80h60v80h60v-240h-60v100h-60v-100h-60v240Zm220 0h140q17 0 28.5-11.5T780-400v-160q0-17-11.5" +
                "-28.5T740-600H600v240Zm60-60v-120h60v120h-60Zm-480 60h60v-80h80v-60h-80v-40h100v-60H180v240Zm-60 " +
                "200q-33 0-56.5-23.5T40-240v-480q0-33 23.5-56.5T120-800h720q33 0 56.5 23.5T920-720v480q0 33-23.5 " +
                "56.5T840-160H120Z",
            listOf(40f, -800f, 920f, -160f),
        )
    val Hd =
        symbol(
            "720p",
            "M240-360h60v-80h80v80h60v-240h-60v100h-80v-100h-60v240Zm280 0h160q17 0 28.5-11.5T720-400v-160q0-17-11.5" +
                "-28.5T680-600H520v240Zm60-60v-120h80v120h-80ZM160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160" +
                "-800h640q33 0 56.5 23.5T880-720v480q0 33-23.5 56.5T800-160H160Z",
            listOf(80f, -800f, 880f, -160f),
        )
    val Sd =
        symbol(
            "SD",
            "M160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h640q33 0 56.5 23.5T880-720v480q0 33-23.5 " +
                "56.5T800-160H160Zm120-200h120q17 0 28.5-11.5T440-400v-60q0-17-11.5-28.5T400-500H300v-40h80" +
                "v20h60v-40q0" +
                "-17-11.5-28.5T400-600H280q-17 0-28.5 11.5T240-560v60q0 17 11.5 28.5T280-460h100v40h-80v-20h-60v40q0 " +
                "17 11.5 28.5T280-360Zm240 0h160q17 0 28.5-11.5T720-400v-160q0-17-11.5-28.5T680-600H520v240" +
                "Zm60-60v-120" +
                "h80v120h-80Z",
            listOf(80f, -800f, 880f, -160f),
        )
    val Hdr =
        symbol(
            "HDR",
            "M640-360v-240h140q24 0 42 18t18 42v40q0 23-10.5 35.5T804-444l36 84h-60l-36-80h-44v80h-60Zm60-140h80v-40" +
                "h-80v40ZM120-360v-240h60v80h80v-80h60v240h-60v-100h-80v100h-60Zm260 0v-240h140q24 0 42 18t" +
                "18 42v120q0 " +
                "24-18 42t-42 18H380Zm60-60h80v-120h-80v120Z",
            listOf(120f, -600f, 840f, -360f),
        )

    /** Dolby's double-D and wordmark, from the public-domain logo on Wikimedia Commons. */
    val Dolby: ImageVector =
        ImageVector
            .Builder("Dolby", 79.dp, 20.dp, 1000f, 253f)
            .apply {
                listOf(
                    "M279.08,193.28h-28.14c-53.82,0-96.64-44.04-96.64-96.64C154.31,44.04 198.35,0 250.95,0h28.14z",
                    "M0,0h28.14c53.82,0 96.64,44.04 96.64,96.64 0,52.6-44.04,96.64-96.64,96.64H0Z",
                    "M671.52,0.03V193.28h29.26V0.03Z",
                    "M585.69,59.46a66.89,66.89 0,1 0,66.89 66.89,66.96 66.96,0 0,0-66.89-66.89zm0,106.97a40.33," +
                        "40.33 0,1 " +
                        "1,0-80.66c22.14,0 40.33,18.2 40.33,40.33a40.35,40.35 0,0 1-40.33,40.33z",
                    "M792.92,59.47a66.52,66.52 0,0 0-38.25,12.06V0.03H725.35V193.28h29.32V181.19A66.87,66.87 0,1 0," +
                        "792.92,59.47Zm0,106.97a40.33,40.33 0,0 1,0-80.66c22.14,0 40.33,18.2 40.33,40.33a40.35,40.3" +
                        "5 0,0 " +
                        "1-40.33,40.33z",
                    "M407.43,0h-69.72v193.05h69.72c53.22,0 96.52-43.3 96.52-96.52C503.95,43.31 460.65,0 407.43,0Zm0," +
                        "163.78H366.98V29.27h40.46c37.05,0 67.25,30.21 67.25,67.26 0,37.05-30.21,67.25-67.25,67.25z",
                    "M967.04,59.51 928.92,145.22 890.79,59.51h-31.97l54.11,121.62c0,0-13.23,29.8-13.26,29.87a15" +
                        ".66,15.66 " +
                        "0,0 1-20.61,7.92l-4.2-1.87-11.81,26.51h0.05l10.14,4.52a37.92,37.92 0,0 0,49.98-19.21L999,5" +
                        "9.48Z",
                ).forEach {
                    addPath(
                        pathData = PathParser().parsePathString(it).toNodes(),
                        fill = SolidColor(Color.Black),
                    )
                }
            }.build()
}
