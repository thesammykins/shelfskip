package com.sammykins.player.feature.downloads

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DeleteButton
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PopoverActions
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.model.DownloadQuality
import java.util.Locale

/** Only ready files can play offline. Keep each show's episode order within both groups. */
@Composable
fun DownloadsScreen(
    state: DownloadsState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onRowClick: (DownloadRow) -> Unit,
    onDeleteClick: (Int, Boolean) -> Unit,
    onCancelDelete: () -> Unit,
    modifier: Modifier = Modifier,
    onUseMeteredData: (Int) -> Unit = {},
) {
    var focused by remember { mutableStateOf<Int?>(null) }
    val rows = (state as? DownloadsState.Ready)?.rows.orEmpty()
    val (ready, transfers) = rows.partition { it.status == RowStatus.Ready }
    val start = ready.firstOrNull() ?: transfers.firstOrNull()
    val art = (rows.firstOrNull { it.id == focused } ?: start)?.poster
    val initial = remember { FocusRequester() }
    LaunchedEffect(start != null) { if (start != null) initial.requestFocus() }
    CatalogFrame(destinations, selected, onSelect, art, modifier) {
        val page = state as? DownloadsState.Ready
        val storage = page?.storage
        Column(Modifier.widthIn(max = 1140.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerText("Downloads", style = PlayerTheme.type.headline)
                val space = storage?.let { "${formatBytes(it.freeBytes)} free" }
                val status = listOfNotNull("Offline".takeIf { page?.offline == true }, space).joinToString(" · ")
                if (status.isNotEmpty()) PlayerText(status, style = PlayerTheme.type.title)
            }
            storage?.let { StorageBar(it) }
            if (page == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading() }
            } else if (start == null) {
                PlayerText(
                    if (page.offline) "No downloads ready to play" else "Nothing downloaded",
                    Modifier.padding(top = 24.dp),
                    style = PlayerTheme.type.bodyLarge,
                )
            } else {
                val item: @Composable (DownloadRow) -> Unit = { row ->
                    DownloadItem(
                        row = row,
                        offline = page.offline,
                        onClick = { onRowClick(row) },
                        onDeleteClick = { onDeleteClick(row.id, false) },
                        onUseMeteredData = { onUseMeteredData(row.id) },
                        focus = initial.takeIf { row.id == start.id },
                        modifier = Modifier.onFocusChanged { if (it.hasFocus) focused = row.id },
                    )
                }
                BoxWithConstraints {
                    val wide = maxWidth >= 840.dp * LocalDensity.current.fontScale
                    if (wide && ready.isNotEmpty() && transfers.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            DownloadList(listOf(ready), Modifier.weight(1f), item)
                            DownloadList(listOf(transfers), Modifier.weight(1f), item)
                        }
                    } else {
                        DownloadList(listOf(ready, transfers), Modifier.fillMaxWidth(), item)
                    }
                }
                rows.firstOrNull { it.id == page.armed }?.let { row ->
                    PlayerDialog(onDismissRequest = onCancelDelete) {
                        DeleteConfirmation(row, onCancelDelete) { onDeleteClick(row.id, true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadList(
    groups: List<List<DownloadRow>>,
    modifier: Modifier = Modifier,
    content: @Composable (DownloadRow) -> Unit,
) {
    val list = rememberLazyListState()
    LazyColumn(
        modifier.frostedEdges(list, vertical = true),
        state = list,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
    ) {
        for (rows in groups) {
            if (rows.isEmpty()) continue
            val section = if (rows.first().status == RowStatus.Ready) "Ready offline" else "Transfers"
            item(key = section) { PlayerText("$section · ${rows.size}", style = PlayerTheme.type.title) }
            rows.forEachIndexed { index, row ->
                groupHeaders(section, row.episode, rows.getOrNull(index - 1)?.episode)
                item(key = row.id) { content(row) }
            }
        }
    }
}

/** A show's name above its first episode, and a season's above the first episode of each season. */
private fun LazyListScope.groupHeaders(
    section: String,
    episode: EpisodeOf?,
    previous: EpisodeOf?,
) {
    if (episode == null) return
    val newShow = episode.showId != previous?.showId
    if (newShow) {
        item(key = "$section:show:${episode.showId}") {
            PlayerText(
                episode.show,
                Modifier.padding(top = 12.dp, start = 4.dp),
                style = PlayerTheme.type.title,
                maxLines = 1,
            )
        }
    }
    val season = episode.season ?: return
    if (newShow || season != previous.season) {
        item(key = "$section:season:${episode.showId}:$season") {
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
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().height(8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(
                storage.downloadsBytes to colors.primary,
                storage.otherBytes to colors.outline,
                storage.freeBytes to colors.surfaceContainerHigh,
            ).filter { it.first > 0 }
                .forEach { (bytes, color) ->
                    Box(Modifier.weight(bytes.toFloat()).fillMaxHeight().background(color, RoundedCornerShape(4.dp)))
                }
        }
        PlayerText(
            listOfNotNull(
                storage.name,
                storage.downloadsBytes.takeIf { it > 0 }?.let { "${formatBytes(it)} downloads" },
            ).joinToString(" · "),
            style = PlayerTheme.type.caption,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
internal fun DeleteConfirmation(
    row: DownloadRow,
    cancel: () -> Unit,
    delete: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    DialogPanel("Delete ${row.name}?") {
        PopoverActions {
            PlayerButton(ButtonAction("Cancel", cancel, cue = Cue.Back), Modifier.focusRequester(focus))
            val label = if (row.status == RowStatus.Ready) "Delete ${formatBytes(row.sizeBytes)}" else "Delete"
            DeleteButton(row.name, label, delete)
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

private val DownloadRow.name: String
    get() =
        listOfNotNull(
            episode?.show,
            episode?.season?.let { "Season $it" },
            episode?.number,
            title,
        ).joinToString(" · ")

@Composable
private fun DownloadItem(
    row: DownloadRow,
    offline: Boolean,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onUseMeteredData: () -> Unit,
    focus: FocusRequester?,
    modifier: Modifier = Modifier,
) {
    val focusRow = if (focus != null) Modifier.focusRequester(focus) else Modifier
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 580.dp * LocalDensity.current.fontScale
        val showThumb = maxWidth >= 350.dp * LocalDensity.current.fontScale
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WideRow(onClick = onClick, modifier = focusRow.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (showThumb) Thumbnail(row.poster, row.viewing, narrow)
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
                        if (row.status == RowStatus.Ready) {
                            PlayerIcon(PlayerIcons.Play, "Play")
                        }
                    }
                }
                DeleteButton(row.name, null, onDeleteClick)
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
    narrow: Boolean,
) {
    val shape = RoundedCornerShape(12.dp)
    val image = if (narrow) Modifier.size(64.dp, 48.dp) else Modifier.size(96.dp, 54.dp)
    Box(image.clip(shape).background(PlayerTheme.colors.surfaceContainerHigh)) {
        poster?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (viewing is Viewing.InProgress) {
            MediaProgress(viewing.fraction, Modifier.align(Alignment.BottomCenter).padding(6.dp))
        }
    }
}

private fun Viewing.text(): String? =
    when (this) {
        Viewing.Unwatched -> null
        is Viewing.InProgress -> "${time(leftMs + 999)} left"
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
        if (status is RowStatus.Downloading) {
            PlayerText(text, style = PlayerTheme.type.readout)
            MediaProgress(status.progress, Modifier.width(96.dp), active = true)
        } else {
            PlayerText(text)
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
