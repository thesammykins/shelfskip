package com.sammykins.player.feature.player

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.downloads.Download
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.OfflineTitle
import com.sammykins.player.core.downloads.SavedChapter
import com.sammykins.player.core.downloads.chapters
import com.sammykins.player.core.downloads.hasAudio
import com.sammykins.player.core.downloads.matchesSource
import com.sammykins.player.core.downloads.nextEpisode
import com.sammykins.player.core.downloads.offlineTitle
import com.sammykins.player.core.downloads.originalLanguage
import com.sammykins.player.core.downloads.stereoHint
import com.sammykins.player.core.downloads.subtitles
import com.sammykins.player.core.downloads.titleAndPart
import com.sammykins.player.core.downloads.trackRoles
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.Chapter
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.model.label
import com.sammykins.player.playback.CastRelay
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

internal val MediaPart.fileVideo get() = tracks.filterIsInstance<Track.Video>().singleOrNull()?.format

internal suspend fun Downloads.savedOriginal(
    serverId: String,
    owner: String,
    part: MediaPart,
    guid: String?,
): Download? =
    all.first().firstOrNull {
        it.part.serverId == serverId && it.part.quality == DownloadQuality.Original &&
            it.part.titleAndPart == (owner to part.id) && it.state is DownloadState.Ready &&
            it.matchesSource(part) && it.offlineTitle().guid == guid
    }

internal fun PlexServer.stream(part: MediaPart): Original.Stream =
    Original.Stream(
        partUrl(part),
        calls,
        part.roles,
        subtitles(part),
        part.fileVideo,
        part.originalLanguage,
        hasAudio = part.hasAudio,
        durationMs = (part.durationMs ?: 0) - part.rest.sumOf { it.durationMs ?: 0 },
        rest = part.rest.map(::stream),
    )

internal fun PlexServer.castQualities(
    details: TitleDetails,
    original: MediaPart,
    audio: PlaybackTrack?,
    subtitle: PlaybackTrack?,
): List<CastQuality> =
    castQualities(details, original, audio, subtitle, ::relay) { file, container, receiver ->
        CastStream(CastRelay(receiver, partUrl(file), calls, container))
    }

internal fun castQualities(
    details: TitleDetails,
    original: MediaPart,
    audio: PlaybackTrack?,
    subtitle: PlaybackTrack?,
    relay: (CastDelivery, Inet4Address) -> CastStream,
    open: (MediaPart, String?, Inet4Address) -> CastStream,
): List<CastQuality> =
    buildList {
        val duration = original.durationMs ?: details.title.durationMs
        val direct = CastDelivery.forPart(original, audio, subtitle)
        val lower = CastDelivery.forPart(original, audio, subtitle, StreamLimit.HD)
        val versions =
            details.cut(original.titleId).versions.sortedByDescending { it.parts.singleOrNull()?.id == original.id }
        if (versions
                .firstOrNull()
                ?.parts
                ?.singleOrNull()
                ?.id != original.id
        ) {
            return@buildList
        }
        for (version in versions) {
            val part = version.parts.singleOrNull() ?: continue
            val current = part.id == original.id
            val file = if (current) original else part
            val format =
                when (CastRelay.contentType(version.container)) {
                    "video/mp4" -> CastQuality.Format.Mp4
                    "video/webm" -> CastQuality.Format.WebM
                    else -> CastQuality.Format.Unsupported
                }
            val samePicture =
                part.is3D == original.is3D && part.fileVideo?.stereo == original.fileVideo?.stereo &&
                    part.durationMs?.let { abs(it - duration) <= 2000 } == true
            val sameEdition = file.sameEdition(original)
            // A file relay sends one file, and can't select a particular soundtrack or turn subtitles on.
            val needsConversion =
                file.rest.isNotEmpty() || subtitle != null ||
                    (audio != null && (file.audioId(audio) == null || file.tracks.count { it is Track.Audio } > 1))
            if (!current &&
                (!samePicture || !sameEdition || format == CastQuality.Format.Unsupported || needsConversion)
            ) {
                continue
            }
            if (format == CastQuality.Format.Unsupported || needsConversion) {
                val container = version.container?.uppercase() ?: "Unknown format"
                val reason =
                    when {
                        lower != null -> "$container · Needs conversion"
                        subtitle != null -> "Can’t send these subtitles"
                        original.is3D -> "Can’t convert 3D video"
                        else -> "Can’t match the audio track"
                    }
                add(CastQuality("Original", reason, CastQuality.Format.Unsupported, open = null))
                continue
            }
            val track = file.tracks.filterIsInstance<Track.Video>().singleOrNull()
            val video = track?.format
            val resolution = video?.resolution.label
            val label = if (current) "Original" else resolution ?: "Other version"
            val info =
                listOfNotNull(
                    resolution.takeIf { current },
                    track?.codec?.uppercase(),
                    video?.range?.label,
                    file.bitrateKbps?.let { "$it kbps" },
                    "Compatibility unknown".takeIf { video?.resolution == Resolution.UHD },
                ).joinToString(" · ")
            add(CastQuality(label, info, format) { receiver -> open(file, version.container, receiver) })
        }
        if (direct != null && first().open == null) add(direct.choice(relay))
        if (lower == null) return@buildList
        if (original.fileVideo?.resolution !in listOf(Resolution.HD, Resolution.SD)) {
            CastDelivery.forPart(original, audio, subtitle, StreamLimit.FullHD)?.let { add(it.choice(relay)) }
        }
        add(lower.choice(relay))
    }

