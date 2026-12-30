package com.sammykins.player.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.SavedChapter
import com.sammykins.player.core.downloads.chapters
import com.sammykins.player.core.downloads.stereoHint
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.jellyfin.SyncPlayItem
import com.sammykins.player.jellyfin.SyncPlayState
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.RemoteProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface SourceState {
    data object Loading : SourceState

    data object Failed : SourceState

    class Ready(
        val details: TitleDetails,
        val session: JellyfinPlayback,
        val startMs: Long,
        val original: Original,
        val laterParts: List<Title>,
        val savedChapters: List<SavedChapter>,
    ) : SourceState
}

private class JellyfinSource(
    val resolve: suspend () -> SourceState.Ready,
) : ViewModel() {
    var state by mutableStateOf<SourceState>(SourceState.Loading)

    init {
        load()
    }

    fun load() {
        state = SourceState.Loading
        viewModelScope.launch {
            state = withContext(Dispatchers.IO) { runCatching { resolve() }.getOrDefault(SourceState.Failed) }
        }
    }
}

internal fun JellyfinPlayback.stream() =
    Original.Stream(
        url,
        calls,
        part.roles,
        subtitles,
        part.fileVideo,
        part.originalLanguage,
        hasAudio = part.hasAudio,
    )

@Composable
fun JellyfinPlayer(
    server: Jellyfin,
    id: String,
    partId: String?,
    offset: Long,
    quality: PlaybackQuality,
    output: PlaybackOutput,
    cues: PlaybackCues,
    downloads: Downloads,
    onNext: (NextEpisode) -> Unit,
    conversion: ConversionControls,
    screenOff: ScreenOffPlayback,
    modifier: Modifier = Modifier,
    pip: PlayerPictureInPicture? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
    onOtherVersion: (() -> Unit)? = null,
    queue: PlayerQueue? = null,
    /** What is left of a split film, or null when its first file is opening. */
    laterParts: List<Title>? = null,
    findSubtitles: Boolean = false,
    syncPlay: SyncPlayModel? = null,
    groupEntryId: String? = null,
    onPart: (Title, startMs: Long, rest: List<Title>) -> Unit = { _, _, _ -> },
    exit: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val groupItem = groupEntryId?.let { SyncPlayItem(id, it) }

    fun resumePosition(title: Title): Long {
        val remote = RemoteProgress(title.offsetMs, title.lastViewedAtMs, title.guid)
        val pending = PlaybackProgress(app, server.storageId).pendingPosition(title.id, remote)
        return (pending ?: title.offsetMs).takeIf { it in 1 until title.durationMs } ?: 0L
    }

    val model =
        viewModel {
            JellyfinSource {
                val (details, downloadable) = server.detailsWithDownloads(id)
                val part =
                    if (partId == null) {
                        quality.preferred(details)
                    } else {
                        details.versions.mapNotNull { it.parts.singleOrNull() }.find { it.id == partId }
                    }
                val owner = details.owner(requireNotNull(part))
                val start =
                    if (groupItem != null) {
                        offset
                    } else if (partId != null &&
                        offset == 0L
                    ) {
                        0L
                    } else {
                        resumePosition(details.cut(owner.id).title.copy(id = owner.id, guid = owner.guid))
                    }
                val session = server.open(part, start)
                val current = session.part
                val video = current.fileVideo
                val saved =
                    if (part in downloadable && current.key == part.key && current.size == part.size) {
                        downloads.savedOriginal(server.storageId, owner.id, current, owner.guid)
                    } else {
                        null
                    }
                val ready = saved?.state as? DownloadState.Ready
                val original =
                    if (ready != null && saved != null) {
                        Original.Download(
                            ready.file.toFile(),
                            current.roles,
                            session.subtitles,
                            video,
                            saved.stereoHint(),
                            current.originalLanguage,
                            current.hasAudio,
                        )
                    } else {
                        session.stream()
                    }
                val parts =
                    laterParts ?: if (groupItem == null && details.split) server.laterParts(owner.id) else emptyList()
                val chapters = ready?.chapters().orEmpty()
                SourceState.Ready(details.copy(title = owner), session, start, original, parts, chapters)
            }
        }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (val state = model.state) {
            SourceState.Loading -> {
                Loading()
            }

            SourceState.Failed -> {
                Column {
                    PlayerText("Couldn’t play this original from Jellyfin.")
                    PlayerButton(ButtonAction("Retry", model::load))
                    if (onOtherVersion != null) PlayerButton(ButtonAction("Details", onOtherVersion))
                    PlayerButton(ButtonAction("Back", exit))
                }
            }

            is SourceState.Ready -> {
                val source = state.session
                val part = source.part
                val version = state.details.versions.first { it.parts.singleOrNull()?.id == part.id }
                val parts = state.laterParts
                val groupQueue =
                    if (syncPlay != null && groupItem != null) {
                        val group by syncPlay.state.collectAsState()
                        val entries = (group as? SyncPlayState.InGroup)?.queue.orEmpty()
                        val remaining =
                            entries.drop(
                                entries.indexOf(groupItem).let {
                                    if (it <
                                        0
                                    ) {
                                        entries.size
                                    } else {
                                        it + 1
                                    }
                                },
                            )
                        val rows by produceState(emptyList<Title>(), remaining) {
                            value =
                                withContext(Dispatchers.IO) {
                                    val titles =
                                        remaining.map { it.itemId }.distinct().associateWith { id ->
                                            try {
                                                server.progressTitle(id)
                                            } catch (_: java.io.IOException) {
                                                null
                                            }
                                        }
                                    remaining.mapNotNull { entry -> titles[entry.itemId]?.copy(id = entry.entryId) }
                                }
                        }
                        PlayerQueue(rows.filter { row -> remaining.any { it.entryId == row.id } }) { title ->
                            if (title == null) {
                                syncPlay.next(groupItem)
                            } else {
                                remaining.find { it.entryId == title.id }?.let(syncPlay::select)
                            }
                        }
                    } else {
                        null
                    }
                val following =
                    if (groupQueue != null) {
                        groupQueue
                    } else if (parts.isEmpty()) {
                        queue
                    } else {
                        PlayerQueue(parts + queue?.next.orEmpty()) { picked ->
                            val next = picked ?: parts.first()
                            if (next in parts) {
                                // Playing on starts the next file from its beginning. Picking one resumes it.
                                val start = if (picked == null) 0 else next.offsetMs
                                onPart(next, start, parts.drop(parts.indexOf(next) + 1))
                            } else {
                                queue?.play?.invoke(picked)
                            }
                        }
                    }
                PlayerRoute(
                    state.original,
                    state.details.title,
                    state.startMs,
                    server.storageId,
                    null,
                    part.id,
                    exit,
                    queue = following,
                    output = output,
                    pip = pip,
                    screenOff = screenOff.takeIf { groupItem == null },
                    chapters = version.chapters,
                    savedChapters = state.savedChapters,
                    facts = state.details.facts(part),
                    cues = cues,
                    loadNext =
                        if (following == null && state.details.title.kind is TitleKind.Episode) {
                            {
                                withContext(Dispatchers.IO) {
                                    val episode = server.nextEpisode(state.details.title) ?: return@withContext null
                                    val details = server.details(episode.id)
                                    val next = quality.preferred(details.versions) ?: return@withContext null
                                    NextEpisode(details.title, episode.id, next.id, resumePosition(details.title))
                                }
                            }
                        } else {
                            null
                        },
                    onNext = onNext,
                    keepsPlace = false,
                    streamPart = part.takeIf { state.original is Original.Stream },
                    streamDetails = state.details.takeIf { state.original is Original.Stream },
                    conversion = conversion.takeIf { state.original is Original.Stream && groupItem == null },
                    onOtherVersion = onOtherVersion.takeIf { state.details.versions.size > 1 && groupItem == null },
                    jellyfin = source,
                    cast = cast,
                    findSubtitles = findSubtitles,
                    syncPlay = syncPlay,
                    groupItem = groupItem,
                )
            }
        }
    }
}
