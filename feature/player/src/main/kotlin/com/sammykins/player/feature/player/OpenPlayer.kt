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
import com.sammykins.player.core.downloads.matchesSource
import com.sammykins.player.core.downloads.nextEpisode
import com.sammykins.player.core.downloads.offlineTitle
import com.sammykins.player.core.downloads.originalLanguage
import com.sammykins.player.core.downloads.stereoHint
import com.sammykins.player.core.downloads.subtitles
import com.sammykins.player.core.downloads.titleAndPart
import com.sammykins.player.core.downloads.trackRoles
import com.sammykins.player.model.Chapter
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.playback.CastRelay
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.RemoteProgress
import com.sammykins.player.plex.ConversionRefused
import com.sammykins.player.plex.ExtraStream
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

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

internal fun PlexServer.stream(part: MediaPart) =
    Original.Stream(partUrl(part), calls, part.roles, subtitles(part), part.fileVideo, part.originalLanguage)

internal val Resolution?.label get() =
    when (this) {
        Resolution.UHD -> "4K"
        Resolution.FULL_HD -> "1080p"
        Resolution.HD -> "720p"
        Resolution.SD -> "SD"
        else -> null
    }

internal fun PlexServer.castQualities(
    details: TitleDetails,
    original: MediaPart,
): List<CastQuality> =
    castQualities(details, original) { file, container, quality, receiver ->
        if (quality == null) {
            CastStream(CastRelay(receiver, partUrl(file), calls, container))
        } else {
            val conversion =
                try {
                    castConversion(file, quality)
                } catch (e: ConversionRefused) {
                    throw UnsupportedOperationException(e)
                }
            CastStream(CastRelay.hls(receiver, calls, conversion.playlist, conversion.segments, conversion))
        }
    }

internal fun castQualities(
    details: TitleDetails,
    original: MediaPart,
    open: (MediaPart, String?, DownloadQuality?, Inet4Address) -> CastStream,
): List<CastQuality> =
    buildList {
        val versions = details.versions.sortedByDescending { it.parts.singleOrNull()?.id == original.id }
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
            val sameEdition =
                file.edition
                    .orEmpty()
                    .trim()
                    .equals(original.edition.orEmpty().trim(), true)
            if (!current && (!sameEdition || format == CastQuality.Format.Unsupported)) continue
            val track = file.tracks.filterIsInstance<Track.Video>().singleOrNull()
            val video = track?.format
            val resolution = video?.resolution.label
            val range =
                when (video?.range) {
                    DynamicRange.Hdr10 -> "HDR10"
                    DynamicRange.Hlg -> "HLG"
                    is DynamicRange.DolbyVision -> "Dolby Vision"
                    DynamicRange.Sdr -> "SDR"
                    else -> null
                }
            val label = if (current) "Original" else resolution ?: "Other version"
            val info =
                listOfNotNull(
                    resolution.takeIf { current },
                    track?.codec?.uppercase(),
                    range,
                    file.bitrateKbps?.let { "$it kbps" },
                    "Compatibility unknown".takeIf { video?.resolution == Resolution.UHD },
                ).joinToString(" · ")
            if (format == CastQuality.Format.Unsupported) {
                val container = version.container?.uppercase() ?: "Unknown format"
                add(CastQuality(label, "$container · Needs conversion", format, null))
            } else {
                add(
                    CastQuality(label, info, format) { receiver ->
                        open(file, version.container, null, receiver)
                    },
                )
            }
        }
        if (original.titleId == null) return@buildList
        val small = original.fileVideo?.resolution in listOf(Resolution.HD, Resolution.SD)
        for (quality in listOf(DownloadQuality.FullHD, DownloadQuality.HD)) {
            if (quality == DownloadQuality.FullHD && small) continue
            add(
                CastQuality(
                    "Up to ${quality.label}",
                    "Convert · ${quality.kbps / 1000} Mbps",
                    CastQuality.Format.Conversion,
                ) { receiver ->
                    open(original, null, quality, receiver)
                },
            )
        }
    }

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
    val start =
        PlaybackProgress(
            context,
            part.serverId,
        ).resumePosition(title.id, title.offsetMs, title.guid, downloadedAtMs)
    return NextEpisode(title, title.id, part.titleAndPart.second, start.coerceIn(0, title.durationMs.coerceAtLeast(0)))
}

