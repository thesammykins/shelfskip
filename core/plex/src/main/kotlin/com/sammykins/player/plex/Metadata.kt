package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.AudioFormat
import com.sammykins.player.model.Chapter
import com.sammykins.player.model.Credit
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.EpisodeCounts
import com.sammykins.player.model.Extra
import com.sammykins.player.model.ExtraKind
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.MediaVersion
import com.sammykins.player.model.STARS
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.StereoLayout
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.TitleProviderId
import com.sammykins.player.model.Track
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.model.isCommentary
import com.sammykins.player.model.mergedTitle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

internal fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.rows(name: String) = get(name)?.jsonArray.orEmpty().map { it.jsonObject }

private fun JsonObject.number(name: String) = text(name)?.toIntOrNull()

internal fun JsonObject.flag(name: String) = text(name).let { it == "1" || it == "true" }

internal fun JsonObject.required(name: String) = requireNotNull(text(name)) { "Missing Plex field: $name" }

private fun JsonObject.artwork(vararg names: String) =
    names
        .firstNotNullOfOrNull { name ->
            text(name)?.takeIf { it.startsWith("/") && !it.startsWith("//") }
        }?.let(::Artwork)

/** Some servers include a show's logo on each season and episode, or send a still only as a snapshot. */
internal fun JsonObject.artworkImage(type: String): JsonObject? =
    (get("Image") as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull {
        it.text("type") == type && it.artwork("url") != null
    }

internal fun JsonObject.logoArtwork() = artworkImage("clearLogo")?.artwork("url")

internal fun JsonObject.title(): Title {
    val type = text("type")
    val episode = type == "episode"
    val leaves = number("leafCount")?.takeIf { it >= 0 }
    val viewed = number("viewedLeafCount")
    return Title(
        id = required("ratingKey"),
        name = required("title"),
        guid = text("guid")?.takeIf { it.startsWith("plex://") },
        providerIds =
            (listOfNotNull(text("guid")) + rows("Guid").mapNotNull { it.text("id") })
                .mapNotNull { TitleProviderId.parse(it.substringBefore("://"), it.substringAfter("://", "")) }
                .toSet(),
        durationMs = text("duration")?.toLong() ?: 0,
        offsetMs = text("viewOffset")?.toLong() ?: 0,
        kind =
            when (type) {
                "movie" -> {
                    TitleKind.Movie(number("year"))
                }

                "show" -> {
                    TitleKind.Show(number("year"))
                }

                "episode" -> {
                    val showTitleId = text("grandparentRatingKey")?.takeIf(String::isNotBlank)
                    val start = number("index")
                    TitleKind.Episode(
                        text("grandparentTitle").orEmpty(),
                        number("parentIndex"),
                        start,
                        // Matched copies in different libraries share the show's Plex GUID.
                        text("grandparentGuid")?.takeIf { it.startsWith("plex://show/") && it.length > 12 }
                            ?: showTitleId,
                        showTitleId = showTitleId,
                        episodeEnd = number("indexEnd")?.takeIf { start != null && start >= 0 && it > start },
                    )
                }

                "season" -> {
                    text("parentRatingKey")?.takeIf(String::isNotBlank)?.let {
                        TitleKind.Season(text("parentTitle").orEmpty(), number("index"), it)
                    } ?: TitleKind.Other
                }

                "collection" -> {
                    TitleKind.Collection(number("childCount") ?: 0)
                }

                // Music and photo playlists are left as Other, which no screen shows.
                "playlist" -> {
                    if (text("playlistType") == "video") TitleKind.Playlist(leaves ?: 0) else TitleKind.Other
                }

                else -> {
                    TitleKind.Other
                }
            },
        summary = text("summary")?.takeIf { it.isNotBlank() },
        // A playlist without its own poster has a composite of its first titles.
        poster = if (episode) artwork("grandparentThumb", "parentThumb") else artwork("thumb", "composite"),
        backdrop = if (episode) artwork("grandparentArt", "art", "parentArt") else artwork("art"),
        still = if (episode) artwork("thumb") ?: artworkImage("snapshot")?.artwork("url") else null,
        logo = logoArtwork(),
        watched = if (leaves != null && leaves > 0) viewed == leaves else (number("viewCount") ?: 0) > 0,
        episodeCounts =
            if (leaves != null && (type == "show" || type == "season")) {
                EpisodeCounts.of(leaves, viewed?.takeIf { it in 0..leaves }?.let { leaves - it })
            } else {
                null
            },
        playCount = number("viewCount") ?: 0,
        lastViewedAtMs = text("lastViewedAt")?.toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000),
    )
}

