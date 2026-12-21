package com.sammykins.player.core.downloads

import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StereoLayout
import com.sammykins.player.model.Title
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
    /** The saved version's intro and credits. Empty when it has none or was saved before markers were kept. */
    val markers: List<Marker>,
    val completionMs: Long? = null,
)

data class OfflineEpisode(
    val showId: String,
    val show: String,
    val season: Int?,
    /** Null when it was saved before episode numbers were kept. */
    val episode: Int?,
    /** The episode Plex put after this one when it was saved. Null for a last episode or an older download. */
    val next: EpisodeRef?,
)

/** An episode by its title ID and numbers, so a merged copy in another library still matches. */
data class EpisodeRef(
    val titleId: String,
    val season: Int?,
    val episode: Int?,
)

/**
 * The snapshot metadata for [title], whose part belongs to [titleId]. It must hold no credentials.
 * [next] is the episode after it in its show, and [markers] the saved version's.
 */
fun offlineMetadata(
    title: Title,
    titleId: String,
    markers: List<Marker>,
    next: Title?,
    part: MediaPart,
): String {
    val episode = title.kind as? TitleKind.Episode
    val following = (next?.kind as? TitleKind.Episode)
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
        .put("durationMs", title.durationMs)
        .put("completionMs", title.completionMs)
        .put("offsetMs", title.offsetMs)
        .put("watched", title.watched)
        .put("showId", episode?.showId)
        .put("show", episode?.show)
        .put("season", episode?.season)
        .put("episode", episode?.episode)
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
            next?.takeIf { episode != null }?.let {
                JSONObject().put("titleId", it.id).put("season", following?.season).put("episode", following?.episode)
            },
        ).put(
            "markers",
            JSONArray(
                markers.map { marker ->
                    JSONObject()
                        .put("kind", if (marker is Marker.Intro) "intro" else "credits")
                        .put("startMs", marker.startMs)
                        .put("endMs", marker.endMs)
                        .put("final", (marker as? Marker.Credits)?.final == true)
                },
            ),
        ).toString()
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
                json.optString("show"),
                json.int("season"),
                json.int("episode"),
                json.optJSONObject("next")?.let { next ->
                    next.text("titleId")?.let { EpisodeRef(it, next.int("season"), next.int("episode")) }
                },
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
        markers =
            (0 until markers.length()).mapNotNull { index ->
                val row = markers.optJSONObject(index) ?: return@mapNotNull null
                val start = row.optLong("startMs", -1)
                val end = row.optLong("endMs", -1)
                if (start < 0 || end <= start) return@mapNotNull null
                when (row.optString("kind")) {
                    "intro" -> Marker.Intro(start, end)
                    "credits" -> Marker.Credits(start, end, row.optBoolean("final"))
                    else -> null
                }
            },
    )
}

/**
 * Prefer the consecutive episode if it filled a gap in the snapshot, otherwise the one the snapshot named.
 * A missing episode in between gives null, so a series never skips ahead. The same quality comes first,
 * then the original, then any other conversion.
 */
fun List<Download>.nextEpisode(current: Download): Download? {
    val episode = current.offlineTitle().episode ?: return null
    val next = episode.next ?: return null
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
    val consecutive = episode.episode?.plus(1)
    if (episode.season != null && consecutive != null &&
        (next.season != episode.season || (next.episode != null && next.episode > consecutive))
    ) {
        ready
            .filter {
                val saved = it.offlineTitle().episode
                saved?.showId == episode.showId && saved.season == episode.season && saved.episode == consecutive
            }.minWithOrNull(quality)
            ?.let { return it }
    }
    return ready
        .filter {
            val saved = it.offlineTitle()
            saved.titleId == next.titleId ||
                (
                    next.episode != null && saved.episode?.showId == episode.showId &&
                        saved.episode.season == next.season && saved.episode.episode == next.episode
                )
        }.minWithOrNull(quality)
}
