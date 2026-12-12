package com.sammykins.player.model

enum class EpisodeAutoplay(
    val seconds: Int?,
) {
    Off(null),
    Five(5),
    Ten(10),
    Twenty(20),
}

enum class MarkerSkip {
    Manual,
    Automatic,
    Hidden,
}

data class PlaybackCues(
    val autoplay: EpisodeAutoplay = EpisodeAutoplay.Ten,
    val intro: MarkerSkip = MarkerSkip.Manual,
    val credits: MarkerSkip = MarkerSkip.Manual,
) {
    fun skipMode(marker: Marker): MarkerSkip = if (marker is Marker.Intro) intro else credits
}
