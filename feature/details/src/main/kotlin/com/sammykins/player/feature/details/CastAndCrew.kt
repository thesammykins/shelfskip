package com.sammykins.player.feature.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.Avatar
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.avatarShape
import com.sammykins.player.core.designsystem.detailInset
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Credit

@Composable
internal fun CastAndCrew(
    credits: List<Credit>,
    restore: Credit?,
    portrait: (Artwork) -> String?,
    restoringExtra: Boolean = false,
    open: (Credit) -> Unit,
) {
    if (credits.isEmpty()) return
    // Lay out the portraits immediately when inserting them later would push the focused extra off screen.
    var ready by remember { mutableStateOf(restoringExtra) }
    if (!ready && !LocalInspectionMode.current) {
        // Let Details draw and take focus before composing the first batch of portraits.
        LaunchedEffect(Unit) {
            withFrameNanos { }
            ready = true
        }
        return
    }
    val people =
        remember(credits) {
            // Plex can return hundreds of actors. Keep directors within a few presses of the leads.
            val (actors, crew) = credits.partition { it.job == Credit.Job.Actor }
            actors.take(3) + crew.filter { it.job == Credit.Job.Director } + actors.drop(3) +
                crew.filterNot { it.job == Credit.Job.Director }
        }
    val target = people.indexOf(restore)
    val row = rememberLazyListState(initialFirstVisibleItemIndex = target.coerceAtLeast(0))
    PrefetchArtwork(row) { people.getOrNull(it)?.photo?.let(portrait) }
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxWidth()) {
        PlayerText("Cast & Crew", Modifier.padding(start = detailInset), style = PlayerTheme.type.shelf)
        LazyRow(
            modifier = Modifier.frostedEdges(row),
            state = row,
            contentPadding = PaddingValues(start = detailInset, end = 12.dp, top = 14.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(people) { index, credit ->
                CreditCard(
                    credit,
                    credit.photo?.let(portrait),
                    { open(credit) },
                    if (index == target) Modifier.focusRequester(focus) else Modifier,
                )
            }
        }
    }
    LaunchedEffect(target) {
        if (target >= 0) {
            if (row.layoutInfo.visibleItemsInfo.none { it.index == target }) row.scrollToItem(target)
            focus.requestFocus()
        }
    }
}

@Composable
private fun CreditCard(
    credit: Credit,
    url: String?,
    open: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reveal = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) reveal.bringIntoView() }
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.65f)
    val variant = credit.id?.let { it.toLongOrNull()?.toInt() ?: it.hashCode() } ?: 0
    Column(modifier.width(96.dp * scale).bringIntoViewRequester(reveal).padding(bottom = 6.dp)) {
        MediaCard(
            onClick = open,
            aspectRatio = 1f,
            shape = if (url == null) avatarShape(variant) else CircleShape,
            modifier =
                Modifier
                    .width(80.dp * scale)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = "${credit.name}, ${credit.role}" },
        ) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Avatar(
                    credit.name
                        .split(' ')
                        .filter(String::isNotBlank)
                        .take(2)
                        .joinToString("") { it.take(1) },
                    Modifier.clearAndSetSemantics {},
                    size = 80.dp * scale,
                    variant = variant,
                )
                if (url != null) {
                    AsyncImage(
                        url,
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                    )
                }
            }
        }
        PlayerText(
            credit.name,
            Modifier.padding(top = 8.dp).clearAndSetSemantics {},
            style = PlayerTheme.type.label,
            maxLines = 2,
        )
        PlayerText(
            credit.role,
            Modifier.clearAndSetSemantics {},
            style = PlayerTheme.type.caption,
            color = PlayerTheme.colors.onSurfaceVariant,
            maxLines = 1,
            marquee = focused,
        )
    }
}

internal val exampleCredits =
    listOf(
        Credit("Alex Chen", "Mara", null, Credit.Job.Actor, "1"),
        Credit("Nina Bell", "Jo", null, Credit.Job.Actor, "2"),
        Credit("Theo Calder", "The guide", null, Credit.Job.Actor, "3"),
        Credit("Mia Park", "Dr Lee", null, Credit.Job.Actor, "4"),
        Credit("Eva Williams", "Director", null, Credit.Job.Director, "5"),
        Credit("Jules Rossi", "Writer", null, Credit.Job.Writer, "6"),
    )

@Preview(widthDp = 720, heightDp = 240)
@Composable
private fun DirectorFocused() =
    PlayerTheme {
        PlayerBackground {
            CastAndCrew(exampleCredits, exampleCredits[4], { null }) {}
        }
    }
