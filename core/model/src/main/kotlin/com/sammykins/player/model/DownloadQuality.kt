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

/** The most space downloads may take on this device, for every viewer together. */
enum class DownloadLimit(
    val label: String,
    val bytes: Long?,
) {
    None("No limit", null),
    GB10("10 GB", 10_000_000_000),
    GB25("25 GB", 25_000_000_000),
    GB50("50 GB", 50_000_000_000),
    GB100("100 GB", 100_000_000_000),
    GB250("250 GB", 250_000_000_000),
    GB500("500 GB", 500_000_000_000),
    TB1("1 TB", 1_000_000_000_000),
}
