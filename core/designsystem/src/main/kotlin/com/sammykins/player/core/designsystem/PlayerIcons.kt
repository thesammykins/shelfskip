package com.sammykins.player.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Glyphs the design system draws itself. Paths are Material Symbols (Apache 2.0). */
object PlayerIcons {
    internal val Shelfskip =
        ImageVector
            .Builder("Shelfskip", 36.dp, 32.dp, 36f, 32f)
            .apply {
                listOf(
                    "M4 6.5a2.5 2.5 0 0 1 2.5 2.5v14a2.5 2.5 0 1 1 -5 0V9A2.5 2.5 0 0 1 4 6.5Z" to 0.4f,
                    "M11 3.5a2.5 2.5 0 0 1 2.5 2.5v20a2.5 2.5 0 1 1 -5 0V6A2.5 2.5 0 0 1 11 3.5Z" to 0.7f,
                    "M18 4Q18 1 21 3L34 13Q37 16 34 19L21 29Q18 31 18 28Z" to 1f,
                ).forEach { (path, opacity) ->
                    addPath(
                        PathParser().parsePathString(path).toNodes(),
                        fill = SolidColor(Color.Black),
                        fillAlpha = opacity,
                    )
                }
            }.build()
    val Clock =
        icon(
            "Time available",
            "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20M12 4a8 8 0 1 1 0 16a8 8 0 1 1 0-16M11 6v7l5 3 1-1.7-4-2.4V6z",
        )
    val More =
        icon(
            "More",
            "M4 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4M12 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4M20 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4",
        )
    val Back = icon("Back", "M20,12v-1H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20z")
    val Backspace =
        icon(
            "Delete digit",
            "M22 3H7.5c-.69 0-1.23.35-1.59.88L0 12l5.91 8.12c.36.53.9.88 1.59.88H22c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z" +
                "M19 15.59 17.59 17 14 13.41 10.41 17 9 15.59 12.59 12 9 8.41 10.41 7 14 10.59 17.59 7 19 8.41 15.41 12z",
        )
    val Chevron = icon("Open", "M10 6l6 6-6 6-1.4-1.4 4.6-4.6-4.6-4.6z")
    val Down = icon("Jump down", "M11 4h2v12.2l5.6-5.6L20 12l-8 8-8-8 1.4-1.4 5.6 5.6z")
    val Account = icon("Account", "M12,12a4,4 0 1,0 0,-8 4,4 0 1,0 0,8zM4,20v-2c0,-2.67 5.33,-4 8,-4s8,1.33 8,4v2z")
    val Appearance = icon("Appearance", "M12,2a10,10 0 1,0 0,20 10,10 0 1,0 0,-20zM12,4a8,8 0 0,1 0,16z")
    val Refresh = icon("Refresh", "M17.65,6.35A8,8 0 1,0 20,13h-2.02a6,6 0 1,1 -1.75,-5.23L13,11h7V4z")
    val Refreshing = icon("Refreshing", "M6,2v6l4,4 -4,4v6h12v-6l-4,-4 4,-4V2zM8,4h8v3l-4,4 -4,-4zM8,17l4,-4 4,4v3H8z")
    val Play = icon("Play", "M8,5v14l11,-7z")
    val Back10 =
        icon(
            "Back 10 seconds",
            "M11.99,5V1l-5,5l5,5V7c3.31,0,6,2.69,6,6s-2.69,6-6,6s-6-2.69-6-6h-2c0,4.42,3.58,8,8,8s8-3.58,8-8" +
                "S16.41,5,11.99,5zM10.89,16h-0.85v-3.26l-1.01,0.31v-0.69l1.77-0.63h0.09V16z" +
                "M15.17,14.24c0,0.32-0.03,0.6-0.1,0.82s-0.17,0.42-0.29,0.57s-0.28,0.26-0.45,0.33" +
                "s-0.37,0.1-0.59,0.1s-0.41-0.03-0.59-0.1s-0.33-0.18-0.46-0.33s-0.23-0.34-0.3-0.57" +
                "s-0.11-0.5-0.11-0.82V13.5c0-0.32,0.03-0.6,0.1-0.82s0.17-0.42,0.29-0.57s0.28-0.26,0.45-0.33" +
                "s0.37-0.1,0.59-0.1s0.41,0.03,0.59,0.1c0.18,0.07,0.33,0.18,0.46,0.33s0.23,0.34,0.3,0.57" +
                "s0.11,0.5,0.11,0.82V14.24zM14.32,13.38c0-0.19-0.01-0.35-0.04-0.48s-0.07-0.23-0.12-0.31" +
                "s-0.11-0.14-0.19-0.17s-0.16-0.05-0.25-0.05s-0.18,0.02-0.25,0.05s-0.14,0.09-0.19,0.17" +
                "s-0.09,0.18-0.12,0.31s-0.04,0.29-0.04,0.48v0.97c0,0.19,0.01,0.35,0.04,0.48s0.07,0.24,0.12,0.32" +
                "s0.11,0.14,0.19,0.17s0.16,0.05,0.25,0.05s0.18-0.02,0.25-0.05s0.14-0.09,0.19-0.17" +
                "s0.09-0.19,0.11-0.32s0.04-0.29,0.04-0.48V13.38z",
        )
    val Forward10 =
        icon(
            "Forward 10 seconds",
            "M18,13c0,3.31-2.69,6-6,6s-6-2.69-6-6s2.69-6,6-6v4l5-5l-5-5v4c-4.42,0-8,3.58-8,8c0,4.42,3.58,8,8,8" +
                "s8-3.58,8-8H18zM10.86,15.94V11.67H10.77L9,12.3V12.99L10.01,12.68V15.94z" +
                "M12.25,13.44v0.74c0,1.9,1.31,1.82,1.44,1.82c0.14,0,1.44,0.09,1.44-1.82v-0.74" +
                "c0-1.9-1.31-1.82-1.44-1.82C13.55,11.62,12.25,11.53,12.25,13.44zM14.29,13.32v0.97" +
                "c0,0.77-0.21,1.03-0.59,1.03c-0.38,0-0.6-0.26-0.6-1.03v-0.97c0-0.75,0.22-1.01,0.59-1.01" +
                "C14.07,12.3,14.29,12.57,14.29,13.32z",
        )
    val PictureInPicture =
        icon(
            "Picture-in-picture",
            "M19,11h-8v6h8v-6zM23,19V4.98C23,3.88,22.1,3,21,3H3c-1.1,0-2,0.88-2,1.98V19c0,1.1,0.9,2,2,2h18" +
                "c1.1,0,2-0.9,2-2zM21,19.02H3V4.97h18v14.05z",
        )
    val Cast =
        icon(
            "Cast",
            "M3 3h18a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-7v-2h7V5H3v3H1V5a2 2 0 0 1 2-2Z" +
                "M1 10a11 11 0 0 1 11 11h-2a9 9 0 0 0-9-9ZM1 14a7 7 0 0 1 7 7H6a5 5 0 0 0-5-5ZM1 18a3 3 0 0 1 3 3H1Z",
        )
    val Pause = icon("Pause", "M6,19h4V5H6v14zM14,5v14h4V5h-4z")
    val ShowPassword =
        icon(
            "Show password",
            "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 -11,-7.5z" +
                "M12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5z" +
                "M12,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3 3,-1.34 3,-3 -1.34,-3 -3,-3z",
        )
    val HidePassword =
        icon(
            "Hide password",
            "M12,7c2.76,0 5,2.24 5,5 0,0.65 -0.13,1.26 -0.36,1.83l2.92,2.92c1.51,-1.26 2.7,-2.89 3.43,-4.75" +
                " -1.73,-4.39 -6,-7.5 -11,-7.5 -1.4,0 -2.74,0.25 -3.98,0.7l2.16,2.16C10.74,7.13 11.35,7 12,7z" +
                "M2,4.27l2.28,2.28 0.46,0.46C3.08,8.3 1.78,10.02 1,12c1.73,4.39 6,7.5 11,7.5" +
                " 1.55,0 3.03,-0.3 4.38,-0.84" +
                "l0.42,0.42L19.73,22 21,20.73 3.27,3 2,4.27z" +
                "M7.53,9.8l1.55,1.55c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.66 1.34,3 3,3 0.22,0 0.44,-0.03 0.65,-0.08" +
                "l1.55,1.55c-0.67,0.33 -1.41,0.53 -2.2,0.53 -2.76,0 -5,-2.24 -5,-5 0,-0.79 0.2,-1.53 0.53,-2.2z" +
                "M11.84,9.02l3.15,3.15 0.02,-0.16c0,-1.66 -1.34,-3 -3,-3l-0.17,0.01z",
        )
    val LockTouch =
        icon(
            "Lock touch controls",
            "M18,8h-1V6a5,5 0 0,0 -10,0v2H6a2,2 0 0,0 -2,2v10a2,2 0 0,0 2,2h12a2,2 0 0,0 2,-2V10a2,2 0 0,0 -2,-2zM9,6a3,3 0 0,1 6,0v2H9zM12,17a2,2 0 1,1 0,-4 2,2 0 0,1 0,4z",
        )
    val ClosePlayer =
        icon(
            "Close player",
            "M18.3,5.71L12,12l6.3,6.29-1.41,1.42L10.59,13.41 4.3,19.71l-1.42,-1.42L9.18,12l-6.3,-6.29L4.3,4.29l6.29,6.3 6.3,-6.3z",
        )
    val Shuffle =
        icon(
            "Shuffle",
            "M10.59,9.17L5.41,4 4,5.41l5.17,5.17 1.42,-1.41z" +
                "M14.5,4l2.04,2.04L4,18.59 5.41,20 17.96,7.46 20,9.5V4h-5.5z" +
                "M14.83,13.41l-1.41,1.41 3.13,3.13L14.5,20H20v-5.5l-2.04,2.04 -3.13,-3.13z",
        )
    val Check = icon("Check", "M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")
    val Watched =
        icon("Watched", "M12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20M10,17l-5,-5 1.4,-1.4 3.6,3.6 7.6,-7.6 1.4,1.4z")
    val Unwatched =
        icon(
            "Mark watched",
            "M12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20M12,4a8,8 0,1 1,0 16a8,8 0,1 1,0 -16" +
                "M10.5,16.5L6.5,12.5 7.9,11.1 10.5,13.7 16.1,8.1 17.5,9.5z",
        )
    val SkipPrevious = icon("Previous chapter", "M6,6h2v12H6zM9.5,12l8.5,6V6z")
    val SkipNext = icon("Next chapter", "M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z")
    val Stats = icon("Stats for nerds", "M3,20V10h4v10zM10,20V4h4v16zM17,20V13h4v7z")
    val Subtitles =
        icon(
            "Subtitles",
            "M20,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2z" +
                "M4,12h4v2H4v-2z" +
                "M14,18H4v-2h10v2zM20,18h-4v-2h4v2zM20,14H10v-2h10v2z",
        )
    val Audio = icon("Audio", "M7,18h2V6H7v12zM11,22h2V2h-2v20zM3,14h2v-4H3v4zM15,18h2V6h-2v12zM19,10v4h2v-4h-2z")
    val Chapters =
        icon(
            "Chapters and info",
            "M3,13h2v-2H3v2zM3,17h2v-2H3v2zM3,9h2V7H3v2zM7,13h14v-2H7v2zM7,17h14v-2H7v2zM7,7v2h14V7H7z",
        )
    val Home = icon("Home", "M10,20v-6h4v6h5v-8h3L12,3 2,12h3v8z")
    val Party =
        icon(
            "Watch party",
            "M9 4a4 4 0 1 0 0 8a4 4 0 1 0 0 -8M18 6a3 3 0 1 0 0 6a3 3 0 1 0 0 -6" +
                "M1 20v-2c0-6 16-6 16 0v2zM19 20v-2q0-3-3-4q7 0 7 4v2z",
        )
    val Library =
        icon(
            "Library",
            "M4,6H2v14c0,1.1 0.9,2 2,2h14v-2H4V6zM20,2H8c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h12c1.1,0 " +
                "2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z",
        )
    val Search =
        icon(
            "Search",
            "M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 " +
                "5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 " +
                "5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z",
        )
    val Download = icon("Download", "M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z")
    val BookmarkAdd = icon("Add to Watchlist", "M5 3h9v2H7v13l5-2 5 2v-8h2v11l-7-3-7 3zM18 1h2v3h3v2h-3v3h-2V6h-3V4h3z")
    val Bookmark = icon("On Watchlist", "M5 3h14v18l-7-3-7 3z")
    val BookmarkPending = icon("Checking Watchlist", "M5 3h14v18l-7-3-7 3zM7 5v13l5-2 5 2V5z")
    val BookmarkError = icon("Check Watchlist again", "M5 3h14v18l-7-3-7 3zM11 6v6h2V6zM11 13v2h2v-2z")
    val Delete = icon("Delete", "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")
    val Offline =
        icon(
            "Offline",
            "M19.35,10.04C18.67,6.59 15.64,4 12,4c-1.48,0 -2.85,0.43 -4.01,1.17l1.46,1.46C10.21,6.23 11.08,6 " +
                "12,6c3.04,0 5.5,2.46 5.5,5.5v0.5H19c1.66,0 3,1.34 3,3 0,1.13 -0.64,2.11 -1.56,2.62l1.45,1.45C23.16," +
                "18.16 24,16.68 24,15c0,-2.64 -2.05,-4.78 -4.65,-4.96zM3,5.27l2.75,2.74C2.56,8.15 0,10.77 0,14c0," +
                "3.31 2.69,6 6,6h11.73l2,2L21,20.73 4.27,4 3,5.27zM7.73,10l8,8H6c-2.21,0 -4,-1.79 -4,-4s1.79,-4 " +
                "4,-4h1.73z",
        )

