package com.sammykins.player.feature.details

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.detailInset
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Credit
import com.sammykins.player.model.Extra
import com.sammykins.player.model.ExtraKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** Extras and related titles, which Details asks for only once the title itself is on screen. */
internal class MoreModel(
    private val readExtras: () -> List<Extra>,
    private val readRelated: () -> List<Title>,
) : ViewModel() {
    var extras by mutableStateOf(emptyList<Extra>())
        private set
    var related by mutableStateOf(emptyList<Title>())
        private set
    private var started = false

    /** A row that fails to load stays hidden; neither is worth an error on a page that works without them. */
    fun load(
        kind: TitleKind,
        force: Boolean = false,
    ) {
        if (started && !force) return
        started = true
        viewModelScope.launch { extras = quietly("extras", readExtras) }
        // Servers relate movies and shows; an episode's related hubs only repeat its own show.
        if (kind is TitleKind.Movie || kind is TitleKind.Show) {
            viewModelScope.launch { related = quietly("related titles", readRelated) }
        }
    }

    private suspend fun <T> quietly(
        what: String,
        read: () -> List<T>,
    ): List<T> =
        try {
            withContext(Dispatchers.IO) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Details", "Couldn't load $what", e)
            emptyList()
        }
}

private val ExtraKind.label
    get() =
        when (this) {
            ExtraKind.Trailer -> "Trailer"
            ExtraKind.BehindTheScenes -> "Behind the scenes"
            ExtraKind.DeletedScene -> "Deleted scene"
            ExtraKind.Featurette -> "Featurette"
            ExtraKind.Interview -> "Interview"
            ExtraKind.Scene -> "Scene"
            ExtraKind.Short -> "Short"
            ExtraKind.Other -> "Extra"
        }

internal val Title.year
    get() =
        when (val kind = kind) {
            is TitleKind.Movie -> kind.year
            is TitleKind.Show -> kind.year
            else -> null
        }

/** The full-width rows under a title: its people, then what [more] has. */
@Composable
internal fun TitleRows(
    credits: List<Credit>,
    more: MoreModel,
    artwork: (Artwork, Int, Int) -> String,
    /** The credit and the place in the extras to give focus back to. */
    credit: Credit?,
    extra: Int,
    onRestore: () -> Unit,
    onOpenPerson: (Credit) -> Unit,
    onPlayExtra: (Extra) -> Unit,
    onOpenTitle: (Title) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        CastAndCrew(credits, credit, { artwork(it, 160, 160) }, restoringExtra = extra >= 0, open = onOpenPerson)
        MoreRows(
            more.extras,
            more.related,
            { video -> video.thumb?.let { artwork(it, 448, 252) } },
            { title -> title.poster?.let { artwork(it, 288, 432) } },
            onPlayExtra,
            onOpenTitle,
            restoreIndex = extra,
            onRestore = onRestore,
        )
    }
}

/** The Extras row, then More like this. Each appears only when the server has something for it. */
@Composable
internal fun MoreRows(
    extras: List<Extra>,
    related: List<Title>,
    still: (Extra) -> String?,
    poster: (Title) -> String?,
    onPlayExtra: (Extra) -> Unit,
    onOpenTitle: (Title) -> Unit,
    modifier: Modifier = Modifier,
    restoreIndex: Int = -1,
    onRestore: () -> Unit = {},
) {
    // Nothing at all, so the page leaves no gap after the row above.
    if (extras.isEmpty() && related.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (extras.isNotEmpty()) {
            val row = rememberLazyListState(initialFirstVisibleItemIndex = restoreIndex.coerceAtLeast(0))
            val focus = remember { FocusRequester() }
            val target = extras.getOrNull(restoreIndex)
            val restored by rememberUpdatedState(onRestore)
            CardRow("Extras", extras, { it.id }, still, row) { extra ->
                Card(
                    extra.name,
                    "${extra.kind.label} · ${extra.durationMs.coerceAtLeast(60_000) / 60_000} min",
                    still(extra),
                    WideWidth,
                    16f / 9f,
                    { onPlayExtra(extra) },
                    if (extra == target) Modifier.focusRequester(focus) else Modifier,
                )
                if (extra == target) LaunchedEffect(extra.id) { if (focus.requestFocus()) restored() }
            }
            LaunchedEffect(restoreIndex) {
                if (target != null &&
                    row.layoutInfo.visibleItemsInfo.none { it.index == restoreIndex }
                ) {
                    row.scrollToItem(restoreIndex)
                }
            }
        }
        if (related.isNotEmpty()) {
            CardRow("More like this", related, { it.id }, poster) { title ->
                Card(
                    title.name,
                    title.year?.toString().orEmpty(),
                    poster(title),
                    PosterWidth,
                    2f / 3f,
                    { onOpenTitle(title) },
                    onHold = holdMenu(title),
                )
            }
        }
    }
}

