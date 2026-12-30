package com.sammykins.player.model

data class Title(
    val id: String,
    val name: String,
    val durationMs: Long,
    val offsetMs: Long,
    val kind: TitleKind = TitleKind.Other,
    val summary: String? = null,
    val poster: Artwork? = null,
    val backdrop: Artwork? = null,
    /** An episode's own frame; movies and shows have none. */
    val still: Artwork? = null,
    /** The name as drawn for a movie or show, on a clear background. An episode has its show's. */
    val logo: Artwork? = null,
    val watched: Boolean = false,
    val lastViewedAtMs: Long? = null,
    val guid: String? = null,
    val resumePart: ResumePart? = null,
    val playCount: Int = 0,
    /** First position that counts as a finish for this particular copy. */
    val completionMs: Long? = null,
    /** Present on a shared shelf only. Server calls always use the original [id]. */
    val source: CatalogSource? = null,
    /** False for a Watchlist title this server doesn't have. Its [id] is Plex's own, and there is nothing to open. */
    val available: Boolean = true,
    /** The viewer's counts for this show or season, never the number of child folders. */
    val episodeCounts: EpisodeCounts? = null,
    /** External catalogue IDs. They never identify a server route, download, or progress record. */
    val providerIds: Set<TitleProviderId> = emptySet(),
) {
    val cardId: String get() = source?.let { "${it.storageId}:$id" } ?: id

    val watchProgress: Float?
        get() =
            when (kind) {
                is TitleKind.Show, is TitleKind.Season -> {
                    episodeCounts?.progress
                }

                is TitleKind.Movie, is TitleKind.Episode -> {
                    if (offsetMs in 1 until durationMs) offsetMs.toFloat() / durationMs else null
                }

                else -> {
                    null
                }
            }

    /** A listing can omit inherited images. Use the server item ID, never a name or a cross-library GUID. */
    fun withShowLogo(logos: Map<String, Artwork>): Title {
        if (logo != null || logos.isEmpty()) return this
        val show =
            when (kind) {
                is TitleKind.Episode -> kind.showTitleId
                is TitleKind.Season -> kind.showTitleId
                is TitleKind.Show -> id
                else -> null
            }
        return logos[show]?.let { copy(logo = it) } ?: this
    }

    fun caption(detail: String?): String =
        listOfNotNull(source?.name, detail?.takeIf { it.isNotEmpty() }).joinToString(" · ")
}

/** Jellyfin can report episodes left without telling us how many there are. */
@ConsistentCopyVisibility
data class EpisodeCounts private constructor(
    val total: Int?,
    val unwatched: Int?,
) {
    val progress: Float?
        get() =
            if (total != null && unwatched != null && unwatched in 1 until total) {
                (total - unwatched).toFloat() / total
            } else {
                null
            }

    companion object {
        fun of(
            total: Int?,
            unwatched: Int?,
        ): EpisodeCounts? {
            val size = total?.takeIf { it >= 0 }
            val left = unwatched?.takeIf { it >= 0 && (size == null || it <= size) }
            return if (size == null && left == null) null else EpisodeCounts(size, left)
        }
    }
}

/** Why a server has nothing on show. */
enum class ServerStatus { Connecting, NotResponding, NoAccess }

data class CatalogSource(
    val storageId: String,
    val name: String,
)

/** The single original identified by Continue Watching, without its playable URL. */
data class ResumePart(
    val id: String,
    val size: Long,
    val stamp: String,
    val resolution: Resolution,
)

sealed interface TitleKind {
    data class Movie(
        val year: Int?,
    ) : TitleKind

    data class Show(
        val year: Int?,
    ) : TitleKind

    data class Episode(
        val show: String,
        val season: Int?,
        val episode: Int?,
        val showId: String? = null,
        /** Server item to open. The shared [showId] used for preferences can span libraries. */
        val showTitleId: String? = null,
        /** Inclusive last episode for a file that spans several episodes. */
        val episodeEnd: Int? = null,
    ) : TitleKind {
        /** "S1 E2", or null when either number is missing. */
        val number get() = if (season == null || episode == null) null else "S$season E$episode"
    }

