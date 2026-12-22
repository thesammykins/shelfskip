package com.sammykins.player.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import com.sammykins.player.core.downloads.stereoHint
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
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
    onQueueEnd: (() -> Unit)? = null,
    exit: () -> Unit,
) {
    val app = LocalContext.current.applicationContext

    fun resumePosition(title: Title): Long {
        val remote = RemoteProgress(title.offsetMs, title.lastViewedAtMs, title.guid)
        val pending = PlaybackProgress(app, server.storageId).pendingPosition(title.id, remote)
        return (pending ?: title.offsetMs).takeIf { it in 1 until title.durationMs } ?: 0L
    }

    val model =
        viewModel {
            JellyfinSource {
                val (details, downloadable) = server.detailsWithDownload(id)
                val title = details.title
                val part =
                    if (partId == null) {
                        quality.preferred(details.versions)
                    } else {
                        details.versions.mapNotNull { it.parts.singleOrNull() }.find { it.id == partId }
                    }
                val owner = details.owner(requireNotNull(part))
                val start =
                    if (partId != null &&
                        offset == 0L
                    ) {
                        0L
                    } else {
                        resumePosition(title.copy(id = owner.id, guid = owner.guid))
                    }
                val session = server.open(part, start)
                val current = session.part
                val video =
                    current.tracks
                        .filterIsInstance<Track.Video>()
                        .singleOrNull()
                        ?.format
                val saved =
                    if (downloadable == part && current.key == part.key && current.size == part.size) {
                        downloads.savedOriginal(server.storageId, id, current, title.guid)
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
                        Original.Stream(
                            session.url,
                            session.calls,
                            current.roles,
                            session.subtitles,
                            video,
                            current.originalLanguage,
                            hasAudio = current.hasAudio,
                        )
                    }
                SourceState.Ready(details.copy(title = owner), session, start, original)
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
                PlayerRoute(
                    state.original,
                    state.details.title,
                    state.startMs,
                    server.storageId,
                    null,
                    part.id,
                    exit,
                    onEnd = onQueueEnd ?: exit,
                    output = output,
                    pip = pip,
                    screenOff = screenOff,
                    chapters = version.chapters,
                    facts = state.details.facts(part),
                    cues = cues,
                    loadNext =
                        if (onQueueEnd == null && state.details.title.kind is TitleKind.Episode) {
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
                    conversion = conversion.takeIf { state.original is Original.Stream },
                    onOtherVersion = onOtherVersion.takeIf { state.details.versions.size > 1 },
                    jellyfin = source,
                    cast = cast,
                )
            }
        }
    }
}