internal fun MediaPart.sameEdition(other: MediaPart) =
    edition.orEmpty().trim().equals(other.edition.orEmpty().trim(), true)

private fun TitleDetails.hasOtherVersion(partId: String) =
    versions.any { version -> version.parts.singleOrNull()?.let { it.id != partId } == true }

private fun Download.localTitle(saved: OfflineTitle = offlineTitle()): Title {
    val kind =
        saved.episode?.let { TitleKind.Episode(it.show, it.season, it.episode, it.showId) } ?: TitleKind.Other
    return Title(
        saved.titleId,
        snapshot.title,
        saved.durationMs,
        saved.offsetMs,
        kind,
        guid = saved.guid,
        completionMs = saved.completionMs,
    )
}

/** The next saved episode as the player offers it, starting where this box or Plex last left it. */
private fun Download.asNext(context: Context): NextEpisode {
    val title = localTitle()
    return NextEpisode(title, title.id, part.titleAndPart.second, startMs(context, title))
}

private fun Download.startMs(
    context: Context,
    title: Title = localTitle(),
): Long =
    PlaybackProgress(context, part.serverId)
        .resumePosition(title.id, title.offsetMs, title.guid, downloadedAtMs)
        .coerceIn(0, title.durationMs.coerceAtLeast(0))

/** The info shelf's line: year, rating, and the file's resolution, HDR type with its Dolby Vision profile, and audio. */
internal fun TitleDetails.facts(part: MediaPart): List<String> {
    val video = part.video?.format
    val audio = part.tracks.filterIsInstance<Track.Audio>().firstOrNull()
    return listOfNotNull(
        year?.toString(),
        contentRating,
        video?.resolution.label,
        when (val range = video?.range) {
            DynamicRange.Hdr10 -> {
                "HDR10"
            }

            DynamicRange.Hlg -> {
                "HLG"
            }

            is DynamicRange.DolbyVision -> {
                listOfNotNull(
                    "Dolby Vision",
                    range.profile?.let { "Profile $it" },
                ).joinToString(" ")
            }

            else -> {
                null
            }
        },
        audio?.let { if (it.format.atmos) "Dolby Atmos" else it.label },
    )
}

@Composable
fun OpenDownload(
    downloads: Downloads,
    id: Int,
    server: PlexServer?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    output: PlaybackOutput = PlaybackOutput(),
    pip: PlayerPictureInPicture? = null,
    screenOff: ScreenOffPlayback? = null,
    remote: PlaybackRemote? = null,
    cues: PlaybackCues = PlaybackCues(),
    /**
     * Opens the saved episode after this one, by download ID. Only a ready download is offered, and
     * a missing episode in between ends playback, so a series never skips ahead.
     */
    onNext: ((Int) -> Unit)? = null,
) {
    key(downloads, id) {
        OpenSaved(
            downloads,
            server,
            onExit,
            output,
            pip,
            screenOff,
            remote,
            cues,
            onNext,
            null,
            modifier,
        ) { downloads.get(id) }
    }
}