    /** A season, which opens as its show: [showTitleId] is the show's title id. */
    data class Season(
        val show: String,
        val index: Int?,
        val showTitleId: String,
    ) : TitleKind

    /** A Plex collection of [size] titles. It opens as a [TitleGroup]. */
    data class Collection(
        val size: Int,
    ) : TitleKind

    /** A video playlist of [size] titles, played in order. It opens as a [TitleGroup]. */
    data class Playlist(
        val size: Int,
    ) : TitleKind

    data object Other : TitleKind
}

/** The screen a title opens: Details for a title, or the collection and playlist screen for a group. */
sealed interface Destination {
    val sourceId: String?

    /**
     * [season] is the season number to open a show on, when a season card was chosen. [preview] is the
     * card that was chosen, so Details can show its artwork before the server answers. A show opens on [episode].
     */
    data class Details(
        val titleId: String,
        val season: Int? = null,
        override val sourceId: String? = null,
        val preview: Title? = null,
        val episode: String? = null,
    ) : Destination

    data class Group(
        val groupId: String,
        override val sourceId: String? = null,
    ) : Destination
}

/** An episode's series, opened on that episode. Null for anything else, or without a series to open. */
val Title.seriesDestination: Destination.Details?
    get() {
        val episode = kind as? TitleKind.Episode ?: return null
        val showId = episode.showTitleId ?: return null
        if (!available) return null
        // What the episode knows about its series. Without a series poster, Jellyfin falls back to the episode's still.
        val series =
            Title(
                showId,
                episode.show,
                0,
                0,
                TitleKind.Show(null),
                poster = poster.takeIf { it != still },
                backdrop = backdrop,
                logo = logo,
            ).takeIf { episode.show.isNotBlank() }
        return Destination.Details(showId, episode.season, source?.storageId, series, id)
    }

/** Where selecting this title goes. A season opens its show; a title of an unknown kind opens nothing. */
val Title.destination: Destination?
    get() =
        if (!available) {
            null
        } else {
            when (val kind = kind) {
                is TitleKind.Movie, is TitleKind.Show, is TitleKind.Episode -> {
                    Destination.Details(
                        id,
                        sourceId = source?.storageId,
                        preview = this,
                    )
                }

                is TitleKind.Season -> {
                    Destination.Details(
                        kind.showTitleId,
                        kind.index,
                        source?.storageId,
                        // Plex gives a season its show's backdrop. Without one, the season's poster isn't on the show's page.
                        preview = takeIf { backdrop != null },
                    )
                }

                is TitleKind.Collection, is TitleKind.Playlist -> {
                    Destination.Group(id, source?.storageId)
                }

                TitleKind.Other -> {
                    null
                }
            }
        }

/** A collection or playlist and its titles, in the server's order. */
data class TitleGroup(
    val title: Title,
    val items: List<Title>,
    private val entries: List<Title> = items,
    /** Whether this viewer can change it with the server’s [GroupEditor]. */
    val editable: Boolean = false,
) {
    init {
        require(title.kind is TitleKind.Collection || title.kind is TitleKind.Playlist)
    }

    /** Playlists can repeat a movie or episode even though it has only one card. */
    val playable: List<Title> get() = entries.filter { it.kind is TitleKind.Movie || it.kind is TitleKind.Episode }
}

/** An image on the server. Only that server’s own module turns it into a URL. */
data class Artwork(
    val path: String,
    val sourceId: String? = null,
)

/** Artwork a server can return at any width. [width] and [height] give the shape the screen asked for. */
class SizedArtwork(
    val width: Int,
    val height: Int,
    /** The URL for a width in pixels, in the same shape. The server never enlarges a smaller source. */
    val at: (width: Int) -> String,
)

/** A row the server suggests, such as Continue Watching or Recently Added Movies. */
data class Hub(
    val id: String,
    val name: String,
    val titles: List<Title>,
    /** What decides the titles, shown beside the name when the name doesn't say. */
    val order: String? = null,
    /** Whether there are titles past the ones listed here. */
    val more: Boolean = false,
)

/** A trailer or other short video a server keeps with a title. It always plays from the start and keeps no place. */
data class Extra(
    val id: String,
    val name: String,
    val kind: ExtraKind,
    val durationMs: Long,
    val thumb: Artwork?,
)