/** The info shelf's line: year, rating, and the file's resolution, HDR type with its Dolby Vision profile, and audio. */
internal fun TitleDetails.facts(part: MediaPart): List<String> {
    val video =
        part.tracks
            .filterIsInstance<Track.Video>()
            .firstOrNull()
            ?.format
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
    remote: PlaybackRemote? = null,
    cues: PlaybackCues = PlaybackCues(),
    /**
     * Opens the saved episode after this one, by download ID. Only a ready download is offered, and
     * a missing episode in between ends playback, so a series never skips ahead.
     */
    onNext: ((Int) -> Unit)? = null,
) {
    key(downloads, id) {
        OpenSaved(downloads, server, onExit, output, pip, remote, cues, onNext, null, modifier) { downloads.get(id) }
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
                    remote = remote,
                    markers = playback.markers,
                    cues = cues,
                    loadNext =
                        onNext?.let {
                            {
                                withContext(Dispatchers.IO) {
                                    downloads.all.first().nextEpisode(row)?.let { next ->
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
)

private data class Source(
    val title: Title,
    val original: Original,
    val start: PlayerStart,
    val streamPart: MediaPart? = null,
    val downloadBytes: Long? = null,
    val qualities: List<CastQuality> = emptyList(),
    val details: TitleDetails? = null,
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
    /** The title played to its end with no next episode to hand over to. Back still calls [onExit]. */
    onEnd: () -> Unit = onExit,
    pip: PlayerPictureInPicture? = null,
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
) {
    var offline by remember(server, home) { mutableStateOf(false) }
    if (server == null || offline) {
        key(downloads, home) {
            OpenSaved(downloads, null, onExit, output, pip, remote, cues, onNextDownload, home?.offsetMs, modifier) {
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
                val part = quality.preferred(resume.versions) ?: return@LaunchedEffect chooseVersion()
                owner = part.titleId ?: titleId
                val title = resume.title
                val pending =
                    withContext(Dispatchers.IO) {
                        PlaybackProgress(context, server.storageId).pendingPosition(
                            owner,
                            RemoteProgress(title.offsetMs, title.lastViewedAtMs, resume.owner(part).guid),
                        )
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
            source =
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
                            )
                        val title = requireNotNull(resume ?: resolved).owner(known)
                        Source(title, original, selection, downloadBytes = saved.size)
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
                        otherVersions =
                            details.versions.any { candidate ->
                                candidate.parts.singleOrNull()?.let { it.id != selectedId } == true
                            }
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
                            qualities = if (cast != null) server.castQualities(details, part) else emptyList(),
                            details = details,
                        )
                    }
                }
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
                    cast = cast,
                    qualities = selected.qualities,
                    downloadBytes = selected.downloadBytes,
                    output = output,
                    onEnd = onEnd,
                    pip = pip,
                    remote = remote,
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
                                    server.nextEpisode(selected.title.id)?.let { episode ->
                                        val details = server.details(episode.id).also { nextDetails = it }
                                        val title = details.title
                                        quality.preferred(details.versions)?.let { part ->
                                            NextEpisode(
                                                title,
                                                part.titleId ?: title.id,
                                                part.id,
                                                title.offsetMs.coerceIn(0, title.durationMs.coerceAtLeast(0)),
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    onNext = { next ->
                        onNext?.invoke(
                            next.titleId,
                            next.partId,
                            next.startMs,
                            nextDetails?.takeIf {
                                it.title.id ==
                                    next.title.id
                            },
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

/** Plays extra [extraId] from its start. Like Plex and Infuse, it keeps no place here or on Plex. */
@Composable
fun OpenExtra(
    server: PlexServer,
    extraId: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    output: PlaybackOutput = PlaybackOutput(),
    remote: PlaybackRemote? = null,
    pip: PlayerPictureInPicture? = null,
) {
    var stream by remember(server, extraId) { mutableStateOf<ExtraStream?>(null) }
    var failed by remember(server, extraId) { mutableStateOf(false) }
    LaunchedEffect(server, extraId) {
        try {
            stream = withContext(Dispatchers.IO) { server.extraStream(extraId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Player", "Couldn't open the extra", e)
            failed = true
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val selected = stream
        when {
            selected != null -> {
                PlayerRoute(
                    Original.Stream(selected.url, selected.calls),
                    selected.title,
                    0,
                    server.identifier,
                    server,
                    extraId,
                    onExit,
                    output = output,
                    keepsPlace = false,
                    remote = remote,
                    pip = pip,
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
