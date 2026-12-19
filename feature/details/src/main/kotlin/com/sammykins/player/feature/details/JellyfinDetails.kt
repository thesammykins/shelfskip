package com.sammykins.player.feature.details

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.playback.screenOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class JellyfinDetailsModel : ViewModel() {
    var state by mutableStateOf<DetailsState>(DetailsState.Loading)
    private var groups = emptyList<List<Title>>()
    var returnTo: String? = null

    fun select(index: Int) {
        returnTo = null
        state = (state as DetailsState.Ready).copy(season = index, episodes = groups[index])
    }

    suspend fun load(
        server: Jellyfin,
        id: String,
    ) {
        val result =
            withContext(Dispatchers.IO) {
                runCatching {
                    val details = server.details(id)
                    val episodes = if (details.title.kind is TitleKind.Show) server.episodes(id) else emptyList()
                    details to episodes
                }.getOrNull()
            }
        if (result == null) {
            state = DetailsState.Failed
            return
        }
        val (details, episodes) = result
        val grouped = episodes.groupBy { (it.kind as TitleKind.Episode).season ?: 0 }
        groups = grouped.values.toList()
        val seasons =
            grouped.keys.map { number ->
                Title(
                    "$id:$number",
                    if (number == 0) "Specials" else "Season $number",
                    0,
                    0,
                    TitleKind.Season(details.title.name, number, id),
                )
            }
        val regular = episodes.filter { (it.kind as TitleKind.Episode).season != 0 }.ifEmpty { episodes }
        val next =
            regular.firstOrNull { it.offsetMs > 0 } ?: regular.firstOrNull { !it.watched } ?: regular.firstOrNull()
        val previous = (state as? DetailsState.Ready)?.season
        val selected = previous?.takeIf { it in groups.indices } ?: groups.indexOfFirst { next in it }.coerceAtLeast(0)
        state = DetailsState.Ready(details, seasons, selected, groups.getOrNull(selected).orEmpty(), next)
    }
}

@Composable
fun JellyfinDetails(
    server: Jellyfin,
    id: String,
    quality: PlaybackQuality,
    open: (String) -> Unit,
    play: (String, String?, Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = viewModel { JellyfinDetailsModel() }
    var retry by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val reload = { retry = !retry }
    LaunchedEffect(retry) { model.load(server, id) }
    androidx.compose.foundation.layout.Box(modifier) {
        DetailsScreen(
            model.state,
            reload,
            quality,
            DownloadQuality.Original,
            { _, _ -> null },
            { _, _, _ -> },
            { title, part, offset -> play(title.id, part.id, offset) },
            { part ->
                part.tracks
                    .filterIsInstance<Track.Video>()
                    .firstOrNull()
                    ?.let { context.screenOutput(it.format) }
                    .orEmpty()
            },
            info,
            { info = it },
            Episodes(
                select = model::select,
                open = {
                    model.returnTo = it.id
                    open(it.id)
                },
                play = {
                    model.returnTo = it.id
                    play(it.id, null, it.offsetMs)
                },
                still = { title -> title.still?.let { server.artworkUrl(it, 480, 270).toString() } },
                returnTo = model.returnTo,
                mark = null,
                save = null,
                openShow = open,
            ),
            refresh = ButtonAction("Refresh title", reload, PlayerIcons.Refresh, iconOnly = true),
            onMark = null,
            allowDownload = false,
        ) { title ->
            (title.backdrop ?: title.still ?: title.poster)?.let {
                AsyncImage(
                    server.artworkUrl(it, 1920, 1080).toString(),
                    null,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
    }
}
