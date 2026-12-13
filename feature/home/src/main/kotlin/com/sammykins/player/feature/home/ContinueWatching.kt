package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogThumbnail
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.FirstFrame
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.RatingButton
import com.sammykins.player.core.designsystem.ResumeLine
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.openingArtwork
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

private val Title.timeLeft get() = durationMs - offsetMs.coerceAtLeast(0)

internal fun Title.fits(minutes: Long) = timeLeft in 1..minutes * 60_000

/** Each press admits at least one more title. Derive the steps from this shelf, not rounded runtime labels. */
@Composable
internal fun TimeHeading(
    hub: Hub,
    minutes: Long?,
    modifier: Modifier = Modifier,
    change: (Long?) -> Unit,
) {
    val steps =
        remember(hub) {
            hub.titles
                .map { it.timeLeft }
                .filter { it > 0 }
                .map { (it - 1) / 60_000 + 1 }
                .distinct()
                .sorted()
        }
    val feedback = PlayerTheme.feedback
    val label = if (minutes == null) "Any length" else "$minutes min"
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PlayerText(hub.name, Modifier.weight(1f), style = PlayerTheme.type.shelf, maxLines = 2)
        if (steps.isNotEmpty() || minutes != null) {
            val next = { change(steps.firstOrNull { it > (minutes ?: 0) }) }
            RatingButton(
                ButtonAction(label, next, PlayerIcons.Clock, onLongClick = { change(null) }),
                Modifier.onPreviewKeyEvent {
                    if (it.key != Key.DirectionRight &&
                        (it.key != Key.DirectionLeft || minutes == null)
                    ) {
                        return@onPreviewKeyEvent false
                    }
                    if (it.type == KeyEventType.KeyDown) {
                        feedback.move(it)
                        if (it.key == Key.DirectionRight) next() else change(steps.lastOrNull { it < (minutes ?: 0) })
                    }
                    true
                },
            )
        }
    }
}