/** In the order Details lists them: trailers first, as in Plex and Infuse. */
enum class ExtraKind { Trailer, BehindTheScenes, DeletedScene, Featurette, Interview, Scene, Short, Other }

/** A library, or the server's collections or video playlists, which Library lists beside its libraries. */
enum class SectionKind { Movies, Shows, Collections, Playlists, Other }

data class LibrarySection(
    val id: String,
    val name: String,
    val kind: SectionKind,
)

enum class Resolution { UHD, FULL_HD, HD, SD, UNKNOWN }

val Resolution?.label get() =
    when (this) {
        Resolution.UHD -> "4K"
        Resolution.FULL_HD -> "1080p"
        Resolution.HD -> "720p"
        Resolution.SD -> "SD"
        else -> null
    }

data class PlaybackQuality(
    val lowest: Resolution = Resolution.SD,
    val highest: Resolution = Resolution.UHD,
    val target: () -> PlaybackTarget = { PlaybackTarget() },
) {
    init {
        require(lowest != Resolution.UNKNOWN && highest.ordinal <= lowest.ordinal)
    }

    /** The best file of the cut to resume. Null when the viewer has to choose a cut, or none fits. */
    fun preferred(details: TitleDetails): MediaPart? = details.resumed?.let { preferred(it.versions) }

    fun preferred(versions: List<MediaVersion>): MediaPart? {
        val parts = versions.mapNotNull { it.parts.singleOrNull() }
        val eligible = parts.filter { accepts(it.video?.format?.resolution ?: Resolution.UNKNOWN) }
        if (eligible.size < 2) return eligible.singleOrNull()
        return target().best(eligible)
    }

    fun accepts(resolution: Resolution): Boolean =
        resolution.ordinal in highest.ordinal..lowest.ordinal ||
            (resolution == Resolution.UNKNOWN && lowest == Resolution.SD && highest == Resolution.UHD)
}

sealed interface DynamicRange {
    val label: String
        get() =
            when (this) {
                Hdr10 -> "HDR10"
                Hlg -> "HLG"
                is DolbyVision -> "Dolby Vision"
                Sdr -> "SDR"
            }

    sealed interface Standard : DynamicRange

    data object Sdr : Standard

    data object Hdr10 : Standard

    data object Hlg : Standard

    data class DolbyVision(
        val profile: Int?,
        val base: Standard? = null,
    ) : DynamicRange {
        init {
            require(profile != 5 || base == null)
        }
    }
}

enum class StereoLayout(
    val sideBySide: Boolean,
    val aspectScale: Float,
) {
    HalfSbs(true, 1f),
    FullSbs(true, 0.5f),
    HalfTopBottom(false, 1f),
    FullTopBottom(false, 2f),
    ;

    companion object {
        // Dimensions distinguish full from squeezed only after a tag establishes the packing axis.
        fun packed(
            sideBySide: Boolean,
            width: Int,
            height: Int,
            full: Boolean? = null,
        ): StereoLayout =
            if (sideBySide) {
                if (full ?: (height > 0 && width > height * 2.7)) FullSbs else HalfSbs
            } else {
                if (full ?: (width > 0 && width < height * 1.3)) FullTopBottom else HalfTopBottom
            }
    }
}

data class VideoFormat(
    val width: Int,
    val height: Int,
    val bitDepth: Int?,
    val range: DynamicRange?,
    val stereo: StereoLayout? = null,
) {
    val resolution: Resolution get() =
        when {
            width >= 3840 || height >= 2160 -> Resolution.UHD
            width >= 1920 || height >= 1080 -> Resolution.FULL_HD
            width >= 1280 || height >= 720 -> Resolution.HD
            width > 0 || height > 0 -> Resolution.SD
            else -> Resolution.UNKNOWN
        }
}

data class AudioFormat(
    val codec: String?,
    val channels: Int?,
    val atmos: Boolean,
)

sealed interface Track {
    val id: Long
    val label: String?
    val language: String?

    data class Video(
        override val id: Long,
        override val label: String?,
        override val language: String?,
        val codec: String?,
        val format: VideoFormat,
        val frameRate: Float? = null,
    ) : Track

    data class Audio(
        override val id: Long,
        override val label: String?,
        override val language: String?,
        val format: AudioFormat,
    ) : Track

