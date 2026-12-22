package com.sammykins.player.core.downloads

import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SavedFile
import com.sammykins.player.model.StereoLayout
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.model.audioLanguage
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What a download's snapshot records about its title, read back without a network. */
data class OfflineTitle(
    val titleId: String,
    val guid: String?,
    val durationMs: Long,
    /** Plex's bookmark when it was saved. */
    val offsetMs: Long,
    /** Whether Plex counted it watched when it was saved. */
    val watched: Boolean,
    val episode: OfflineEpisode?,
    /** Empty when the saved version has no markers or was saved before markers were kept. */
    val markers: List<Marker>,
    val completionMs: Long? = null,
    /** See [MediaPart.wholeFile]. Null when it was saved before this was kept. */
    val wholeFile: String? = null,
    /** See [TitleDetails.wholeFiles]. Null unless the title had several. */
    val files: Set<String>? = null,
) {
    /** Whether [other] is this file again, or another copy of a file that both episodes list. */
    internal fun sameFile(other: OfflineTitle) =
        (wholeFile != null && wholeFile == other.wholeFile) || (files != null && files == other.files)
}

data class OfflineEpisode(
    val showId: String,
    /** Verified copies share a heading, not track preferences or a playback identity. */
    val groupId: String,
    val show: String,
    val season: Int?,
    /** Null when it was saved before episode numbers were kept. */
    val episode: Int?,
    /** The episode Plex put after this one when it was saved. Null for a last episode or an older download. */
    val next: EpisodeRef?,
    val episodeEnd: Int? = null,
)

/** An episode by its title ID and numbers, so a merged copy in another library still matches. */
data class EpisodeRef(
    val titleId: String,
    val season: Int?,
    val episode: Int?,
)

/**
 * The snapshot metadata for [title], whose part belongs to [titleId]. It must hold no credentials.
 * [next] is the episode after it in its show, [markers] the saved version's and [files] every version's.
 */
fun offlineMetadata(
    title: Title,
    titleId: String,
    markers: List<Marker>,
    next: Title?,
    part: MediaPart,
    files: Set<String>? = null,
): String {
    val episode = title.kind as? TitleKind.Episode
    return JSONObject()
        .put("titleId", titleId)
        .put("guid", title.guid)
        .put("originalLanguage", part.originalLanguage)
        .put("rendition", part.rendition)
        .put(
            "stereo",
            part.tracks
                .filterIsInstance<Track.Video>()
                .singleOrNull()
                ?.format
                ?.stereo
                ?.name,
        ).put("source", part.sourceStamp())
        .put("audio", part.hasAudio)
        .put("wholeFile", part.wholeFile)
        .put("files", files?.stored())
        .put("durationMs", title.durationMs)
        .put("completionMs", title.completionMs)
        .put("offsetMs", title.offsetMs)
        .put("watched", title.watched)
        .put("showId", episode?.showId)
        .put("show", episode?.show)
        .put("season", episode?.season)
        .put("episode", episode?.episode)
        .put("episodeEnd", episode?.episodeEnd)
        .put(
            "roles",
            JSONArray(
                part.roles.map { (key, flags) ->
                    JSONObject()
                        .put("language", key.language)
                        .put("title", key.title)
                        .put("channels", key.channels ?: 0)
                        .put("commentary", flags.commentary)
                        .put("original", flags.original)
                        .put("dubbed", flags.dubbed)
                        .put("sdh", flags.sdh)
                },
            ),
        ).put(
            "next",
            next?.takeIf { episode != null }?.reference(),
        ).put(
            "markers",
            JSONArray(
                markers.map { marker ->
                    val kind =
                        when (marker) {
                            is Marker.Intro -> "intro"
                            is Marker.Credits -> "credits"
                            is Marker.Commercial -> "commercial"
                        }
                    JSONObject()
                        .put("kind", kind)
                        .put("startMs", marker.startMs)
                        .put("endMs", marker.endMs)
                        .put("final", (marker as? Marker.Credits)?.final == true)
                },
            ),
        ).toString()
}

private fun Set<String>.stored() = takeIf { it.size > 1 }?.let { JSONArray(it.sorted()) }

private fun Title.reference(): JSONObject {
    val episode = kind as? TitleKind.Episode
    return JSONObject().put("titleId", id).put("season", episode?.season).put("episode", episode?.episode)
}

fun MediaPart.sourceStamp(): String =
    java.security.MessageDigest
        .getInstance("SHA-256")
        .digest(key.toByteArray())
        .toHexString()

private fun OfflineSnapshot.metadata() =
    try {
        JSONObject(metadataJson)
    } catch (_: JSONException) {
        JSONObject()
    }

