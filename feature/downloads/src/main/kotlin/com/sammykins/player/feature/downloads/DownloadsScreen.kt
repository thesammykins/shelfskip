package com.sammykins.player.feature.downloads

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.DeleteButton
import com.sammykins.player.core.designsystem.DownloadProgress
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterTheme
import com.sammykins.player.core.designsystem.ScreenShell
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.fillWidthOnTouch
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.rememberPosterSeed
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.DownloadQuality
import java.util.Locale

/**
 * Downloads: where they are stored and how full it is, then each download with its state. A row's
 * OK plays a ready download or retries a failed one. Delete takes a second OK that names the space
 * it frees, and moving focus away cancels it.
 */
@Composable
fun DownloadsScreen(
    state: DownloadsState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onRowClick: (DownloadRow) -> Unit,
    onDeleteClick: (Int) -> Unit,
    onDeleteBlur: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onUseMeteredData: (Int) -> Unit = {},
) {
    var focused by remember { mutableStateOf<Int?>(null) }
    val rows = (state as? DownloadsState.Ready)?.rows.orEmpty()
    val art = (rows.firstOrNull { it.id == focused } ?: rows.firstOrNull())?.poster
    // Focus starts on the first row, or on the delete waiting for its second OK.
    val initial = remember { FocusRequester() }
    val armed = (state as? DownloadsState.Ready)?.armed
    val startId = armed ?: rows.firstOrNull()?.id
    LaunchedEffect(startId != null) { if (startId != null) initial.requestFocus() }
    PosterTheme(seed = rememberPosterSeed(art)) {
        ScreenShell(
            destinations,
            selected,
            onSelect,
            artwork = { art?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } },
            hero = {
                Page(state, initial, startId, onRowClick, onDeleteClick, onDeleteBlur, onUseMeteredData, {
                    focused =
                        it
                })
            },
            rows = null,
            modifier = modifier,
        )
    }
}