private data class SavedPlayback(
    val row: Download,
    val original: Original.Download,
    val title: Title,
    val startMs: Long,
    val chapters: List<SavedChapter>,
    val markers: List<Marker>,
)

@Composable
private fun OpenSaved(
    downloads: Downloads,
    server: PlexServer?,
    onExit: () -> Unit,
    output: PlaybackOutput,
    pip: PlayerPictureInPicture?,
    screenOff: ScreenOffPlayback?,
    remote: PlaybackRemote?,
    cues: PlaybackCues,
    onNext: ((Int) -> Unit)?,
    homeOffset: Long?,
    modifier: Modifier = Modifier,
    load: suspend () -> Download?,
) {
    val context = LocalContext.current.applicationContext
    var saved by remember { mutableStateOf<SavedPlayback?>(null) }
    var loading by remember { mutableStateOf(true) }
    val loadRow by rememberUpdatedState(load)
    LaunchedEffect(Unit) {
        saved =
            withContext(Dispatchers.IO) {
                val row = loadRow() ?: return@withContext null
                val ready = row.state as? DownloadState.Ready ?: return@withContext null
                val metadata = row.offlineTitle()
                val title = row.localTitle(metadata)
                val position =
                    PlaybackProgress(context, row.part.serverId).resumePosition(
                        title.id,
                        homeOffset ?: title.offsetMs,
                        title.guid,
                        row.downloadedAtMs,
                    )
                SavedPlayback(
                    row = row,
                    original =
                        Original.Download(
                            ready.file.toFile(),
                            row.trackRoles(),
                            ready.subtitles(),
                            stereoHint = row.stereoHint(),
                            originalLanguage = row.originalLanguage(),
                            hasAudio = row.hasAudio(),
                        ),
                    title = title,
                    startMs = if (homeOffset == null || position in 1 until title.durationMs) position else 0L,
                    chapters = ready.chapters(),
                    markers = metadata.markers,
                )
            }
        loading = false
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val playback = saved
        when {
            loading -> {
                Loading()
            }

            playback == null -> {
                PlayerButton(ButtonAction("Download unavailable · Go back", onExit))
            }

            else -> {
                val row = playback.row
                var nextId by remember(row) { mutableStateOf<Int?>(null) }
                PlayerRoute(
                    playback.original,
                    playback.title,
                    playback.startMs,
                    row.part.serverId,
                    server?.takeIf {
                        it.storageId ==
                            row.part.serverId
                    },
                    row.part.titleAndPart.second,
                    onExit,
                    output = output,
                    downloadBytes = row.size,
                    savedChapters = playback.chapters,
                    pip = pip,
                    screenOff = screenOff,
                    remote = remote,
                    markers = playback.markers,
                    cues = cues,
                    loadNext =
                        onNext?.let {
                            {
                                withContext(Dispatchers.IO) {
                                    downloads.all.first().nextEpisode(row) { it.startMs(context) }?.let { next ->
                                        nextId = next.id
                                        next.asNext(context)
                                    }
                                }
                            }
                        },
                    onNext = { nextId?.let { onNext?.invoke(it) } },
                )
            }
        }
    }
}

data class PlayerStart(
    val partId: String,
    val startMs: Long,
    val rendition: String? = null,
    val guid: String? = null,
    /** Opens paused on the subtitle search. Playback starts with the subtitles the viewer picks. */
    val findSubtitles: Boolean = false,
)

private data class Source(
    val title: Title,
    val original: Original,
    val start: PlayerStart,
    val streamPart: MediaPart? = null,
    val downloadBytes: Long? = null,
    val details: TitleDetails? = null,
    /** The server's record of the file that plays, also when a download supplies it. */
    val played: MediaPart? = streamPart,
)