    data class Subtitle(
        override val id: Long,
        override val label: String?,
        override val language: String?,
        val codec: String?,
        val forced: Boolean,
    ) : Track
}

/** Embedded tracks only. A null channel count denotes a subtitle, never unknown audio. */
data class TrackSignature(
    val language: String,
    val title: String?,
    val channels: Int?,
)

data class TrackRoles(
    val commentary: Boolean,
    val sdh: Boolean,
    val original: Boolean = false,
    val dubbed: Boolean = false,
)

data class MediaPart(
    val id: String,
    val key: String,
    val size: Long?,
    val tracks: List<Track>,
    val titleId: String? = null,
    /** Whether the server has made preview frames for this file, for scrubbing. */
    val previews: Boolean = false,
    val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
    val edition: String? = null,
    val durationMs: Long? = null,
    val bitrateKbps: Int? = null,
    val sidecars: List<Sidecar> = emptyList(),
    val originalLanguage: String? = null,
    /** Includes multiview video, which has no side-by-side or top-bottom layout. */
    val serverReports3D: Boolean = false,
    /**
     * Identifies one version of one file on the server, played from start to end. A server can list a file under
     * several episodes, each with its own part [id]. Null when the server doesn't give enough to be sure.
     */
    val wholeFile: String? = null,
    /** Jellyfin's pictures for scrubbing this file. Null when it has made none. */
    val trickplay: Trickplay? = null,
    /** The files after this one when a film is split across several. They play as one, [durationMs] long together. */
    val rest: List<MediaPart> = emptyList(),
) {
    /** Whether playing this part from [placeMs] would play all of [played] again. */
    fun repeats(
        played: MediaPart?,
        placeMs: Long,
    ) = placeMs <= 0 && wholeFile != null && wholeFile == played?.wholeFile

    val video get() = tracks.firstNotNullOfOrNull { it as? Track.Video }
    val is3D get() = serverReports3D || video?.format?.stereo != null
    val hasAudio get() = tracks.any { it is Track.Audio }
    val averageKbps: Int?
        get() {
            if (bitrateKbps != null && bitrateKbps > 0) return bitrateKbps
            if (size == null || size <= 0 || durationMs == null || durationMs <= 0) return null
            return (size * 8.0 / durationMs).toInt().takeIf { it > 0 }
        }

    /** Only substitute a single original with the same edition and video and audio formats. */
    val rendition: String?
        get() {
            val video = video ?: return null
            if (video.format.resolution == Resolution.UNKNOWN) return null
            val audio = tracks.filterIsInstance<Track.Audio>().map { it.language to it.format }
            // Saved downloads predate base-layer detection and recorded unspecified transfers as SDR.
            val format = video.format
            val range =
                when (val source = format.range) {
                    is DynamicRange.DolbyVision -> "DolbyVision(profile=${source.profile})"
                    else -> source ?: DynamicRange.Sdr
                }
            val key =
                "VideoFormat(width=${format.width}, height=${format.height}, " +
                    "bitDepth=${format.bitDepth}, range=$range)"
            return listOf(edition, video.codec, key, audio).toString() + (format.stereo?.let { ":$it" } ?: "")
        }
}

data class MediaVersion(
    val id: Long,
    val container: String?,
    val parts: List<MediaPart>,
    val library: String? = null,
    /** The file's chapters in order. Empty when it has none. */
    val chapters: List<Chapter> = emptyList(),
    /** Marked stretches of the file in order, such as its opening titles. Empty when it has none. */
    val markers: List<Marker> = emptyList(),
)

/** A stretch of a file that a viewer may skip. */
sealed interface Marker {
    val startMs: Long
    val endMs: Long

    data class Intro(
        override val startMs: Long,
        override val endMs: Long,
    ) : Marker {
        init {
            require(startMs in 0..<endMs)
        }
    }

    data class Commercial(
        override val startMs: Long,
        override val endMs: Long,
    ) : Marker {
        init {
            require(startMs in 0..<endMs)
        }
    }

    /** The whole of a trailer that plays before a film. */
    data class Trailer(
        override val endMs: Long,
    ) : Marker {
        override val startMs = 0L

        init {
            require(endMs > 0)
        }
    }