internal fun JsonObject.extra() =
    Extra(
        id = required("ratingKey"),
        name = required("title"),
        kind =
            when (text("subtype")) {
                "trailer" -> ExtraKind.Trailer
                "behindTheScenes" -> ExtraKind.BehindTheScenes
                "deletedScene" -> ExtraKind.DeletedScene
                "featurette" -> ExtraKind.Featurette
                "interview" -> ExtraKind.Interview
                "sceneOrSample" -> ExtraKind.Scene
                "short" -> ExtraKind.Short
                else -> ExtraKind.Other
            },
        durationMs = text("duration")?.toLongOrNull() ?: 0,
        thumb = artwork("thumb"),
    )

internal fun JsonObject.details(
    copies: List<JsonObject>,
    completion: VideoCompletion?,
    showLogos: Map<String, Artwork> = emptyMap(),
): TitleDetails {
    val titles =
        copies.map { row ->
            val title = row.title().withShowLogo(showLogos)
            title.copy(completionMs = completion?.position(title.durationMs, row.serverMarkers()))
        }
    return TitleDetails(
        title = titles.mergedTitle { it },
        copies = if (titles.size > 1) titles else emptyList(),
        watchlistId = watchlistId(),
        versions = copies.flatMap { it.versions() }.sortedWith(versionOrder),
        year = number("year"),
        contentRating = text("contentRating"),
        genres = rows("Genre").mapNotNull { it.text("tag") },
        studios = (listOfNotNull(text("studio")) + rows("Studio").mapNotNull { it.text("tag") }).distinct(),
        credits =
            Credit.Job.entries.flatMap { job ->
                val actor = job == Credit.Job.Actor
                rows(if (actor) "Role" else job.name).mapNotNull { person ->
                    person.text("tag")?.takeIf(String::isNotBlank)?.let { name ->
                        val remotePhoto = person.text("thumb")?.takeIf { it.startsWith("https://") }
                        val photo = person.artwork("thumb") ?: remotePhoto?.let(::Artwork)
                        val role = person.text("role")?.takeIf(String::isNotBlank) ?: if (actor) "Cast" else job.name
                        Credit(name, role, photo, job, person.text("id")?.takeIf { (it.toLongOrNull() ?: 0) > 0 })
                    }
                }
            },
        ratings = ratings(),
        stars = copies.firstNotNullOfOrNull { it.text("userRating")?.toFloatOrNull() }?.times(STARS / 10f),
    )
}

private val versionOrder =
    compareByDescending<MediaVersion> { it.parts.size == 1 }.thenByDescending { version ->
        version.parts
            .firstOrNull()
            ?.tracks
            ?.firstNotNullOfOrNull { (it as? Track.Video)?.format?.width } ?: 0
    }

// Plex lists chapters on the title, not on each file; a copy in another library is its own title.
private fun JsonObject.versions(): List<MediaVersion> {
    val media = rows("Media")
    if (media.isEmpty()) return emptyList()
    val chapters = chapters()
    val markers = markers()
    return media.map {
        it.version(
            required("ratingKey"),
            text("librarySectionTitle"),
            chapters,
            markers,
            text("editionTitle"),
            audioLanguage(text("originalLanguage")),
        )
    }
}

private fun JsonObject.chapters(): List<Chapter> =
    rows("Chapter")
        .mapNotNull { chapter ->
            chapter.text("startTimeOffset")?.toLongOrNull()?.takeIf { it >= 0 }?.let {
                Chapter(it, chapter.text("tag")?.takeIf(String::isNotBlank), chapter.artwork("thumb"))
            }
        }.sortedBy { it.startMs }

private val creditsChapter =
    Regex("""\b(end )?credits\b|\bend titles\b|^\s*(ending( theme| song)?|outro|ed)\s*$""", RegexOption.IGNORE_CASE)

/** A scene that follows the credits, such as "Post-credits scene". */
private val afterCredits = Regex("""\b(mid|post|after)\b.*\bcredits\b""", RegexOption.IGNORE_CASE)

private val introChapter =
    Regex("""intro|opening( credits| titles| theme| song)?|op|title sequence""", RegexOption.IGNORE_CASE)

private fun JsonObject.serverMarkers(): List<Marker> =
    rows("Marker").mapNotNull { marker ->
        val start = marker.text("startTimeOffset")?.toLongOrNull() ?: return@mapNotNull null
        val end = marker.text("endTimeOffset")?.toLongOrNull() ?: return@mapNotNull null
        if (start !in 0..<end) return@mapNotNull null
        when (marker.text("type")) {
            "intro" -> Marker.Intro(start, end)
            "credits" -> Marker.Credits(start, end, marker.flag("final"))
            "commercial" -> Marker.Commercial(start, end)
            else -> null
        }
    }

