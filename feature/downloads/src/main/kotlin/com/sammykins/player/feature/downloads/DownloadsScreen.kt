package com.sammykins.player.feature.downloads

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.rememberUpdatedState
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
import com.sammykins.player.core.designsystem.ButtonHeight
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogStatus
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
import com.sammykins.player.core.designsystem.WatchedTick
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.downloads.DownloadFailure
import com.sammykins.player.model.DownloadQuality
import java.util.Locale

/** Only ready files can play offline. Keep each show's episode order within both groups. */
@Composable
internal fun DownloadsScreen(
    state: DownloadsState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onRowClick: (DownloadRow) -> Unit,
    onDeleteClick: (Removal, Boolean) -> Unit,
    onCancelDelete: () -> Unit,
    onUseMeteredData: (Int) -> Unit = {},
    onPause: (Set<Int>, Boolean) -> Unit = { _, _ -> },
    actions: DeleteActions = remember(onDeleteClick) { DeleteActions { onDeleteClick(it, false) } },
) {
    var focused by remember { mutableStateOf<Int?>(null) }
    val rows = (state as? DownloadsState.Ready)?.rows.orEmpty()
    val (ready, transfers) = rows.partition { it.status == RowStatus.Ready }
    val start = ready.firstOrNull() ?: transfers.firstOrNull()
    val art = (rows.firstOrNull { it.id == focused } ?: start)?.poster
    // The row the remote is on. One that finishes is drawn again in the other list, and takes the remote back there.
    var held by remember { mutableStateOf<Int?>(null) }
    val finished by rememberUpdatedState(ready.mapTo(mutableSetOf()) { it.id })
    CatalogFrame(destinations, selected, onSelect, art) {
        // Inside the frame, so it comes before the frame's own Back.
        BackHandler(enabled = actions.revealed != null) { actions.close() }
        val page = state as? DownloadsState.Ready
        val storage = page?.storage.orEmpty()
        Column(Modifier.widthIn(max = 1140.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerText("Downloads", style = PlayerTheme.type.headline)
                val space = storage.singleOrNull()?.let { "${formatBytes(it.freeBytes)} free" }
                val status = listOfNotNull("Offline".takeIf { page?.offline == true }, space).joinToString(" · ")
                if (status.isNotEmpty()) PlayerText(status, style = PlayerTheme.type.title)
            }
            storage.forEach { StorageBar(it, several = storage.size > 1) }
            val failed = page?.removalFailures ?: 0
            if (failed > 0) {
                PlayerText(
                    if (failed == 1) "Couldn't delete one download" else "Couldn't delete $failed downloads",
                    color = PlayerTheme.colors.error,
                )
            }
            if (page == null) {
                CatalogLoading()
            } else if (start == null) {
                CatalogStatus(
                    if (page.offline) "No downloads ready to play" else "Nothing downloaded",
                    PlayerIcons.Download,
                )
            } else {
                val item: @Composable (DownloadRow) -> Unit = { row ->
                    val focus = remember { FocusRequester() }
                    var holds by remember { mutableStateOf(false) }
                    DownloadItem(
                        row = row,
                        onClick = { if (!actions.close()) onRowClick(row) },
                        actions = actions,
                        onUseMeteredData = { onUseMeteredData(row.id) },
                        focus = focus,
                        modifier =
                            Modifier.onFocusChanged {
                                if (it.hasFocus) {
                                    focused = row.id
                                    held = row.id
                                } else if (holds && held == row.id) {
                                    val moved = (row.id in finished) != (row.status == RowStatus.Ready)
                                    if (!moved) held = null
                                }
                                holds = it.hasFocus
                            },
                    )
                    LaunchedEffect(Unit) {
                        if (held == row.id || (focused == null && row.id == start.id)) focus.requestFocus()
                    }
                }
                BoxWithConstraints {
                    val wide = maxWidth >= 840.dp * LocalDensity.current.fontScale
                    if (wide) {
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            val side = Modifier.weight(1f)
                            if (ready.isNotEmpty()) DownloadList(listOf(ready), actions, onPause, side, item)
                            if (transfers.isNotEmpty()) DownloadList(listOf(transfers), actions, onPause, side, item)
                        }
                    } else {
                        DownloadList(listOf(ready, transfers), actions, onPause, Modifier.fillMaxWidth(), item)
                    }
                }
                page.armed?.let { request ->
                    PlayerDialog(onDismissRequest = onCancelDelete) {
                        DeleteConfirmation(request, onCancelDelete) { onDeleteClick(request, true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadList(
    groups: List<List<DownloadRow>>,
    actions: DeleteActions,
    onPause: (Set<Int>, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (DownloadRow) -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) actions.close() }
    LazyColumn(
        modifier.frostedEdges(list, vertical = true),
        state = list,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
    ) {
        for (rows in groups) {
            if (rows.isEmpty()) continue
            val section = if (rows.first().status == RowStatus.Ready) "Ready offline" else "Transfers"
            item(key = section) {
                FlowRow(
                    // Room for Pause all, so rows start level in both columns.
                    Modifier.fillMaxWidth().heightIn(min = ButtonHeight),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerText("$section · ${rows.size}", style = PlayerTheme.type.shelf)
                    PauseAll(rows, onPause)
                }
            }
            rows.forEachIndexed { index, row ->
                groupHeaders(section, rows, index, actions)
                item(key = row.id) { content(row) }
            }
        }
    }
}

/** Stops or resumes every transfer at once, when there is more than one to stop. */
@Composable
private fun PauseAll(
    rows: List<DownloadRow>,
    onPause: (Set<Int>, Boolean) -> Unit,
) {
    val going = rows.filter { it.status.canPause }.mapTo(mutableSetOf()) { it.id }
    val paused = rows.filter { it.status is RowStatus.Paused }.mapTo(mutableSetOf()) { it.id }
    if (going.size + paused.size < 2) return
    val action =
        if (going.isNotEmpty()) {
            ButtonAction("Pause all", { onPause(going, true) }, PlayerIcons.Pause, cue = Cue.Tap)
        } else {
            ButtonAction("Resume all", { onPause(paused, false) }, PlayerIcons.Play, cue = Cue.Tap)
        }
    PlayerButton(action)
}

/** A show's name above its first episode, and a season's above the first episode of each season. */
private fun LazyListScope.groupHeaders(
    section: String,
    rows: List<DownloadRow>,
    index: Int,
    actions: DeleteActions,
) {
    val episode = rows[index].episode ?: return
    val previous = rows.getOrNull(index - 1)?.episode
    val newShow = episode.showId != previous?.showId

    fun header(season: Int?) {
        val key = "$section:$season:${episode.showId}"
        item(key = key) {
            val label: @Composable () -> Unit = {
                if (season == null) {
                    PlayerText(
                        episode.show.ifBlank {
                            "Unknown show"
                        },
                        Modifier.padding(start = 4.dp),
                        style = PlayerTheme.type.title,
                        maxLines = 1,
                    )
                } else {
                    PlayerText(
                        season.seasonName(),
                        Modifier.padding(start = 4.dp),
                        style = PlayerTheme.type.label,
                        color = PlayerTheme.colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (rows[index].status == RowStatus.Ready && episode.show.isNotBlank()) {
                actions.Row(key, episode.groupName(season), { episode.removal(rows, season) }, content = label)
            } else {
                label()
            }
        }
    }
    if (newShow) header(null)
    if (episode.season != null && (newShow || previous.season != episode.season)) header(episode.season)
    if (!newShow && episode.season == null && previous.season != null) {
        item(key = "$section:unknown:${episode.showId}") {
            PlayerText("Other episodes", Modifier.padding(start = 4.dp), style = PlayerTheme.type.label)
        }
    }
}

@Composable
private fun StorageBar(
    storage: Storage,
    /** With one place to save, the header already says what's free and the name says nothing. */
    several: Boolean,
) {
    val colors = PlayerTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        val line =
            listOfNotNull(
                storage.name.takeIf { several },
                storage.downloadsBytes.takeIf { it > 0 }?.let { "${formatBytes(it)} downloads" },
                "${formatBytes(storage.freeBytes)} free".takeIf { several },
            ).joinToString(" · ")
        if (line.isNotEmpty()) {
            PlayerText(line, style = PlayerTheme.type.caption, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DeleteConfirmation(
    request: Removal,
    cancel: () -> Unit,
    delete: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    DialogPanel("Delete ${request.name}?") {
        if (request is Removal.Group) {
            val count = request.ids.size
            val copies = if (count == 1) "1 ready copy" else "$count ready copies"
            val specials = if (request.includesSpecials) " Includes Specials." else ""
            PlayerText("$copies · ${formatBytes(request.bytes)} on this device.$specials")
            PlayerText("Transfers, watch progress and server originals stay.")
        }
        PopoverActions {
            PlayerButton(ButtonAction("Cancel", cancel, cue = Cue.Back), Modifier.focusRequester(focus))
            val bytes = (request as? Removal.Single)?.bytes
            DeleteButton(request.name, if (bytes != null) "Delete ${formatBytes(bytes)}" else "Delete", delete)
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

internal fun DownloadRow.removal() = Removal.Single(id, name, sizeBytes.takeIf { status == RowStatus.Ready })

private val DownloadRow.name: String
    get() =
        listOfNotNull(
            episode?.show,
            episode?.season?.seasonName(),
            episode?.number,
            title,
        ).joinToString(" · ")

@Composable
private fun DownloadItem(
    row: DownloadRow,
    onClick: () -> Unit,
    actions: DeleteActions,
    onUseMeteredData: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val narrow = maxWidth < 580.dp * LocalDensity.current.fontScale
        val showThumb = maxWidth >= 300.dp * LocalDensity.current.fontScale
        Column {
            actions.Row("copy:${row.id}", row.name, { row.removal() }, quiet = true) {
                WideRow(onClick = onClick, modifier = Modifier.focusRequester(focus).fillMaxWidth()) {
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
                            // With no room for the picture, the tick goes under the size.
                            if (!showThumb && row.viewing == Viewing.Watched) WatchedTick()
                            if (row.status == RowStatus.WaitingForUnmetered) {
                                PlayerText("Waiting for unmetered network", style = PlayerTheme.type.caption)
                            }
                            if (narrow) Status(row.status)
                        }
                        if (!narrow) Status(row.status)
                        when {
                            row.status == RowStatus.Ready -> PlayerIcon(PlayerIcons.Play, "Play")
                            row.status.canPause -> PlayerIcon(PlayerIcons.Pause, "Pause download")
                            row.status is RowStatus.Paused -> PlayerIcon(PlayerIcons.Play, "Resume download")
                        }
                    }
                }
            }
            if (row.status == RowStatus.WaitingForUnmetered) {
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
        if (viewing == Viewing.Watched) WatchedTick(Modifier.align(Alignment.TopEnd).padding(4.dp))
    }
}

private fun Viewing.text(): String? = (this as? Viewing.InProgress)?.let { "${time(it.leftMs + 999)} left" }

@Composable
private fun Status(status: RowStatus) {
    val text =
        when (status) {
            RowStatus.Ready -> null

            // Shown below the title so it wraps on narrow screens.
            RowStatus.WaitingForUnmetered -> null

            RowStatus.Queued -> "Queued"

            is RowStatus.Downloading -> "${(status.progress * 100).toInt()}%"

            RowStatus.Verifying -> "Checking"

            is RowStatus.Paused -> "Paused · ${(status.progress * 100).toInt()}%"

            RowStatus.CardRemoved -> "Card removed"

            is RowStatus.Failed -> failureText(status.reason)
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

private fun failureText(reason: DownloadFailure) =
    when (reason) {
        DownloadFailure.Interrupted, DownloadFailure.Network -> "Interrupted · Retry"
        DownloadFailure.NotEnoughSpace -> "Not enough space · Retry"
        DownloadFailure.OverLimit -> "Over your limit · Retry"
        DownloadFailure.ServerRejected -> "Server refused · Retry"
        DownloadFailure.SignInRequired -> "Couldn’t sign in · Retry"
        DownloadFailure.ConversionRefused -> "Couldn’t convert · Retry"
        DownloadFailure.InvalidResponse -> "Unexpected reply · Retry"
        DownloadFailure.Storage -> "Couldn't save · Retry"
    }

/** Decimal units, as Android's storage settings show them. */
internal fun formatBytes(bytes: Long): String =
    when {
        bytes >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000 -> String.format(Locale.getDefault(), "%.0f MB", bytes / 1e6)
        else -> String.format(Locale.getDefault(), "%.0f KB", bytes / 1e3)
    }
