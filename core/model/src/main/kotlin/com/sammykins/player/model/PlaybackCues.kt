package com.sammykins.player.model

enum class EpisodeAutoplay(
    val seconds: Int?,
) {
    Off(null),
    Five(5),
    Ten(10),
    Twenty(20),
}

/** How long episodes keep starting on their own with nobody using the device. */
enum class StillWatching(
    private val hours: Int?,
) {
    Never(null),
    One(1),
    Two(2),
    Three(3),
    ;

    fun asks(idleMs: Long) = hours != null && idleMs >= hours * 3_600_000L
}

enum class SkipLength(
    val seconds: Int,
) {
    Five(5),
    Ten(10),
    Thirty(30),
}

/** How far Play goes back after a pause. */
enum class ResumeRewind(
    val seconds: Int,
) {
    Off(0),
    Three(3),
    Five(5),
    Ten(10),
    Thirty(30),
}

/** How many trailers play before a film that starts from the beginning. */
enum class FilmTrailers(
    val count: Int,
) {
    Off(0),
    One(1),
    Two(2),
    Three(3),
}

enum class MarkerSkip {
    Manual,
    Automatic,
    Hidden,
}

/** How long the player's controls stay up. Null keeps them until the viewer closes them. */
enum class HideControls(
    val seconds: Int?,
) {
    Two(2),
    Three(3),
    Five(5),
    Six(6),
    Ten(10),
    Never(null),
    ;

    val label get() = seconds?.let { "$it s" } ?: "Never"
}

data class PlaybackCues(
    val autoplay: EpisodeAutoplay = EpisodeAutoplay.Ten,
    val intro: MarkerSkip = MarkerSkip.Manual,
    val credits: MarkerSkip = MarkerSkip.Manual,
    val stillWatching: StillWatching = StillWatching.Two,
    val skipBack: SkipLength = SkipLength.Ten,
    val skipForward: SkipLength = SkipLength.Ten,
    val rewind: ResumeRewind = ResumeRewind.Off,
    /** On a touch screen, a vertical swipe changes brightness on the left and volume on the right. */
    val swipeLevels: Boolean = false,
    val trailers: FilmTrailers = FilmTrailers.Off,
    val hideControls: HideControls = HideControls.Six,
) {
    fun skipMs(forward: Boolean): Long = (if (forward) skipForward else skipBack).seconds * 1_000L

    fun skipMode(marker: Marker): MarkerSkip =
        when (marker) {
            is Marker.Intro -> intro
            is Marker.Credits -> credits
            is Marker.Commercial, is Marker.Trailer -> MarkerSkip.Manual
        }
}
