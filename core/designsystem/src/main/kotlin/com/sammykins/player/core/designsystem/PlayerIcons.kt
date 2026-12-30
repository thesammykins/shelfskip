package com.sammykins.player.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The Shelfskip mark and Cue controls. Keep spoken names here, separate from the drawings. */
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

    val Clock by icon("Time available", CuePaths.CLOCK)
    val More by icon("More", CuePaths.MORE)
    val Back by icon("Back", CuePaths.BACK)
    val Backspace by icon("Delete digit", CuePaths.BACKSPACE)
    val Chevron by icon("Open", CuePaths.CHEVRON)
    val Down by icon("Jump down", CuePaths.DOWN)
    val Account by icon("Account", CuePaths.ACCOUNT)
    val Appearance by icon("Appearance", CuePaths.APPEARANCE)
    val Refresh by icon("Refresh", CuePaths.REFRESH)
    val Refreshing by icon("Refreshing", CuePaths.REFRESHING)
    val Play by icon("Play", CuePaths.PLAY)
    val Back5 by icon("Back 5 seconds", CuePaths.BACK_5)
    val Back10 by icon("Back 10 seconds", CuePaths.BACK_10)
    val Back30 by icon("Back 30 seconds", CuePaths.BACK_30)
    val Forward5 by icon("Forward 5 seconds", CuePaths.FORWARD_5)
    val Forward10 by icon("Forward 10 seconds", CuePaths.FORWARD_10)
    val Forward30 by icon("Forward 30 seconds", CuePaths.FORWARD_30)
    val Brightness by icon("Brightness", CuePaths.BRIGHTNESS)
    val Volume by icon("Volume", CuePaths.VOLUME)
    val PictureInPicture by icon("Picture-in-picture", CuePaths.PICTURE_IN_PICTURE)
    val Cast by icon("Cast", CuePaths.CAST)
    val Pause by icon("Pause", CuePaths.PAUSE)
    val ShowPassword by icon("Show password", CuePaths.SHOW_PASSWORD)
    val HidePassword by icon("Hide password", CuePaths.HIDE_PASSWORD)
    val LockTouch by icon("Lock touch controls", CuePaths.LOCK_TOUCH)
    val ClosePlayer by icon("Close player", CuePaths.CLOSE_PLAYER)
    val SignOut by icon("Sign out", CuePaths.SIGN_OUT)
    val Shuffle by icon("Shuffle", CuePaths.SHUFFLE)
    val Check by icon("Check", CuePaths.CHECK)
    val Watched by icon("Watched", CuePaths.WATCHED)
    val Unwatched by icon("Mark watched", CuePaths.UNWATCHED)
    val SkipPrevious by icon("Previous chapter", CuePaths.SKIP_PREVIOUS)
    val SkipNext by icon("Next chapter", CuePaths.SKIP_NEXT)
    val Stats by icon("Stats for nerds", CuePaths.STATS)
    val Subtitles by icon("Subtitles", CuePaths.SUBTITLES)
    val Audio by icon("Audio", CuePaths.AUDIO)
    val Chapters by icon("Chapters and info", CuePaths.CHAPTERS)
    val HomeOutline by icon("Not on Home", CuePaths.HOME_OUTLINE)
    val Home by icon("Home", CuePaths.HOME)
    val Party by icon("Watch party", CuePaths.PARTY)
    val Library by icon("Library", CuePaths.LIBRARY)
    val List by icon("Show as a list", CuePaths.LIST)
    val Grid by icon("Show as posters", CuePaths.GRID)
    val Search by icon("Search", CuePaths.SEARCH)
    val Download by icon("Download", CuePaths.DOWNLOAD)
    val BookmarkAdd by icon("Add to Watchlist", CuePaths.BOOKMARK_ADD)
    val LiveTv by icon("Live TV", CuePaths.LIVE_TV)
    val Movies by icon("Films", CuePaths.MOVIES)
    val Shows by icon("TV shows", CuePaths.SHOWS)
    val Up by icon("Move up", CuePaths.UP)
    val Pin by icon("Pinned", CuePaths.PIN)
    val PinOutline by icon("Not pinned", CuePaths.PIN_OUTLINE)
    val Bookmark by icon("On Watchlist", CuePaths.BOOKMARK)
    val BookmarkPending by icon("Checking Watchlist", CuePaths.BOOKMARK_PENDING)
    val BookmarkError by icon("Check Watchlist again", CuePaths.BOOKMARK_ERROR)
    val Delete by icon("Delete", CuePaths.DELETE)
    val Offline by icon("Offline", CuePaths.OFFLINE)
    val Settings by icon("Settings", CuePaths.SETTINGS)
    val Info by icon("More info", CuePaths.INFO)
    val Mic by icon("Voice search", CuePaths.MIC)
    val DownloadDone by icon("Downloaded", CuePaths.DOWNLOAD_DONE)
    val StartOver by icon("Start over", CuePaths.START_OVER)
    val Star by icon("Star", CuePaths.STAR)
    val StarHalf by icon("Half star", CuePaths.STAR_HALF)
    val StarOutline by icon("Empty star", CuePaths.STAR_OUTLINE)
    val Versions by icon("Play Version", CuePaths.VERSIONS)
    val Genre by icon("Genre", CuePaths.GENRE)
    val Add by icon("Add", CuePaths.ADD)
    val Edit by icon("Edit", CuePaths.EDIT)
    val Handle by icon("Move", CuePaths.HANDLE)
    val UpDown by icon("Moving", CuePaths.UP_DOWN)
    val Undo by icon("Undo", CuePaths.UNDO)
    val Wide by icon("Wide", CuePaths.WIDE)
    val Poster by icon("Posters", CuePaths.POSTER)
    val Released by icon("Recently released", CuePaths.RELEASED)
    val NotWatched by icon("Unwatched", CuePaths.NOT_WATCHED)
    val Alphabet by icon("A–Z", CuePaths.ALPHABET)

    // Only parse the paths a screen needs. Controls can compare the cached vectors by identity.
    private fun icon(
        name: String,
        path: String,
    ) = lazy {
        ImageVector
            .Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(pathData = PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black))
            .build()
    }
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