/** Only the player's skip controls may use chapters in place of missing server markers. */
private fun JsonObject.markers(): List<Marker> {
    val marked = serverMarkers()
    val duration = text("duration")?.toLongOrNull() ?: return marked
    val chapters = rows("Chapter")
    val span = { chapter: JsonObject ->
        val start = chapter.text("startTimeOffset")?.toLongOrNull()
        val end = chapter.text("endTimeOffset")?.toLongOrNull() ?: duration
        start?.takeIf { it in 0..<end }?.let { it to end }
    }
    val intro =
        chapters
            .firstOrNull { it.text("tag")?.trim()?.matches(introChapter) == true }
            ?.let(span)
            ?.takeIf { (start, _) -> start < duration / 3 }
            ?.let { (start, end) -> Marker.Intro(start, end) }
            .takeIf { marked.none { it is Marker.Intro } }
    val credits =
        chapters
            .withIndex()
            .lastOrNull { (_, chapter) ->
                chapter.text("tag")?.let { it.contains(creditsChapter) && !it.contains(afterCredits) } == true
            }?.let { (index, chapter) -> span(chapter)?.let { index to it } }
            ?.takeIf { (_, span) -> span.first > duration / 2 }
            ?.let { (index, span) -> Marker.Credits(span.first, span.second, final = index == chapters.lastIndex) }
            .takeIf { marked.none { it is Marker.Credits } }
    return (marked + listOfNotNull(intro, credits)).sortedBy { it.startMs }
}

/**
 * Plex gives a file listed under two episodes two part IDs, so compare its full path on the server, the time in
 * its part key, its size and its length. Null for a file split into parts, or when any of them is missing.
 */
private fun JsonObject.wholeFile(part: JsonObject): String? {
    val path = part.text("file")?.takeIf { it.contains('/') || it.contains('\\') } ?: return null
    val revision = Regex("/library/parts/[^/]+/([0-9]+)/.+").matchEntire(part.text("key").orEmpty())
    val size = part.text("size")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    val length = part.text("duration")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    if (revision == null || rows("Part").size != 1 || text("duration")?.toLongOrNull() != length) return null
    val identity = listOf(path, revision.groupValues[1], size, length).joinToString("\u0000")
    return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).toHexString()
}

private fun JsonObject.version(
    titleId: String,
    library: String?,
    chapters: List<Chapter>,
    markers: List<Marker>,
    edition: String?,
    originalLanguage: String?,
): MediaVersion {
    val parts =
        rows("Part").map { part ->
            val streams = part.rows("Stream")
            val name = part.text("file")?.substringAfterLast('/')?.substringAfterLast('\\')
            val tracks = streams.mapNotNull { it.track(this, name) }
            MediaPart(
                part.required("id"),
                part.required("key"),
                part.text("size")?.toLong(),
                tracks,
                titleId,
                // A file has preview frames only once the server has generated its index.
                previews = part.text("indexes")?.split(',')?.contains("sd") == true,
                roles = streams.trackRoles(),
                originalLanguage =
                    originalLanguage ?: streams
                        .mapNotNull { stream ->
                            if (stream.number("streamType") == 2 && stream.flag("original") && !stream.flag("dub") &&
                                !stream.flag("comment") && !stream.text("title").isCommentary() &&
                                stream.text("key") == null
                            ) {
                                audioLanguage(stream.text("languageTag") ?: stream.text("languageCode"))
                            } else {
                                null
                            }
                        }.distinct()
                        .singleOrNull(),
                edition = edition,
                durationMs =
                    part.text("duration")?.toLongOrNull()
                        ?: text("duration")?.toLongOrNull().takeIf { rows("Part").size == 1 },
                bitrateKbps = number("bitrate")?.takeIf { it > 0 },
                sidecars = streams.mapNotNull { it.sidecar() }.distinctBy { it.id },
                wholeFile = wholeFile(part),
            )
        }
    return MediaVersion(required("id").toLong(), text("container"), parts.joined(), library, chapters, markers)
}

/** Plex counts places, chapters and markers across a split film. A file of unknown length can't be placed in one. */
private fun List<MediaPart>.joined(): List<MediaPart> {
    if (size < 2 || any { (it.durationMs ?: 0) <= 0 }) return this
    val whole = first().copy(size = null, previews = false, durationMs = sumOf { it.durationMs ?: 0 }, rest = drop(1))
    return listOf(whole)
}

