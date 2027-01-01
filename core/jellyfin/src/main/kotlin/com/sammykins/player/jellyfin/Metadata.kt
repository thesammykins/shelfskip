package com.sammykins.player.jellyfin

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.AudioFormat
import com.sammykins.player.model.Chapter
import com.sammykins.player.model.Credit
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.EpisodeCounts
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.MediaVersion
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.TitleProviderId
import com.sammykins.player.model.TitleRating
import com.sammykins.player.model.Track
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.model.Trickplay
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.model.isCommentary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.math.abs

internal const val TICKS_PER_MS = 10_000L

internal fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.required(key: String) = requireNotNull(text(key)) { "Missing Jellyfin field: $key" }

internal fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().map { it.jsonObject }

private fun JsonObject.number(key: String) = text(key)?.toIntOrNull()

internal fun JsonObject.positionMs(key: String): Long? =
    (get(key) as? JsonPrimitive)
        ?.contentOrNull
        ?.toLongOrNull()
        ?.takeIf { it >= 0 }
        ?.div(TICKS_PER_MS)

internal fun JsonObject.logoArtwork(): Artwork? {
    val own = (get("ImageTags") as? JsonObject)?.text("Logo")?.takeIf(String::isNotBlank)
    if (own != null) return Artwork("${required("Id")}/Logo/$own")
    val tag = text("ParentLogoImageTag")?.takeIf(String::isNotBlank) ?: return null
    val parent = text("ParentLogoItemId")?.takeIf(String::isNotBlank) ?: text("SeriesId")?.takeIf(String::isNotBlank)
    return parent?.let { Artwork("$it/Logo/$tag") }
}

internal fun JsonObject.title(): Title {
    val id = required("Id")
    val data = get("UserData") as? JsonObject
    val watched = data?.text("Played") == "true"
    val duration = positionMs("RunTimeTicks") ?: 0L
    val primary =
        (
            get(
                "ImageTags",
            ) as? JsonObject
        )?.text("Primary")?.takeIf(String::isNotBlank)?.let { Artwork("$id/Primary/$it") }
    val type = text("Type")
    val episode = type == "Episode"
    val series = text("SeriesId")?.takeIf(String::isNotBlank)
    val backdrop =
        backdrop("BackdropImageTags", id) ?: if (episode) {
            text("ParentBackdropItemId")?.takeIf(String::isNotBlank)?.let { backdrop("ParentBackdropImageTags", it) }
        } else {
            null
        }
    return Title(
        id = id,
        name = required("Name"),
        durationMs = duration,
        offsetMs = data?.positionMs("PlaybackPositionTicks")?.coerceAtMost(duration) ?: 0L,
        kind =
            when (type) {
                "Series" -> {
                    TitleKind.Show(number("ProductionYear"))
                }

                "Season" -> {
                    TitleKind.Season(text("SeriesName").orEmpty(), number("IndexNumber"), requireNotNull(series))
                }

                // ChildCount can include restricted items. Resolve groupSize only for visible cards.
                "BoxSet" -> {
                    TitleKind.Collection(0)
                }

                "Playlist" -> {
                    TitleKind.Playlist(0)
                }

                "Episode" -> {
                    val start = number("IndexNumber")
                    TitleKind.Episode(
                        text("SeriesName").orEmpty(),
                        number("ParentIndexNumber"),
                        start,
                        series,
                        showTitleId = series,
                        episodeEnd = number("IndexNumberEnd")?.takeIf { start != null && start >= 0 && it > start },
                    )
                }

                else -> {
                    TitleKind.Movie(number("ProductionYear"))
                }
            },
        summary = text("Overview"),
        poster =
            if (episode && series != null) {
                text("SeriesPrimaryImageTag")?.takeIf(String::isNotBlank)?.let { Artwork("$series/Primary/$it") }
                    ?: primary
            } else {
                primary
            },
        still = primary.takeIf { episode },
        logo = logoArtwork(),
        backdrop = backdrop,
        watched = watched,
        episodeCounts =
            if (type == "Series" || type == "Season") {
                val left = data?.number("UnplayedItemCount")?.takeUnless { watched && it > 0 }
                EpisodeCounts.of(number("RecursiveItemCount"), left)
            } else {
                null
            },
        playCount = data?.number("PlayCount") ?: 0,
        lastViewedAtMs = data?.text("LastPlayedDate")?.let { Instant.parse(it).toEpochMilli() },
        // The viewer and server already scope this ID. Keep it identical to an episode's SeriesId.
        guid = id,
        providerIds = providers().mapNotNull { (provider, id) -> TitleProviderId.parse(provider, id) }.toSet(),
    )
}

private fun JsonObject.backdrop(
    tags: String,
    id: String,
): Artwork? =
    ((get(tags) as? JsonArray)?.firstOrNull() as? JsonPrimitive)
        ?.contentOrNull
        ?.takeIf(String::isNotBlank)
        ?.let { Artwork("$id/Backdrop/$it") }

/** A score out of [best], as ten. Jellyfin leaves out one it doesn't have. */
private fun JsonObject.score(
    key: String,
    best: Int,
) = text(key)?.toDoubleOrNull()?.takeIf { it > 0 && it <= best }?.let { it * 10 / best }