/** Without an explicit [start], resolve the current bookmark and version together from Plex. */
@Composable
fun OpenPlayer(
    server: PlexServer?,
    titleId: String,
    start: PlayerStart?,
    downloads: Downloads,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    output: PlaybackOutput = PlaybackOutput(),
    onOtherVersion: () -> Unit = {},
    quality: PlaybackQuality = PlaybackQuality(),
    /** Hands over the next episode with the details already read for it, so its launch needn't read them again. */
    onNext: ((titleId: String, partId: String, startMs: Long, resolved: TitleDetails?) -> Unit)? = null,
    queue: PlayerQueue? = null,
    pip: PlayerPictureInPicture? = null,
    screenOff: ScreenOffPlayback? = null,
    remote: PlaybackRemote? = null,
    cues: PlaybackCues = PlaybackCues(),
    /**
     * Details the screen that started this launch already read for [titleId]. Used only while they still list
     * the selected part, so a changed version is read again.
     */
    resolved: TitleDetails? = null,
    home: HomeResume? = null,
    onNextDownload: ((Int) -> Unit)? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
    conversion: ConversionControls? = null,
    /** Takes the trailers to play first, then the film itself, when the film starts from the beginning. */
    onTrailers: ((List<Title>) -> Unit)? = null,
) {
    var offline by remember(server, home) { mutableStateOf(false) }
    if (server == null || offline) {
        key(downloads, home) {
            OpenSaved(
                downloads,
                null,
                onExit,
                output,
                pip,
                screenOff,
                remote,
                cues,
                onNextDownload,
                home?.offsetMs,
                modifier,
            ) {
                home?.takeIf { it.titleId == titleId && start == null }?.local(downloads, quality)
            }
        }
        return
    }
    val partId = start?.partId
    var source by remember(server, titleId, start) { mutableStateOf<Source?>(null) }
    var chapters by remember(server, titleId, partId) { mutableStateOf(emptyList<Chapter>()) }
    var markers by remember(server, titleId, partId) { mutableStateOf(emptyList<Marker>()) }
    var savedChapters by remember(server, titleId, partId) { mutableStateOf(emptyList<SavedChapter>()) }
    var facts by remember(server, titleId, partId) { mutableStateOf(emptyList<String>()) }
    var otherVersions by remember(server, titleId, partId) { mutableStateOf(false) }
    var previews by remember(server, titleId, partId) { mutableStateOf(false) }
    var failed by remember(server, titleId, partId) { mutableStateOf(false) }
    val chooseVersion by rememberUpdatedState(onOtherVersion)
    val playTrailers by rememberUpdatedState(onTrailers)
    var nextDetails by remember(server, titleId, start) { mutableStateOf<TitleDetails?>(null) }
    val context = LocalContext.current.applicationContext
    LaunchedEffect(server, titleId, start) {
        try {
            val resume: TitleDetails?
            val owner: String
            val selection: PlayerStart
            if (start == null) {
                resume =
                    try {
                        withContext(Dispatchers.IO) { server.resolveTitle(titleId, home?.guid) }
                    } catch (error: IOException) {
                        if (home?.storageId != server.storageId || !error.allowsOfflineResume()) throw error
                        offline = true
                        return@LaunchedEffect
                    }
                val part = quality.preferred(resume) ?: return@LaunchedEffect chooseVersion()
                owner = part.titleId ?: titleId
                val cut = resume.cut(owner)
                val title = cut.title
                val pending =
                    withContext(Dispatchers.IO) {
                        PlaybackProgress(context, server.storageId).unsentPlace(cut, resume.owner(part))
                    }
                val offset =
                    pending
                        ?: if (title.id != titleId && title.lastViewedAtMs == null && title.offsetMs == 0L &&
                            !title.watched
                        ) {
                            home?.offsetMs ?: 0L
                        } else {
                            title.offsetMs
                        }
                selection = PlayerStart(part.id, offset.takeIf { it in 1 until title.durationMs } ?: 0L)
            } else {
                resume = null
                owner = titleId
                selection = start
            }
            val found =
                withContext(Dispatchers.IO) {
                    val selectedId = selection.partId
                    val known =
                        (resume ?: resolved)?.versions?.firstNotNullOfOrNull { version ->
                            version.parts.singleOrNull()?.takeIf { it.id == selectedId }
                        }
                    val saved =
                        known?.let {
                            downloads.savedOriginal(
                                server.storageId,
                                owner,
                                it,
                                (resume ?: resolved)?.owner(it)?.guid,
                            )
                        }
                    val tag = "PlayerFocus"
                    if (Log.isLoggable(tag, Log.DEBUG)) {
                        val digest = MessageDigest.getInstance("SHA-256")
                        val part = digest.digest("${server.identifier}:$owner:$selectedId".toByteArray()).toHexString()
                        Log.d(tag, "fixture ${if (saved == null) "stream" else "download"} $part")
                    }
                    if (saved != null) {
                        val ready = saved.state as DownloadState.Ready
                        savedChapters = ready.chapters()
                        markers = saved.offlineTitle().markers
                        val original =
                            Original.Download(
                                ready.file.toFile(),
                                saved.trackRoles(),
                                ready.subtitles(),
                                known.fileVideo,
                                saved.stereoHint(),
                                saved.originalLanguage(),
                                known.hasAudio,
                            )
                        val details = requireNotNull(resume ?: resolved)
                        otherVersions = details.hasOtherVersion(selectedId)
                        facts = details.facts(known)
                        Source(details.owner(known), original, selection, downloadBytes = saved.size, played = known)
                    } else {
                        val reused =
                            resolved?.takeIf { known ->
                                known.versions.any { version -> version.parts.any { it.id == selectedId } }
                            }
                        Log.d("PlayerPerf", if (reused != null) "details-reused" else "details-fetched")
                        if (resume == null && Log.isLoggable("PlayerMonitor", Log.DEBUG)) {
                            Log.d("PlayerMonitor", if (reused == null) "handoff-miss" else "handoff-hit")
                        }
                        val details = resume ?: reused ?: server.resolveTitle(titleId, selection.guid)
                        otherVersions = details.hasOtherVersion(selectedId)
                        val version =
                            details.versions.singleOrNull { it.parts.singleOrNull()?.id == selectedId }
                                ?: details.versions.singleOrNull { candidate ->
                                    val file = candidate.parts.singleOrNull()
                                    file?.titleId == details.title.id && selection.rendition != null &&
                                        file.rendition == selection.rendition
                                }
                                ?: error("No playable original")
                        val part = version.parts.single()
                        chapters = version.chapters
                        markers = version.markers
                        previews = part.previews
                        facts = details.facts(part)
                        Source(
                            details.owner(part),
                            server.stream(part),
                            selection.copy(partId = part.id),
                            part,
                            details = details,
                        )
                    }
                }
            val fromStart = found.start.startMs == 0L && !found.start.findSubtitles
            val film = found.title.takeIf { fromStart && it.kind is TitleKind.Movie }
            val count = if (playTrailers == null) 0 else cues.trailers.count
            val trailers = if (film == null || count == 0) emptyList() else server.trailers(film, count)
            if (trailers.isEmpty()) source = found else playTrailers?.invoke(trailers + listOfNotNull(film))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val selected = source
        when {
            selected != null -> {
                PlayerRoute(
                    selected.original,
                    selected.title,
                    selected.start.startMs,
                    server.storageId,
                    server,
                    selected.start.partId,
                    onExit,
                    streamPart = selected.streamPart,
                    streamDetails = selected.details,
                    conversion = conversion.takeIf { selected.original is Original.Stream },
                    cast = cast,
                    downloadBytes = selected.downloadBytes,
                    output = output,
                    queue = queue,
                    pip = pip,
                    screenOff = screenOff,
                    remote = remote,
                    findSubtitles = selected.start.findSubtitles,
                    onOtherVersion = onOtherVersion.takeIf { otherVersions },
                    chapters = chapters,
                    facts = facts,
                    previews = previews,
                    savedChapters = savedChapters,
                    markers = markers,
                    cues = cues,
                    loadNext =
                        onNext?.takeIf { selected.title.kind is TitleKind.Episode }?.let {
                            {
                                withContext(Dispatchers.IO) {
                                    val journal = PlaybackProgress(context, server.storageId)
                                    server.upNext(journal, selected.title, selected.played, quality)?.let {
                                        val (details, part, startMs) = it
                                        nextDetails = details
                                        NextEpisode(details.title, part.titleId ?: details.title.id, part.id, startMs)
                                    }
                                }
                            }
                        },
                    onNext = { next ->
                        onNext?.invoke(
                            next.titleId,
                            next.partId,
                            next.startMs,
                            nextDetails,
                        )
                    },
                )
            }

            failed -> {
                PlayerButton(ButtonAction("Original unavailable · Go back", onExit))
            }

            else -> {
                Loading()
            }
        }
    }
}

/** The film matters more than its trailers, so a server that is slow to pick them plays none. */
private suspend fun PlexServer.trailers(
    film: Title,
    count: Int,
): List<Title> =
    try {
        withTimeoutOrNull(5.seconds) { runInterruptible(Dispatchers.IO) { trailersBefore(film.id, count) } }.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Player", "Couldn't find trailers", e)
        emptyList()
    }

/**
 * Plays extra [extraId] from its start. Like Plex and Infuse, it keeps no place here or on Plex.
 * As a trailer before a film, it can be skipped and gives way to what is left in [trailers].
 */
@Composable
fun OpenExtra(
    server: PlexServer,
    extraId: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    output: PlaybackOutput = PlaybackOutput(),
    remote: PlaybackRemote? = null,
    pip: PlayerPictureInPicture? = null,
    screenOff: ScreenOffPlayback? = null,
    cues: PlaybackCues = PlaybackCues(),
    trailers: PlayerQueue? = null,
) = PlayExtra(server.identifier, extraId, onExit, output, pip, screenOff, cues, modifier, remote, trailers, server) {
    val extra = server.extraStream(extraId)
    extra.title to Original.Stream(extra.url, extra.calls)
}

/** The same for Jellyfin. The server hears nothing about it, so the extra never joins Continue Watching. */
@Composable
fun OpenExtra(
    server: Jellyfin,
    extraId: String,
    onExit: () -> Unit,
    output: PlaybackOutput,
    pip: PlayerPictureInPicture?,
    screenOff: ScreenOffPlayback,
    cues: PlaybackCues,
) = PlayExtra(server.storageId, extraId, onExit, output, pip, screenOff, cues) {
    val details = server.details(extraId)
    details.title to server.open(requireNotNull(details.onlyPart), 0).stream()
}

@Composable
private fun PlayExtra(
    serverId: String,
    extraId: String,
    onExit: () -> Unit,
    output: PlaybackOutput,
    pip: PlayerPictureInPicture?,
    screenOff: ScreenOffPlayback?,
    cues: PlaybackCues,
    modifier: Modifier = Modifier,
    remote: PlaybackRemote? = null,
    trailers: PlayerQueue? = null,
    server: PlexServer? = null,
    load: () -> Pair<Title, Original.Stream>,
) {
    var stream by remember(serverId, extraId) { mutableStateOf<Pair<Title, Original.Stream>?>(null) }
    var failed by remember(serverId, extraId) { mutableStateOf(false) }
    val read by rememberUpdatedState(load)
    LaunchedEffect(serverId, extraId) {
        try {
            stream = withContext(Dispatchers.IO) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Player", "Couldn't open the extra", e)
            if (trailers != null) trailers.play(null) else failed = true
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val selected = stream
        when {
            selected != null -> {
                val (title, original) = selected
                PlayerRoute(
                    original,
                    title,
                    0,
                    serverId,
                    server,
                    extraId,
                    onExit,
                    output = output,
                    keepsPlace = false,
                    remote = remote,
                    pip = pip,
                    screenOff = screenOff,
                    cues = cues,
                    queue = trailers,
                    markers =
                        if (trailers == null) {
                            emptyList()
                        } else {
                            listOf(Marker.Trailer(title.durationMs.coerceAtLeast(1)))
                        },
                )
            }

            failed -> {
                PlayerButton(ButtonAction("Extra unavailable · Go back", onExit))
            }

            else -> {
                Loading()
            }
        }
    }
}