internal fun JsonObject.sidecar(): Sidecar? {
    if (number("streamType") != 3) return null
    val id = text("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    val path = "/library/streams/$id"
    val key = text("key") ?: return null
    val format = Sidecar.Format.fromCodec(text("codec")) ?: return null
    if (key != path && key != "$path.${format.extension}" &&
        !(format == Sidecar.Format.WebVtt && key == "$path.webvtt") &&
        !(format == Sidecar.Format.Smi && key == "$path.sami")
    ) {
        return null
    }
    return Sidecar(
        id,
        format,
        text("languageTag") ?: text("languageCode"),
        // Plex always sends a display title. Only the file's own name says more than its language.
        text("title"),
        flag("forced"),
        flag("hearingImpaired"),
    )
}

// Plex's stream index isn't a Matroska TrackNumber. Include unflagged siblings in the
// uniqueness check so a second English track never inherits the first one's flags.
private fun List<JsonObject>.trackRoles(): Map<TrackSignature, TrackRoles> {
    if (none {
            it.flag("comment") || it.flag("hearingImpaired") || it.flag("original") || it.flag("dub")
        }
    ) {
        return emptyMap()
    }
    val roles = mutableMapOf<TrackSignature, TrackRoles?>()
    for (stream in this) {
        if (stream.number("index") == null || stream.text("key") != null) continue
        val channels =
            when (stream.number("streamType")) {
                2 -> stream.number("channels")?.takeIf { it > 0 } ?: continue
                3 -> null
                else -> continue
            }
        val language =
            if (channels == null) {
                stream.text("languageTag")?.substringBefore('-') ?: continue
            } else {
                audioLanguage(stream.text("languageTag") ?: stream.text("languageCode")) ?: continue
            }
        if (language.isBlank() || language == "und") continue
        val key = TrackSignature(language, stream.text("title")?.takeIf(String::isNotBlank), channels)
        val comment = stream.flag("comment")
        val sdh = channels == null && stream.flag("hearingImpaired")
        val original = channels != null && stream.flag("original")
        val dubbed = channels != null && stream.flag("dub")
        roles[key] =
            if (key in roles ||
                (!comment && !sdh && !original && !dubbed)
            ) {
                null
            } else {
                TrackRoles(comment, sdh, original, dubbed)
            }
    }
    return roles.mapNotNull { (key, flags) -> flags?.let { key to it } }.toMap()
}

private fun JsonObject.dynamicRange(): DynamicRange? {
    val transfer =
        when (text("colorTrc")?.lowercase()) {
            "smpte2084", "16" -> DynamicRange.Hdr10
            "arib-std-b67", "18" -> DynamicRange.Hlg
            "bt709", "smpte170m", "bt470bg", "iec61966-2-1", "1", "6" -> DynamicRange.Sdr
            else -> null
        }
    val profile = number("DOVIProfile")
    if (profile == null && !flag("DOVIPresent")) return transfer
    val base =
        when {
            text("DOVIBLPresent") in listOf("false", "0") -> {
                null
            }

            profile == 7 -> {
                DynamicRange.Hdr10
            }

            profile == 8 -> {
                when (number("DOVIBLCompatID")) {
                    1, 6 -> DynamicRange.Hdr10
                    2 -> DynamicRange.Sdr
                    4 -> DynamicRange.Hlg
                    null -> transfer
                    else -> null
                }
            }

            profile == 9 -> {
                DynamicRange.Sdr
            }

            else -> {
                null
            }
        }
    return DynamicRange.DolbyVision(profile, base)
}

private val packing =
    Regex(
        """(?i)(?<![a-z0-9])(?:(half|full|h|f)[ ._-]?)?(sbs|side[ ._-]?by[ ._-]?side|ou|tab|tb|top[ ._-]?bottom|over[ ._-]?under)(?![a-z0-9])""",
    )

private fun stereoHint(
    name: String?,
    width: Int,
    height: Int,
): StereoLayout? {
    val tag = packing.findAll(name.orEmpty()).lastOrNull() ?: return null
    val (size, layout) = tag.destructured
    val horizontal = layout.startsWith("s", true)
    if (size.isEmpty() && layout.length <= 3 && !horizontal && !name.orEmpty().contains("3d", true)) return null
    return StereoLayout.packed(horizontal, width, height, size.firstOrNull()?.lowercaseChar()?.let { it == 'f' })
}

private fun JsonObject.track(
    media: JsonObject,
    name: String?,
): Track? {
    val id = if (number("streamType") == 3) text("id")?.toLongOrNull() ?: return null else required("id").toLong()
    val title = text("title")
    val label = text("displayTitle") ?: title
    val language = text("languageCode") ?: text("language")
    val codec = text("codec")
    return when (number("streamType")) {
        1 -> {
            val range = dynamicRange()
            val width = number("width") ?: media.number("width") ?: 0
            val height = number("height") ?: media.number("height") ?: 0
            val rate = text("frameRate")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }
            val stereo = stereoHint(title, width, height) ?: stereoHint(name, width, height)
            Track.Video(id, label, language, codec, VideoFormat(width, height, number("bitDepth"), range, stereo), rate)
        }

        2 -> {
            val atmos = listOfNotNull(title, label, text("extendedDisplayTitle")).any { it.contains("Atmos", true) }
            Track.Audio(id, label, language, AudioFormat(codec, number("channels"), atmos))
        }

        3 -> {
            Track.Subtitle(id, label, language, codec, flag("forced"))
        }

        else -> {
            null
        }
    }
}