private val jobs = mapOf("GuestStar" to Credit.Job.Actor) + Credit.Job.entries.associateBy { it.name }

private fun JsonObject.credit(): Credit? {
    val job = jobs[text("Type")] ?: return null
    val id = required("Id")
    val role = text("Role")?.takeIf(String::isNotBlank) ?: if (job == Credit.Job.Actor) "Cast" else job.name
    val photo = text("PrimaryImageTag")?.let { Artwork("$id/Primary/$it") }
    return Credit(text("Name")?.takeIf(String::isNotBlank) ?: return null, role, photo, job, id)
}

/** The pictures for one file, by width. The player shows them small, so the size nearest Jellyfin's default will do. */
private fun JsonObject.trickplay(): Trickplay? {
    val sheets = values.map { it.jsonObject }.minByOrNull { abs((it.number("Width") ?: 0) - 320) } ?: return null
    val sizes =
        listOf("Width", "Height", "TileWidth", "TileHeight", "ThumbnailCount", "Interval").map {
            sheets.number(it)?.takeIf { size -> size > 0 } ?: return null
        }
    return Trickplay(sizes[0], sizes[1], sizes[2], sizes[3], sizes[4], sizes[5])
}

internal fun JsonObject.details(showLogos: Map<String, Artwork>): TitleDetails {
    val title = title().withShowLogo(showLogos)
    val trickplay = get("Trickplay") as? JsonObject
    val chapters =
        (get("Chapters") as? JsonArray)
            .orEmpty()
            .filterIsInstance<JsonObject>()
            .mapIndexedNotNull { index, row ->
                val start = row.positionMs("StartPositionTicks") ?: return@mapIndexedNotNull null
                val image = (row["ImageTag"] as? JsonPrimitive)?.contentOrNull
                Chapter(
                    start,
                    (row["Name"] as? JsonPrimitive)?.contentOrNull,
                    image?.let { Artwork("${title.id}/Chapter/$index/$it") },
                )
            }.sortedBy { it.startMs }
    val originalLanguage = audioLanguage(text("OriginalLanguage"))
    val known3D = text("Video3DFormat") != null
    return TitleDetails(
        title = title,
        versions =
            rows("MediaSources").mapIndexed { index, source ->
                val pictures = (trickplay?.get(source.required("Id")) as? JsonObject)?.trickplay()
                val parts = listOf(source.part(title.id, originalLanguage, known3D).copy(trickplay = pictures))
                MediaVersion(index.toLong(), source.text("Container"), parts, chapters = chapters)
            },
        year = number("ProductionYear"),
        contentRating = text("OfficialRating"),
        ratings =
            listOfNotNull(
                score("CommunityRating", 10)?.let { TitleRating("audience", it, audience = true) },
                score("CriticRating", 100)?.let { TitleRating("critics", it) },
            ),
        genres = (get("Genres") as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull },
        studios = rows("Studios").mapNotNull { it.text("Name") },
        credits = rows("People").mapNotNull { it.credit() }.distinct(),
        split = (number("PartCount") ?: 1) > 1,
    )
}

internal fun JsonObject.part(
    itemId: String,
    originalLanguage: String?,
    known3D: Boolean = false,
): MediaPart {
    val id = required("Id")
    val (external, embedded) = rows("MediaStreams").partition { it.text("IsExternal") == "true" }
    return MediaPart(
        id = id,
        key = text("ETag") ?: id,
        titleId = itemId,
        serverReports3D = known3D || text("Video3DFormat") != null,
        size = text("Size")?.toLongOrNull(),
        durationMs = positionMs("RunTimeTicks")?.takeIf { it > 0 },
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
        sidecars = external.sidecars(),
    )
}

/** The text subtitles among these streams, each as a file of its own. */
internal fun List<JsonObject>.sidecars(): List<Sidecar> =
    filter { it.text("Type") == "Subtitle" && it.text("IsTextSubtitleStream") == "true" }
        .mapNotNull {
            val index = it.number("Index")?.takeIf { index -> index >= 0 } ?: return@mapNotNull null
            // Request native scripts and SAMI. Keep Jellyfin's WebVTT conversion for other text.
            val format = Sidecar.Format.fromCodec(it.text("Codec"))
            Sidecar(
                index.toLong(),
                if (format == null || format == Sidecar.Format.Srt) Sidecar.Format.WebVtt else format,
                it.text("Language"),
                // DisplayTitle adds the codec and "External" to the language the player already shows.
                it.text("Title"),
                it.text("IsForced") == "true",
                it.text("IsHearingImpaired") == "true",
            )
        }.distinctBy { it.id }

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

internal fun JsonObject.track(): Track? {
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

                    // Jellyfin plays Dolby Vision it can't read as HDR10.
                    "HDR10", "HDR10Plus", "DOVIInvalid" -> {
                        DynamicRange.Hdr10
                    }

                    "HLG" -> {
                        DynamicRange.Hlg
                    }

                    "DOVI", "DOVIWithHDR10", "DOVIWithHLG", "DOVIWithSDR", "DOVIWithEL",
                    "DOVIWithHDR10Plus", "DOVIWithELHDR10Plus",
                    -> {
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
