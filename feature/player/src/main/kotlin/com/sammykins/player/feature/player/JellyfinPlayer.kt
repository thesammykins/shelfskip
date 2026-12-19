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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.jellyfin.open
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.Track
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.PlaybackOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface SourceState {
    data object Loading : SourceState

    data object Failed : SourceState

    class Ready(
        val details: TitleDetails,
        val session: JellyfinPlayback,
    ) : SourceState
}

private class JellyfinSource(
    val resolve: () -> SourceState.Ready,
) : ViewModel() {
    var state by mutableStateOf<SourceState>(SourceState.Loading)

    init {
        load()
    }

    fun load() {
        state = SourceState.Loading
        viewModelScope.launch {
            state = withContext(Dispatchers.IO) { runCatching(resolve).getOrDefault(SourceState.Failed) }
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
    modifier: Modifier = Modifier,
    exit: () -> Unit,
) {
    val model =
        viewModel {
            JellyfinSource {
                val details = server.details(id)
                val part =
                    if (partId == null) {
                        quality.preferred(details.versions)
                    } else {
                        details.versions.mapNotNull { it.parts.singleOrNull() }.find { it.id == partId }
                    }
                SourceState.Ready(details, server.open(requireNotNull(part), offset))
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
                    PlayerButton(ButtonAction("Back", exit))
                }
            }

            is SourceState.Ready -> {
                val source = state.session
                val part = source.part
                val video =
                    part.tracks
                        .filterIsInstance<Track.Video>()
                        .singleOrNull()
                        ?.format
                val version = state.details.versions.first { it.parts.singleOrNull()?.id == part.id }
                PlayerRoute(
                    Original.Stream(
                        source.url,
                        source.calls,
                        part.roles,
                        source.subtitles,
                        video,
                        part.originalLanguage,
                    ),
                    state.details.title,
                    offset,
                    server.storageId,
                    null,
                    part.id,
                    exit,
                    output = output,
                    chapters = version.chapters,
                    facts = state.details.facts(part),
                    cues = cues,
                    keepsPlace = false,
                    streamPart = part,
                    jellyfin = source,
                )
            }
        }
    }
}