internal fun OfflineSnapshot.withSeries(ids: List<String>?): String? {
    val json = metadata()
    val group = ids?.let { JSONArray(it.sorted()) }
    if (json.optJSONArray("seriesIds")?.toString() == group?.toString()) return null
    return json.put("seriesIds", group).toString()
}

/** Saved before [MediaPart.wholeFile] was kept, or from a file Plex can't identify. */
internal val Download.lacksFile get() = offlineTitle().run { episode != null && wholeFile == null }

/**
 * The metadata with [current]'s file, range and next episode, or null when nothing is learned. Only for the very
 * file that was saved: a replaced file, a rematched title or a renumbered episode keeps what it has.
 */
internal fun Download.withFile(current: SavedFile): String? {
    val json = snapshot.metadata()
    val episode = current.title.kind as? TitleKind.Episode ?: return null
    // A conversion's size isn't its source's. The stamp covers the source either way.
    if (current.part.wholeFile == null ||
        (part.quality == DownloadQuality.Original && current.part.size != part.size) ||
        json.opt("source") != current.part.sourceStamp() || json.opt("guid") != current.title.guid ||
        json.opt("showId") !in listOf(episode.showId, episode.showTitleId) || json.opt("season") != episode.season ||
        json.opt("episode") != episode.episode
    ) {
        return null
    }
    return json
        .put("wholeFile", current.part.wholeFile)
        .put("files", current.files?.stored())
        .put("episodeEnd", episode.episodeEnd)
        .put("next", current.next?.reference())
        .toString()
}

private fun JSONObject.groupId(showId: String): String {
    val ids = optJSONArray("seriesIds") ?: return showId
    val members = (0 until ids.length()).map { (ids.opt(it) as? String)?.takeIf(String::isNotBlank) ?: return showId }
    if (showId !in members || members.size < 2 || members.distinct().sorted() != members) return showId
    return ids.toString()
}

/** Part IDs can survive a rewrite. Bookmarks and cues, on the other hand, may change between saves. */
internal fun OfflineSnapshot.sameVersion(
    other: OfflineSnapshot,
    titleId: String,
): Boolean {
    val saved = metadata()
    val requested = other.metadata()
    return saved.opt("titleId") == titleId && requested.opt("titleId") == titleId &&
        listOf("guid", "showId", "season", "episode", "rendition", "source").all { saved.opt(it) == requested.opt(it) }
}

/** Older ready downloads have no stamp and remain playable. A known rewrite stays in Downloads only. */
fun Download.matchesSource(current: MediaPart): Boolean =
    (current.size == null || current.size == part.size) &&
        (snapshot.metadata().opt("source") as? String)?.let { it == current.sourceStamp() } != false

/** Read off the main thread. Unlike playback, a retry needs positive evidence of the same source. */
fun Download.resumableBytes(
    title: Title,
    current: MediaPart,
): Long {
    if (volume != DownloadVolume.Internal || part.quality != DownloadQuality.Original) return 0
    val file = partialFile?.toFile() ?: return 0
    val bytes = file.length()
    if (bytes !in 1 until part.size || !file.isFile || !file.canRead() || !file.canWrite()) return 0
    val saved = snapshot.metadata()
    if (saved.opt("source") != current.sourceStamp() || saved.opt("guid") != title.guid ||
        saved.opt("rendition") != current.rendition || saved.opt("titleId") != part.titleAndPart.first
    ) {
        return 0
    }
    return bytes
}

fun Download.originalLanguage() = audioLanguage(snapshot.metadata().opt("originalLanguage") as? String)

/** False for a silent film, and for a download saved before this was kept. */
fun Download.hasAudio() = part.quality == DownloadQuality.Original && snapshot.metadata().opt("audio") == true

fun Download.stereoHint(): StereoLayout? {
    if (part.quality != DownloadQuality.Original) return null
    val name = snapshot.metadata().opt("stereo") as? String ?: return null
    return StereoLayout.entries.firstOrNull { it.name == name }
}

/** Converted copies can have different tracks. Only use source roles for the exact original. */
fun Download.trackRoles(): Map<TrackSignature, TrackRoles> {
    if (part.quality != DownloadQuality.Original) return emptyMap()
    val roles = snapshot.metadata().optJSONArray("roles") ?: return emptyMap()
    return buildMap {
        for (i in 0 until roles.length()) {
            val role = roles.optJSONObject(i) ?: continue
            val language = role.opt("language") as? String ?: continue
            val channels = role.optInt("channels", -1)
            if (channels < 0 || language.isBlank()) continue
            val key = TrackSignature(language, role.opt("title") as? String, channels.takeIf { it > 0 })
            put(
                key,
                TrackRoles(
                    role.optBoolean("commentary"),
                    channels == 0 && role.optBoolean("sdh"),
                    role.optBoolean("original"),
                    role.optBoolean("dubbed"),
                ),
            )
        }
    }
}

