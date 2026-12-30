package com.sammykins.player.feature.person

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.Avatar
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.CatalogStatus
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.bleed
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.posterWidth
import com.sammykins.player.core.designsystem.showsBack
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Credit
import com.sammykins.player.model.SearchGroup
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
    credit: Credit,
    from: String,
    onBack: () -> Unit,
    onOpenTitle: (Title) -> Unit,
) {
    val model = viewModel { PersonModel { server.filmography(credit.job, credit.id, credit.name) } }
    val poster = { art: Artwork -> server.artworkUrl(art, 288, 432).toString() }
    val holder = Holder(credit.name, credit.photo, credit.id?.toLongOrNull()?.toInt() ?: 0)
    PersonScreen(holder, "${credit.job.name} · $from", onBack, model.state, model.returnTo, model::load, poster) {
        model.returnTo = it.id
        onOpenTitle(it)
    }
}

/** A person or genre found in Search. */
@Composable
fun SearchGroupRoute(
    group: SearchGroup,
    provider: String,
    lookup: suspend () -> List<Title>,
    artwork: (Artwork, Int, Int) -> String?,
    onBack: () -> Unit,
    onOpenTitle: (Title) -> Unit,
) {
    val model = viewModel { PersonModel(lookup) }
    val person = group.kind == SearchGroup.Kind.Person
    val holder = Holder(group.name, group.photo, group.key.hashCode().takeIf { person }, provider)
    PersonScreen(holder, null, onBack, model.state, model.returnTo, model::load, { artwork(it, 288, 432) }) {
        model.returnTo = it.id
        onOpenTitle(it)
    }
}

/** Whose or what titles a page lists. A person has a photo, or a coloured letter picked by [variant]. */
private class Holder(
    val name: String,
    val photo: Artwork?,
    val variant: Int?,
    val provider: String = "Plex",
)

@Composable
private fun PersonScreen(
    holder: Holder,
    credit: String?,
    onBack: () -> Unit,
    state: PersonState,
    restore: String?,
    retry: () -> Unit,
    poster: (Artwork) -> String?,
    open: (Title) -> Unit,
) {
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    CatalogTheme(image) {
        PlayerBackground {
            Column(Modifier.fillMaxSize().catalogInsets()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (showsBack()) {
                        PlayerButton(ButtonAction("Back", onBack, PlayerIcons.Back, iconOnly = true, cue = Cue.Back))
                    }
                    if (holder.variant != null && LocalDensity.current.fontScale < 1.6f) {
                        Box(Modifier.size(80.dp)) {
                            Avatar(holder.name.take(1), size = 80.dp, variant = holder.variant)
                            CatalogThumbnail(holder.photo?.let(poster), {}, Modifier.clip(CircleShape))
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        PlayerText(holder.name, style = PlayerTheme.type.hero, maxLines = 2)
                        if (credit != null) {
                            PlayerText(
                                credit,
                                style = PlayerTheme.type.bodyLarge,
                                color = PlayerTheme.colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    when (state) {
                        PersonState.Loading -> {
                            CatalogLoading()
                        }

                        PersonState.Failed -> {
                            CatalogStatus(
                                "Can’t reach ${holder.provider}",
                                PlayerIcons.Offline,
                                actions = listOf(ButtonAction("Try again", retry, primary = true)),
                            )
                        }

                        is PersonState.Ready -> {
                            if (state.titles.isEmpty()) {
                                CatalogStatus("No titles in this library", PlayerIcons.Library)
                            } else {
                                Filmography(state.titles, restore, poster, open) { image = it }
                            }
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
    open: (Title) -> Unit,
    onPoster: (ImageBitmap?) -> Unit,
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
    val target = restore?.takeIf { id -> titles.any { it.id == id } } ?: titles.first().id
    var selected by remember { mutableStateOf(target) }
    val initial =
        remember(groups, target) {
            var position = 0
            for (group in groups.values) {
                val index = group.indexOfFirst { it.id == target }
                if (index >= 0) return@remember position + if (index == 0) 0 else index + 1
                position += group.size + 1
            }
            position
        }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = initial)
    PrefetchArtwork(grid) { index ->
        var position = index
        for (group in groups.values) {
            // Each group starts with a full-width heading.
            if (position <= group.size) return@PrefetchArtwork group.getOrNull(position - 1)?.poster?.let(poster)
            position -= group.size + 1
        }
        null
    }
    val focus = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(posterWidth),
        state = grid,
        modifier = Modifier.bleed(focusRoom).fillMaxSize().frostedEdges(grid, vertical = true),
        contentPadding = PaddingValues(horizontal = focusRoom, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        groups.forEach { (label, group) ->
            item(span = { GridItemSpan(maxLineSpan) }) { PlayerText(label, style = PlayerTheme.type.shelf) }
            items(group, key = { it.id }) { title ->
                var image by remember(title.poster) { mutableStateOf<ImageBitmap?>(null) }
                val start = if (title.id == target) Modifier.focusRequester(focus) else Modifier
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
                                val number =
                                    listOfNotNull(kind.season?.let { "S$it" }, kind.episode?.let { "E$it" })
                                listOfNotNull(kind.show, number.joinToString(" ").ifEmpty { null }).joinToString(" · ")
                            }

                            else -> {
                                null
                            }
                        },
                    url = title.poster?.let(poster),
                    onClick = { open(title) },
                    onLongClick = holdMenu(title),
                    focusModifier =
                        start.onFocusChanged {
                            if (it.isFocused) {
                                selected = title.id
                                onPoster(image)
                            }
                        },
                    onImage = {
                        image = it
                        if (selected == title.id) onPoster(it)
                    },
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
    PlayerTheme(profile, input = input) {
        PersonScreen(Holder("Alex Chen", null, 0), "Actor · Low Tide", {}, state, null, {}, { null }, {})
    }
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
