package com.sammykins.player.model

enum class DownloadQuality(
    val label: String,
    val width: Int,
    val height: Int,
    val kbps: Int,
) {
    Original("Original", 0, 0, 0),
    FullHD("1080p", 1920, 1080, 8000),
    HD("720p", 1280, 720, 4000),
    ;

    fun estimate(
        durationMs: Long,
        originalBytes: Long,
    ): Long = if (this == Original || durationMs <= 0) originalBytes else durationMs * kbps / 8
}
