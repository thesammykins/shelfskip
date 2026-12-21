package com.sammykins.player.jellyfin

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.AudioFormat
import com.sammykins.player.model.Chapter
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.MediaVersion
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.model.isCommentary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant

internal const val TICKS_PER_MS = 10_000L

internal fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull

internal fun JsonObject.required(key: String) = requireNotNull(text(key)) { "Missing Jellyfin field: $key" }

internal fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().map { it.jsonObject }

private fun JsonObject.number(key: String) = text(key)?.toIntOrNull()

private fun JsonObject.ms(key: String) = (text(key)?.toLongOrNull() ?: 0L).coerceAtLeast(0) / TICKS_PER_MS

internal fun JsonObject.title(): Title {
    val id = required("Id")
    val data = get("UserData") as? JsonObject
    val duration = ms("RunTimeTicks")
    val primary = (get("ImageTags") as? JsonObject)?.text("Primary")?.let { Artwork("$id/Primary/$it") }
    val episode = text("Type") == "Episode"
    val series = text("SeriesId")?.takeIf(String::isNotBlank)
    val backdrop = (get("BackdropImageTags") as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull
    return Title(
        id = id,
        name = required("Name"),
        durationMs = duration,
        offsetMs = data?.ms("PlaybackPositionTicks")?.coerceAtMost(duration) ?: 0L,
        kind =
            when (text("Type")) {
                "Series" -> {
                    TitleKind.Show(number("ProductionYear"))
                }

                "Episode" -> {
                    TitleKind.Episode(
                        text("SeriesName").orEmpty(),
                        number("ParentIndexNumber"),
                        number("IndexNumber"),
                        series,
                        showTitleId = series,
                    )
                }

                else -> {
                    TitleKind.Movie(number("ProductionYear"))
                }
            },
        summary = text("Overview"),
        poster =
            if (episode && series != null) {
                text("SeriesPrimaryImageTag")?.let { Artwork("$series/Primary/$it") } ?: primary
            } else {
                primary
            },
        still = primary.takeIf { episode },
        backdrop = backdrop?.let { Artwork("$id/Backdrop/$it") },
        watched = data?.text("Played") == "true",
        playCount = data?.number("PlayCount") ?: 0,
        lastViewedAtMs = data?.text("LastPlayedDate")?.let { Instant.parse(it).toEpochMilli() },
        // The viewer and server already scope this ID. Keep it identical to an episode's SeriesId.
        guid = id,
    )
}

internal fun JsonObject.details(): TitleDetails {
    val title = title()
    val chapters = rows("Chapters").map { Chapter(it.ms("StartPositionTicks"), it.text("Name"), null) }
    return TitleDetails(
        title = title,
        versions =
            rows("MediaSources").mapIndexed { index, source ->
                val parts = listOf(source.part(title.id, audioLanguage(text("OriginalLanguage"))))
                MediaVersion(index.toLong(), source.text("Container"), parts, chapters = chapters)
            },
        year = number("ProductionYear"),
        contentRating = text("OfficialRating"),
        genres = (get("Genres") as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull },
        studios = rows("Studios").mapNotNull { it.text("Name") },
    )
}

internal fun JsonObject.part(
    itemId: String,
    originalLanguage: String?,
): MediaPart {
    val id = required("Id")
    val (external, embedded) = rows("MediaStreams").partition { it.text("IsExternal") == "true" }
    return MediaPart(
        id = id,
        key = text("ETag") ?: id,
        titleId = itemId,
        size = text("Size")?.toLongOrNull(),
        durationMs = ms("RunTimeTicks").takeIf { it > 0 },
        bitrateKbps = number("Bitrate")?.div(1000),
        tracks = embedded.mapNotNull { it.track() },
        originalLanguage =
            originalLanguage ?: embedded
                .mapNotNull { stream ->
                    if (stream.text("Type") == "Audio" && stream.text("IsOriginal") == "true" &&
                        stream.text("IsCommentary") != "true" && !stream.text("Title").isCommentary()
                    ) {
                        audioLanguage(stream.text("Language"))
                    } else {
                        null
                    }
                }.distinct()
                .singleOrNull(),
        roles = embedded.audioRoles(),
        sidecars =
            external
                .filter { it.text("Type") == "Subtitle" && it.text("IsTextSubtitleStream") == "true" }
                .map {
                    Sidecar(
                        it.required("Index").toLong(),
                        Sidecar.Format.WebVtt,
                        it.text("Language"),
                        it.text("DisplayTitle"),
                        it.text("IsForced") == "true",
                        it.text("IsHearingImpaired") == "true",
                    )
                },
    )
}

private fun List<JsonObject>.audioRoles(): Map<TrackSignature, TrackRoles> {
    val roles = mutableMapOf<TrackSignature, TrackRoles?>()
    for (stream in this) {
        if (stream.text("Type") != "Audio") continue
        val language = audioLanguage(stream.text("Language")) ?: continue
        val channels = stream.number("Channels")?.takeIf { it > 0 } ?: continue
        val key = TrackSignature(language, stream.text("Title")?.takeIf(String::isNotBlank), channels)
        val original = stream.text("IsOriginal") == "true"
        val commentary = stream.text("IsCommentary") == "true"
        roles[key] = if (key in roles || (!original && !commentary)) null else TrackRoles(commentary, false, original)
    }
    return roles.mapNotNull { (key, flags) -> flags?.let { key to it } }.toMap()
}

private fun JsonObject.track(): Track? {
    val id = required("Index").toLong()
    val label = text("DisplayTitle")
    val language = text("Language")
    val codec = text("Codec")
    return when (text("Type")) {
        "Audio" -> {
            Track.Audio(
                id,
                label,
                language,
                AudioFormat(codec, number("Channels"), label?.contains("Atmos", true) == true),
            )
        }

        "Subtitle" -> {
            Track.Subtitle(id, label, language, codec, text("IsForced") == "true")
        }

        "Video" -> {
            val range =
                when (text("VideoRangeType")) {
                    "SDR" -> {
                        DynamicRange.Sdr
                    }

                    "HDR10", "HDR10Plus" -> {
                        DynamicRange.Hdr10
                    }

                    "HLG" -> {
                        DynamicRange.Hlg
                    }

                    "DOVI", "DOVIWithHDR10", "DOVIWithHLG", "DOVIWithSDR" -> {
                        DynamicRange.DolbyVision(number("DvProfile"))
                    }

                    else -> {
                        null
                    }
                }
            val format = VideoFormat(number("Width") ?: 0, number("Height") ?: 0, number("BitDepth"), range)
            Track.Video(id, label, language, codec, format, text("RealFrameRate")?.toFloatOrNull())
        }

        else -> {
            null
        }
    }
}
