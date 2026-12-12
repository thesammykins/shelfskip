package com.sammykins.player.feature.person

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Credit
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface PersonState {
    data object Loading : PersonState

    data object Failed : PersonState

    data class Ready(
        val titles: List<Title>,
    ) : PersonState
}

private class PersonModel(
    private val lookup: suspend () -> List<Title>,
) : ViewModel() {
    var state by mutableStateOf<PersonState>(PersonState.Loading)
        private set
    var returnTo: String? = null

    init {
        load()
    }

    fun load() {
        state = PersonState.Loading
        viewModelScope.launch {
            state =
                try {
                    PersonState.Ready(lookup())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PersonState.Failed
                }
        }
    }
}

@Composable
fun PersonRoute(
    server: PlexServer,
    name: String,
    job: Credit.Job,
    id: Long?,
    onOpenTitle: (String) -> Unit,
) {
    val model = viewModel { PersonModel { server.filmography(job, id, name) } }
    PersonScreen(name, job, model.state, model.returnTo, model::load, { server.artworkUrl(it, 240, 360).toString() }) {
        model.returnTo = it
        onOpenTitle(it)
    }
}

@Composable
private fun PersonScreen(
    name: String,
    job: Credit.Job,
    state: PersonState,
    restore: String?,
    retry: () -> Unit,
    poster: (Artwork) -> String?,
    open: (String) -> Unit,
) {
    PlayerBackground {
        Column(Modifier.fillMaxSize().catalogInsets()) {
            PlayerText(name, Modifier.padding(horizontal = 10.dp), style = PlayerTheme.type.headline, maxLines = 2)
            PlayerText(job.name, Modifier.padding(horizontal = 10.dp), color = PlayerTheme.colors.onSurfaceVariant)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (state) {
                    PersonState.Loading -> {
                        Loading()
                    }

                    PersonState.Failed -> {
                        val focus = remember { FocusRequester() }
                        CatalogMessage("Can’t reach Plex.", Modifier.focusRequester(focus), retry)
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    }

                    is PersonState.Ready -> {
                        if (state.titles.isEmpty()) {
                            CatalogMessage("No titles in this library.")
                        } else {
                            Filmography(state.titles, restore, poster, open)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Filmography(
    titles: List<Title>,
    restore: String?,
    poster: (Artwork) -> String?,
    open: (String) -> Unit,
) {
    val groups =
        remember(titles) {
            titles.groupBy {
                when (it.kind) {
                    is TitleKind.Movie -> "Movies"
                    is TitleKind.Show -> "TV shows"
                    else -> "Episodes"
                }
            }
        }
    val target = restore ?: titles.first().id
    val grid = rememberLazyGridState()
    val focus = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(100.dp),
        state = grid,
        modifier = Modifier.fillMaxSize().frostedEdges(grid, vertical = true),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        groups.forEach { (label, group) ->
            item(span = { GridItemSpan(maxLineSpan) }) { PlayerText(label, style = PlayerTheme.type.title) }
            items(group, key = { it.id }) { title ->
                CatalogPoster(
                    title = title.name,
                    subtitle =
                        when (val kind = title.kind) {
                            is TitleKind.Movie -> {
                                kind.year?.toString()
                            }

                            is TitleKind.Show -> {
                                kind.year?.toString()
                            }

                            is TitleKind.Episode -> {
                                listOfNotNull(
                                    kind.show,
                                    kind.season?.let {
                                        "S$it"
                                    },
                                    kind.episode?.let { "E$it" },
                                ).joinToString(" ")
                            }

                            else -> {
                                null
                            }
                        },
                    url = title.poster?.let(poster),
                    onClick = { open(title.id) },
                    focusModifier = if (title.id == target) Modifier.focusRequester(focus) else Modifier,
                )
                if (title.id == target) LaunchedEffect(Unit) { if (!placed) placed = focus.requestFocus() }
            }
        }
    }
}

private val example =
    PersonState.Ready(
        listOf("Night Shift", "Beyond the Strait", "Cut Glass", "The Interval").mapIndexed { index, title ->
            Title("$index", title, 0, 0, TitleKind.Movie(2024 - index))
        } + Title("series", "Southbound", 0, 0, TitleKind.Show(2019)),
    )

@Composable
private fun Example(
    state: PersonState,
    profile: DisplayProfile = DisplayProfile.Tv,
    input: Input = Input.Remote,
) {
    PlayerTheme(profile, input = input) { PersonScreen("Alex Chen", Credit.Job.Actor, state, null, {}, { null }, {}) }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PersonTv() = Example(example)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PersonGlasses() = Example(example, DisplayProfile.Glasses)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PersonProjector() = Example(example, DisplayProfile.Projector)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun PersonPhone() = Example(example, input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PersonLoading() = Example(PersonState.Loading)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PersonError() = Example(PersonState.Failed)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PersonEmpty() = Example(PersonState.Ready(emptyList()))