    val Settings =
        icon(
            "Settings",
            "M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94c0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 " +
                "0.23,-0.41 0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 " +
                "-1.03,-0.7 -1.62,-0.94L14.4,2.81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 " +
                "-0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63,6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22" +
                "L2.74,8.87" +
                "C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4.8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58" +
                "c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0.59,0.22l2.39,-0.96c0.5,0.38 " +
                "1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17 0.47,-0.41" +
                "l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32" +
                "c0.12,-0.22 0.07,-0.47 -0.12,-0.61L19.14,12.94zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 " +
                "3.6,-3.6s3.6,1.62 3.6,3.6S13.98,15.6 12,15.6z",
        )

    val Info =
        symbol(
            "More info",
            "M440-280h80v-240h-80v240Zm40-320q17 0 28.5-11.5T520-640q0-17-11.5-28.5T480-680q-17 0-28.5 " +
                "11.5T440-640q0 17 11.5 28.5T480-600Zm0 520q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 " +
                "31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 " +
                "156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 " +
                "93t-93 227q0 134 93 227t227 93Zm0-320Z",
        )
    val Mic =
        symbol(
            "Voice search",
            "M480-400q-50 0-85-35t-35-85v-240q0-50 35-85t85-35q50 0 85 35t35 85v240q0 50-35 85t-85 35Zm-40 " +
                "280v-123q-104-14-172-93t-68-184h80q0 83 58.5 141.5T480-320q83 0 141.5-58.5T680-520h80q0 105-68 " +
                "184t-172 93v123h-80Z",
        )
    val DownloadDone =
        symbol("Downloaded", "M382-320 155-547l57-57 170 170 366-366 57 57-423 423ZM200-160v-80h560v80H200Z")
    val StartOver =
        icon(
            "Start over",
            "M12,5V1L7,6l5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6H4c0,4.42 3.58,8 8,8s8,-3.58 8,-8 -3.58,-8 -8,-8z",
        )
    val Versions =
        icon(
            "Play Version",
            "M11.99,18.54l-7.37,-5.73L3,14.07l9,7 9,-7 -1.63,-1.27 -7.38,5.74zM12,16l7.36,-5.73L21,9l-9,-7 -9,7 1.63,1.27L12,16z",
        )

    private fun icon(
        name: String,
        path: String,
    ): ImageVector =
        ImageVector
            .Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(pathData = PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black))
            .build()
}

/**
 * A Material Symbols glyph, drawn in its 960 unit grid whose y runs from −960 to 0. Pass [crop] as
 * left, top, right, bottom in that grid to keep only part of it, such as a badge's box.
 */
internal fun symbol(
    name: String,
    path: String,
    crop: List<Float> = listOf(0f, -960f, 960f, 0f),
): ImageVector {
    val (left, top, right, bottom) = crop
    val width = right - left
    val height = bottom - top
    return ImageVector
        .Builder(name, (24 * width / 960).dp, (24 * height / 960).dp, width, height)
        .addGroup(translationX = -left, translationY = -top)
        .addPath(pathData = PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black))
        .clearGroup()
        .build()
}