@Composable
private fun Page(
    state: DownloadsState,
    initial: FocusRequester,
    startId: Int?,
    onRowClick: (DownloadRow) -> Unit,
    onDeleteClick: (Int) -> Unit,
    onDeleteBlur: (Int) -> Unit,
    onUseMeteredData: (Int) -> Unit,
    onFocus: (Int) -> Unit,
) {
    val page = if (touch()) Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 720.dp) else Modifier
    Column(page.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PlayerText("Downloads", style = PlayerTheme.type.headline)
            if (state is DownloadsState.Ready && state.offline) {
                PlayerText("Offline", style = PlayerTheme.type.body, color = PlayerTheme.colors.onSurfaceVariant)
            }
        }
        when (state) {
            DownloadsState.Loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading() }
            }

            is DownloadsState.Ready -> {
                state.storage?.let { StorageBar(it, Modifier.fillWidthOnTouch(Modifier.width(520.dp))) }
                if (state.rows.isEmpty()) {
                    PlayerText(
                        "Nothing downloaded",
                        Modifier.padding(top = 24.dp),
                        style = PlayerTheme.type.bodyLarge,
                        color = PlayerTheme.colors.onSurfaceVariant,
                    )
                } else {
                    val list = rememberLazyListState()
                    LazyColumn(
                        Modifier.fillWidthOnTouch(Modifier.fillMaxWidth(0.82f)).frostedEdges(list, vertical = true),
                        state = list,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        state.rows.forEachIndexed { index, row ->
                            groupHeaders(row.episode, state.rows.getOrNull(index - 1)?.episode)
                            item(key = row.id) {
                                DownloadItem(
                                    row = row,
                                    offline = state.offline,
                                    armed = state.armed == row.id,
                                    onClick = { onRowClick(row) },
                                    onDeleteClick = { onDeleteClick(row.id) },
                                    onDeleteBlur = { onDeleteBlur(row.id) },
                                    onUseMeteredData = { onUseMeteredData(row.id) },
                                    focus = initial.takeIf { row.id == startId },
                                    modifier = Modifier.onFocusChanged { if (it.hasFocus) onFocus(row.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A show's name above its first episode, and a season's above the first episode of each season. */
private fun LazyListScope.groupHeaders(
    episode: EpisodeOf?,
    previous: EpisodeOf?,
) {
    if (episode == null) return
    val newShow = episode.showId != previous?.showId
    if (newShow) {
        item(key = "show:${episode.showId}") {
            PlayerText(
                episode.show,
                Modifier.padding(top = 12.dp, start = 4.dp),
                style = PlayerTheme.type.title,
                maxLines = 1,
            )
        }
    }
    val season = episode.season ?: return
    if (newShow || season != previous?.season) {
        item(key = "season:${episode.showId}:$season") {
            PlayerText(
                if (season == 0) "Specials" else "Season $season",
                Modifier.padding(start = 4.dp),
                style = PlayerTheme.type.label,
                color = PlayerTheme.colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StorageBar(
    storage: Storage,
    modifier: Modifier = Modifier,
) {
    val colors = PlayerTheme.colors
    val total = (storage.downloadsBytes + storage.otherBytes + storage.freeBytes).coerceAtLeast(1)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(colors.surfaceContainerHigh),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            listOf(storage.downloadsBytes to colors.primary, storage.otherBytes to colors.outline)
                .filter { it.first > 0 }
                .forEach { (bytes, color) ->
                    Box(
                        Modifier
                            .fillMaxWidth(bytes.toFloat() / total)
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(color),
                    )
                }
        }
        PlayerText(
            listOfNotNull(
                storage.name,
                storage.downloadsBytes.takeIf { it > 0 }?.let { "${formatBytes(it)} downloads" },
                "${formatBytes(storage.freeBytes)} free",
            ).joinToString(" · "),
            style = PlayerTheme.type.caption,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadItem(
    row: DownloadRow,
    offline: Boolean,
    armed: Boolean,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onDeleteBlur: () -> Unit,
    onUseMeteredData: () -> Unit,
    focus: FocusRequester?,
    modifier: Modifier = Modifier,
) {
    val focusRow = if (focus != null && !armed) Modifier.focusRequester(focus) else Modifier
    val focusDelete = if (focus != null && armed) Modifier.focusRequester(focus) else Modifier
    val episode = row.episode
    val name =
        listOfNotNull(
            episode?.show,
            episode?.season?.let {
                "Season $it"
            },
            episode?.number,
            row.title,
        ).joinToString(" · ")
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 520.dp * LocalDensity.current.fontScale
        val deleteWidth = maxWidth * 0.42f
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WideRow(onClick = onClick, modifier = focusRow.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (!narrow) Thumbnail(row.poster, row.viewing)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val number = row.episode?.number
                            PlayerText(
                                if (number != null) "$number · ${row.title}" else row.title,
                                style = PlayerTheme.type.title,
                                maxLines = if (narrow) 3 else 1,
                            )
                            val size = formatBytes(row.sizeBytes)
                            val detail =
                                when {
                                    row.quality == DownloadQuality.Original -> size
                                    row.status == RowStatus.Ready -> "${row.quality.label} conversion · $size"
                                    else -> "${row.quality.label} conversion · about $size"
                                }
                            PlayerText(
                                listOfNotNull(detail, row.viewing.text()).joinToString(" · "),
                                style = PlayerTheme.type.caption,
                                maxLines = if (narrow) 3 else 1,
                            )
                            if (row.status == RowStatus.WaitingForUnmetered) {
                                PlayerText("Waiting for unmetered network", style = PlayerTheme.type.caption)
                            }
                            if (narrow) Status(row.status, offline)
                        }
                        if (!narrow) Status(row.status, offline)
                    }
                }
                var hadFocus by remember { mutableStateOf(false) }
                DeleteButton(
                    title = name,
                    armedLabel = if (armed) "Delete ${formatBytes(row.sizeBytes)}" else null,
                    onClick = onDeleteClick,
                    modifier =
                        focusDelete.widthIn(max = deleteWidth).onFocusChanged {
                            if (hadFocus && !it.hasFocus) onDeleteBlur()
                            hadFocus = it.hasFocus
                        },
                )
            }
            if (!offline && row.status == RowStatus.WaitingForUnmetered) {
                PlayerButton(
                    ButtonAction("Use metered data once", onUseMeteredData),
                    Modifier.padding(start = 12.dp, top = 8.dp),
                )
            }
        }
    }
}

// Viewing progress sits on the picture, as on Home's cards; transfer progress stays at the row's end.
@Composable
private fun Thumbnail(
    poster: ImageBitmap?,
    viewing: Viewing,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.size(96.dp, 54.dp).clip(shape).background(PlayerTheme.colors.surfaceContainerHigh)) {
        poster?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (viewing is Viewing.InProgress) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(6.dp)
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(PlayerTheme.colors.onSurface.copy(alpha = 0.3f)),
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(viewing.fraction).background(PlayerTheme.colors.primary))
            }
        }
    }
}

private fun Viewing.text(): String? =
    when (this) {
        Viewing.Unwatched -> null
        is Viewing.InProgress -> "${(leftMs / 60_000).coerceAtLeast(1)} min left"
        Viewing.Watched -> "Watched"
    }

@Composable
private fun Status(
    status: RowStatus,
    offline: Boolean,
) {
    val text =
        when (status) {
            RowStatus.Ready -> null

            // Shown below the title so it wraps on narrow screens.
            RowStatus.WaitingForUnmetered -> null

            RowStatus.Queued -> if (offline) "Waiting for network" else "Queued"

            is RowStatus.Downloading -> "${(status.progress * 100).toInt()}%"

            RowStatus.Verifying -> "Checking"

            RowStatus.CardRemoved -> "Card removed"

            is RowStatus.Failed -> failureText(status.reason, offline)
        }
    if (text == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PlayerText(text, style = PlayerTheme.type.body)
        if (status is RowStatus.Downloading) {
            DownloadProgress(progress = { status.progress }, modifier = Modifier.width(96.dp), dense = true)
        }
    }
}

private fun failureText(
    reason: FailureReason,
    offline: Boolean,
) = when (reason) {
    FailureReason.Interrupted -> "Interrupted · Retry"
    FailureReason.Network -> if (offline) "Paused · offline" else "Interrupted · Retry"
    FailureReason.NotEnoughSpace -> "Not enough space · Retry"
    FailureReason.ServerRejected -> "Server refused · Retry"
    FailureReason.ConversionRefused -> "Plex can’t convert · Retry"
    FailureReason.InvalidResponse -> "Unexpected reply · Retry"
    FailureReason.Storage -> "Couldn't save · Retry"
}

/** Decimal units, as Android's storage settings show them. */
internal fun formatBytes(bytes: Long): String =
    when {
        bytes >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000 -> String.format(Locale.getDefault(), "%.0f MB", bytes / 1e6)
        else -> String.format(Locale.getDefault(), "%.0f KB", bytes / 1e3)
    }