/** Reads the snapshot back. Keys an older download lacks come back empty or null, never as an error. */
fun Download.offlineTitle(): OfflineTitle {
    val json = snapshot.metadata()

    // optInt turns malformed season numbers into Specials, which is a deletion scope.
    fun JSONObject.int(key: String) = (opt(key) as? Int)?.takeIf { it >= 0 }

    fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf(String::isNotBlank)
    val episode =
        json.text("showId")?.let { showId ->
            OfflineEpisode(
                showId,
                json.groupId(showId),
                json.optString("show"),
                json.int("season"),
                json.int("episode"),
                json.optJSONObject("next")?.let { next ->
                    next.text("titleId")?.let { EpisodeRef(it, next.int("season"), next.int("episode")) }
                },
                json.int("episodeEnd")?.takeIf { it > (json.int("episode") ?: Int.MAX_VALUE) },
            )
        }
    val markers = json.optJSONArray("markers") ?: JSONArray()
    return OfflineTitle(
        titleId = part.titleAndPart.first,
        guid = json.text("guid"),
        durationMs = json.optLong("durationMs"),
        completionMs = json.optLong("completionMs").takeIf { it in 1..json.optLong("durationMs") },
        offsetMs = json.optLong("offsetMs"),
        watched = json.optBoolean("watched"),
        episode = episode,
        wholeFile = json.text("wholeFile"),
        files =
            json.optJSONArray("files")?.let { files ->
                (0 until files.length()).mapTo(mutableSetOf(), files::optString)
            },
        markers =
            (0 until markers.length()).mapNotNull { index ->
                val row = markers.optJSONObject(index) ?: return@mapNotNull null
                val start = row.optLong("startMs", -1)
                val end = row.optLong("endMs", -1)
                if (start < 0 || end <= start) return@mapNotNull null
                when (row.optString("kind")) {
                    "intro" -> Marker.Intro(start, end)
                    "credits" -> Marker.Credits(start, end, row.optBoolean("final"))
                    "commercial" -> Marker.Commercial(start, end)
                    else -> null
                }
            },
    )
}

/**
 * Prefer the consecutive episode if it filled a gap in the snapshot, otherwise the one the snapshot named.
 * A missing episode in between gives null, so a series never skips ahead. The same quality comes first,
 * then the original, then any other conversion. An episode saved from the same whole file is passed over unless
 * [startMs] says one of its copies has a place to resume. That copy then comes next.
 */
fun List<Download>.nextEpisode(
    current: Download,
    startMs: (Download) -> Long = { it.offlineTitle().offsetMs },
): Download? {
    val played = current.offlineTitle()
    val passed = mutableSetOf(current.id)
    var copies = after(current)
    while (copies.isNotEmpty() && copies.first().offlineTitle().sameFile(played)) {
        copies.firstOrNull { startMs(it) > 0 }?.let { return it }
        if (!passed.add(copies.first().id)) return null
        copies = after(copies.first())
    }
    return copies.firstOrNull()
}

/** The ready copies of the episode after [current], best first. */
private fun List<Download>.after(current: Download): List<Download> {
    val episode = current.offlineTitle().episode ?: return emptyList()
    val next = episode.next
    val ready =
        filter { row ->
            row.id != current.id &&
                row.part.serverId == current.part.serverId &&
                row.state is DownloadState.Ready
        }
    val quality =
        compareBy<Download> {
            when (it.part.quality) {
                current.part.quality -> 0
                DownloadQuality.Original -> 1
                else -> 2
            }
        }
    val consecutive = (episode.episodeEnd ?: episode.episode)?.plus(1)
    if (episode.season != null && consecutive != null &&
        // Without a next episode this was the newest when it was saved, so a later save can follow it.
        (next == null || next.season != episode.season || (next.episode != null && next.episode > consecutive))
    ) {
        ready
            .filter {
                val saved = it.offlineTitle().episode
                saved?.groupId == episode.groupId && saved.season == episode.season && saved.episode == consecutive
            }.sortedWith(quality)
            .takeIf { it.isNotEmpty() }
            ?.let { return it }
    }
    if (next == null) return emptyList()
    return ready
        .filter {
            val saved = it.offlineTitle()
            saved.titleId == next.titleId ||
                (
                    next.episode != null && saved.episode?.groupId == episode.groupId &&
                        saved.episode.season == next.season && saved.episode.episode == next.episode
                )
        }.sortedWith(quality)
}