    /** Closing credits. [final] when nothing but credits follows them, so the story is over at [startMs]. */
    data class Credits(
        override val startMs: Long,
        override val endMs: Long,
        val final: Boolean,
    ) : Marker {
        init {
            require(startMs in 0..<endMs)
        }
    }
}

/** Small pictures of a file, one every [intervalMs], laid out in rows on sheets of [columns] by [rows]. */
data class Trickplay(
    val width: Int,
    val height: Int,
    val columns: Int,
    val rows: Int,
    val count: Int,
    val intervalMs: Int,
)

/** A chapter of a file: where it starts, its name when the file gives one, and a frame from it. */
data class Chapter(
    val startMs: Long,
    val name: String?,
    val image: Artwork?,
) {
    init {
        require(startMs >= 0)
    }
}

const val STARS = 5

data class TitleDetails(
    val title: Title,
    val versions: List<MediaVersion>,
    val year: Int? = null,
    val contentRating: String? = null,
    val genres: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val credits: List<Credit> = emptyList(),
    val ratings: List<TitleRating> = emptyList(),
    /** This viewer's own rating in stars, up to [STARS]. Null when they haven't rated it. */
    val stars: Float? = null,
    val watchlistId: WatchlistId? = null,
    /** Original server identities for playback and progress, before combining bookmarks. */
    val copies: List<Title> = emptyList(),
    /** Jellyfin lists only the first file of a split film here. The others are items of their own. */
    val split: Boolean = false,
) {
    /** The file any viewer would play, or null when there is a choice to make. */
    val onlyPart get() = versions.singleOrNull()?.parts?.singleOrNull()

    /** Every version's [MediaPart.wholeFile], or null when any version lacks one. */
    val wholeFiles: Set<String>?
        get() = versions.map { it.parts.singleOrNull()?.wholeFile ?: return null }.toSet().takeIf { it.isNotEmpty() }

    /** Whether both titles list exactly the same files, such as an HD and a 4K file that each hold two episodes. */
    fun sameFiles(other: TitleDetails) = wholeFiles.let { it != null && it == other.wholeFiles }

    fun owner(part: MediaPart): Title = copies.firstOrNull { it.id == part.titleId } ?: title

    /** These details narrowed to each cut: its own files, length, place and the copies that share them. */
    val cuts: List<TitleDetails>
        get() {
            val groups = copies.cuts { it }
            if (groups.size == 1) return listOf(this)
            return groups.map { group ->
                val ids = group.map { it.id }
                copy(
                    title = group.mergedTitle { it },
                    copies = if (group.size > 1) group else emptyList(),
                    versions = versions.filter { version -> version.parts.any { it.titleId in ids } },
                )
            }
        }

    /** The cut that holds the copy [titleId]. */
    fun cut(titleId: String?): TitleDetails =
        cuts.firstOrNull { cut -> cut.title.id == titleId || cut.copies.any { it.id == titleId } } ?: this

    /** The cut Resume returns to, or null when there are several and none has been viewed. */
    val resumed: TitleDetails?
        get() {
            val cuts = cuts
            return cuts.singleOrNull()
                ?: cuts
                    .maxWith(compareBy(resumeOrder) { it.title })
                    .takeIf { it.title.lastViewedAtMs != null || it.title.offsetMs > 0 || it.title.watched }
        }
}

/** The server's current record of a file saved earlier, and the episode after it. */
data class SavedFile(
    val title: Title,
    val part: MediaPart,
    /** See [TitleDetails.wholeFiles]. */
    val files: Set<String>?,
    val next: Title?,
)

@JvmInline
value class WatchlistId(
    val value: String,
)

data class Credit(
    val name: String,
    val role: String,
    val photo: Artwork?,
    val job: Job,
    val id: String?,
) {
    enum class Job { Actor, Director, Writer, Producer }
}

data class TitleRating(
    val source: String,
    val value: Double,
    val audience: Boolean = false,
    val reviews: ReviewPage? = null,
)

sealed interface ReviewPage {
    data class Direct(
        val url: String,
    ) : ReviewPage

    data class RottenTomatoes(
        val imdbId: String,
        val show: Boolean,
    ) : ReviewPage
}