@Composable
internal fun ContinueWatching(
    titles: List<Title>,
    restore: String?,
    active: Boolean,
    cacheOnly: Boolean,
    artwork: (Artwork, Int, Int) -> String?,
    onOpen: (Title) -> Unit,
    onResume: (Title) -> Unit,
    onSelection: (String, ImageBitmap?) -> Unit,
    modifier: Modifier = Modifier,
    firstFrame: FirstFrame? = null,
    requestFocus: (() -> Unit)? = null,
) {
    var picked by rememberSaveable { mutableStateOf(restore) }
    val index = titles.indexOfFirst { it.id == picked }.coerceAtLeast(0)
    val current = titles[index]
    val url = remember(current, artwork) { current.thumbnail(true, artwork) }
    var image by remember(current.id, url) { mutableStateOf<ImageBitmap?>(null) }
    val select by rememberUpdatedState(onSelection)
    val play = remember { FocusRequester() }
    val info = remember { FocusRequester() }
    val isTouch = touch()
    val feedback = PlayerTheme.feedback
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val large = density.fontScale > 1.3f
    val reveal = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val placed by rememberUpdatedState(requestFocus)
    LaunchedEffect(focused, current.id) {
        if (focused) {
            select(current.id, image)
            val tag = "PlayerFocus"
            if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, "home")
            reveal.bringIntoView()
        }
    }
    LaunchedEffect(active, current.id, image) {
        if (active) select(current.id, image)
    }

    fun choose(title: Title) {
        if (current.id != title.id) {
            picked = title.id
            select(title.id, null)
        }
    }

    fun move(direction: Int) = choose(titles[(index + direction + titles.size) % titles.size])

    val gestures =
        if (isTouch && titles.size > 1) {
            var drag by remember { mutableFloatStateOf(0f) }
            val distance = with(density) { 36.dp.toPx() }
            Modifier.draggable(
                state = rememberDraggableState { drag += it },
                orientation = Orientation.Horizontal,
                onDragStarted = { drag = 0f },
                onDragStopped = {
                    if (kotlin.math.abs(drag) > distance) {
                        move(if (drag < 0) 1 else -1)
                        feedback.play(Cue.Move)
                    }
                },
            )
        } else {
            Modifier
        }
    val queue = remember(titles, index) { titles.drop(index + 1) + titles.take(index) }
    val open = { onOpen(current) }
    val playable = current.kind is TitleKind.Movie || current.kind is TitleKind.Episode
    val label =
        if (!playable) {
            "Details"
        } else if (current.offsetMs in 1 until current.durationMs) {
            "Resume"
        } else {
            "Play"
        }
    val primary =
        ButtonAction(
            label,
            if (playable) ({ onResume(current) }) else open,
            if (playable) PlayerIcons.Play else PlayerIcons.Info,
            primary = true,
            onLongClick = open,
            cue = if (playable) Cue.Tap else Cue.Open,
        )
    val details =
        ButtonAction("Details for ${current.heading()}", open, PlayerIcons.Info, iconOnly = true, cue = Cue.Open)
    val actions =
        when {
            !playable -> listOf(primary)
            isTouch -> listOf(details, primary)
            else -> listOf(primary, details)
        }

    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        LaunchedEffect(requestFocus != null, window) {
            if (placed != null && play.requestFocus()) placed?.invoke()
        }
        val narrow = maxWidth < 560.dp
        val book =
            isTouch && !large && maxWidth >= 630.dp &&
                window.height >= window.width * 0.92f && queue.isNotEmpty()
        val height =
            when {
                book -> 330.dp
                narrow -> 296.dp
                !isTouch -> if (maxWidth < 760.dp) 210.dp else 248.dp
                else -> (maxWidth * 0.31f).coerceIn(242.dp, 320.dp)
            } + if (large) 54.dp else 0.dp
        val width =
            when {
                book -> maxWidth * 0.425f
                narrow -> maxWidth * if (queue.isEmpty() || large) 1f else 0.91f
                large -> maxWidth * 0.73f
                else -> maxWidth * 0.58f
            }
        val shape = RoundedCornerShape(topStart = 32.dp, bottomStart = 32.dp, topEnd = 16.dp, bottomEnd = 16.dp)
        val edge = if (focused && !isTouch) Modifier.border(3.dp, PlayerTheme.colors.primary, shape) else Modifier
        Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .width(width)
                    .fillMaxHeight()
                    .bringIntoViewRequester(reveal)
                    .then(edge)
                    .clip(shape)
                    .background(PlayerTheme.colors.primaryContainer)
                    .then(gestures)
                    .onFocusChanged { focused = it.hasFocus }
                    .focusGroup()
                    .onPreviewKeyEvent {
                        val step =
                            when (it.key) {
                                Key.DirectionLeft -> -1
                                Key.DirectionRight -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                        // At the first title Left must still be able to reach a navigation rail.
                        if (queue.isEmpty() || (step < 0 && index == 0)) return@onPreviewKeyEvent false
                        if (it.type == KeyEventType.KeyDown) {
                            move(step)
                            feedback.move(it)
                        }
                        true
                    },
                contentAlignment = Alignment.BottomStart,
            ) {
                Crossfade(url, animationSpec = PlayerTheme.effects(), label = "Continue Watching") { source ->
                    CatalogThumbnail(
                        source,
                        { if (source == url) image = it },
                        Modifier.openingArtwork(firstFrame, current.id, expanded = true) { image },
                        cacheOnly = cacheOnly,
                    )
                }
                val bottom = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))
                val side = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.67f), Color.Transparent))
                Box(Modifier.fillMaxSize().background(bottom).background(side))
                val padding = if (width < 410.dp || height < 230.dp || large) 16.dp else 24.dp
                Column(Modifier.fillMaxWidth().padding(padding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        PlayerText(current.meta(), style = PlayerTheme.type.label, maxLines = 1, color = Color.White)
                        val style =
                            when {
                                large -> PlayerTheme.type.headline
                                width < 410.dp || height < 230.dp -> PlayerTheme.type.hero
                                else -> PlayerTheme.type.feature
                            }
                        PlayerText(current.heading(), style = style, color = Color.White, maxLines = 2)
                    }
                    ResumeLine(
                        current.offsetMs,
                        current.durationMs,
                        Modifier.widthIn(max = 326.dp).padding(vertical = 6.dp),
                    )
                    ButtonGroup(actions, Modifier.align(if (isTouch) Alignment.End else Alignment.Start)) { i ->
                        if (actions[i].primary) {
                            Modifier
                                .focusRequester(play)
                                .focusProperties {
                                    if (playable) down = info
                                }.semantics {
                                    contentDescription = "$label ${current.heading()}, ${current.meta()}"
                                }
                        } else {
                            Modifier.focusRequester(info).focusProperties { up = play }
                        }
                    }
                }
            }
            if (book) {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = index)
                LaunchedEffect(index) { list.animateScrollToItem((index - 1).coerceAtLeast(0)) }
                LazyColumn(
                    Modifier.weight(1f).frostedEdges(list, vertical = true),
                    state = list,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(titles, key = Title::id) { title ->
                        val here = title.id == current.id
                        val ring =
                            if (here) {
                                Modifier.border(2.dp, PlayerTheme.colors.primary, RoundedCornerShape(16.dp))
                            } else {
                                Modifier
                            }
                        WideRow(onClick = { choose(title) }, modifier = ring) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.width(86.dp).height(54.dp).clip(RoundedCornerShape(12.dp))) {
                                    CatalogThumbnail(title.thumbnail(true, artwork), {}, cacheOnly = cacheOnly)
                                }
                                QueueLabel(title)
                            }
                        }
                    }
                }
            } else if (queue.isNotEmpty() && width < this@BoxWithConstraints.maxWidth) {
                val row = rememberLazyListState()
                LaunchedEffect(current.id) { row.scrollToItem(0) }
                if (!cacheOnly) PrefetchArtwork(row) { queue.getOrNull(it)?.thumbnail(true, artwork) }
                val cardWidth = height * 0.7f
                LazyRow(
                    Modifier.weight(1f).frostedEdges(row),
                    state = row,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(queue, key = Title::id) { title ->
                        MediaCard(
                            onClick = { choose(title) },
                            modifier = Modifier.width(cardWidth).focusProperties { canFocus = isTouch },
                            aspectRatio = 0.7f,
                            cue = Cue.Move,
                        ) {
                            Box(
                                Modifier.fillMaxSize().background(PlayerTheme.colors.primaryContainer),
                                contentAlignment = Alignment.BottomStart,
                            ) {
                                CatalogThumbnail(title.thumbnail(true, artwork), {}, cacheOnly = cacheOnly)
                                Box(
                                    Modifier.fillMaxSize().background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.95f)),
                                        ),
                                    ),
                                )
                                QueueLabel(title, Modifier.padding(14.dp), Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueLabel(
    title: Title,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        PlayerText(title.heading(), style = PlayerTheme.type.title, color = color, maxLines = 2)
        val remaining =
            if (title.offsetMs in
                1 until title.durationMs
            ) {
                "${time(title.timeLeft + 999)} left"
            } else {
                title.meta()
            }
        PlayerText(remaining, style = PlayerTheme.type.caption, color = color, maxLines = 2)
        if (title.offsetMs in 1 until title.durationMs) MediaProgress(title.offsetMs.toFloat() / title.durationMs)
    }
}