private val WideWidth = 200.dp
private val PosterWidth = 96.dp

@Composable
private fun <T> CardRow(
    heading: String,
    items: List<T>,
    key: (T) -> String,
    artwork: (T) -> String?,
    state: LazyListState = rememberLazyListState(),
    card: @Composable (T) -> Unit,
) {
    PrefetchArtwork(state) { items.getOrNull(it)?.let(artwork) }
    Column {
        PlayerText(
            heading,
            Modifier.padding(start = detailInset, end = 12.dp),
            style = PlayerTheme.type.shelf,
            maxLines = 1,
        )
        LazyRow(
            Modifier.fillMaxWidth().frostedEdges(state),
            state = state,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            // Room for the focus lift and glow, which would otherwise be clipped.
            contentPadding = PaddingValues(start = detailInset, end = 12.dp, top = 14.dp, bottom = 14.dp),
        ) {
            items(items, key = key) { card(it) }
        }
    }
}

@Composable
private fun Card(
    name: String,
    caption: String,
    image: String?,
    width: Dp,
    aspectRatio: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onHold: (() -> Unit)? = null,
) {
    // A name too long for the card scrolls round while the card has focus, as on episode cards.
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(width)) {
        MediaCard(
            onClick = onClick,
            onLongClick = onHold,
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            aspectRatio = aspectRatio,
        ) {
            Box(Modifier.fillMaxSize().background(PlayerTheme.colors.primaryContainer)) {
                PlayerText(
                    name,
                    Modifier.padding(10.dp),
                    style = PlayerTheme.type.label,
                    color = PlayerTheme.colors.onPrimaryContainer,
                    maxLines = 3,
                )
                if (image != null) AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        PlayerText(name, Modifier.padding(top = 8.dp), style = PlayerTheme.type.label, marquee = focused, maxLines = 1)
        if (caption.isNotEmpty()) {
            PlayerText(
                caption,
                style = PlayerTheme.type.caption,
                color = PlayerTheme.colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

internal val sampleExtras =
    listOf(
        Extra("e1", "Official Trailer", ExtraKind.Trailer, 127_000, null),
        Extra("e2", "Making the Pass", ExtraKind.BehindTheScenes, 579_000, null),
        Extra("e3", "The Night Climb", ExtraKind.DeletedScene, 188_000, null),
        Extra("e4", "Mapping the Route", ExtraKind.Featurette, 254_000, null),
    )

internal val sampleRelated =
    listOf("North Face" to 2008, "Thin Air" to 2015, "Base Camp" to 2019, "The Long Ridge" to 2011, "Whiteout" to 2022)
        .mapIndexed { i, (name, year) -> Title("r$i", name, 0, 0, TitleKind.Movie(year)) }

@Composable
private fun MoreExample(
    profile: DisplayProfile = DisplayProfile.Tv,
    input: Input = Input.Remote,
    extras: List<Extra> = sampleExtras,
) = PlayerTheme(profile, input = input) {
    PlayerBackground {
        MoreRows(extras, sampleRelated, { null }, { null }, {}, {}, Modifier.padding(24.dp))
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun MoreTv() = MoreExample()

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun MoreProjector() = MoreExample(DisplayProfile.Projector)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun MoreGlasses() = MoreExample(DisplayProfile.Glasses)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun MoreRelatedOnly() = MoreExample(extras = emptyList())

@Preview(device = "id:pixel_9")
@Composable
private fun MorePhone() = MoreExample(input = Input.Touch)
