package com.sammykins.player.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ArrangeList
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ChoiceGroup
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ToggleRow
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.requestAnnouncedFocus
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.LibraryView

/** The Home shelves dialog. [jellyfin] libraries choose their own order, and Jellyfin has no Watchlist. */
@Composable
fun HomeSettings(
    preferences: HomePreferences,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    jellyfin: Boolean = false,
) = HomeSettings(preferences, onClose, jellyfin, null, modifier)

@Composable
internal fun HomeSettings(
    preferences: HomePreferences,
    onClose: () -> Unit,
    jellyfin: Boolean,
    initial: String?,
    modifier: Modifier = Modifier,
) {
    val layout = preferences.layout
    val names = preferences.names
    val ids = layout.ordered(names.keys).filter { !jellyfin || it != WATCHLIST }
    var open by remember { mutableStateOf(initial) }
    var undo by remember { mutableStateOf<HomeLayout?>(null) }
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val feedback = PlayerTheme.feedback
    var unpinned by remember { mutableIntStateOf(0) }

    fun update(next: HomeLayout) {
        undo = null
        preferences.update(next)
    }

    fun change(next: Shelf) =
        preferences.layout.let { now -> update(now.copy(shelves = now.shelves + (next.id to next))) }

    BackHandler(open != null && !touch()) {
        feedback.play(Cue.Back)
        focus.requestFocus()
        open = null
    }
    Panel(modifier.keepHeight()) {
        Column(Modifier.padding(if (touch()) 8.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PlayerButton(ButtonAction("Back", onClose, PlayerIcons.Back, iconOnly = true, cue = Cue.Back))
                PlayerText("Home shelves", Modifier.weight(1f), style = PlayerTheme.type.headline)
                val before = undo
                if (before != null || layout != layout.cleared()) {
                    // One button, so the remote stays on it when it changes.
                    ToolbarButton(
                        if (before == null) PlayerIcons.StartOver else PlayerIcons.Undo,
                        null,
                        {
                            update(before ?: layout.cleared())
                            if (before == null) undo = layout
                            open = null
                        },
                        contentDescription = if (before == null) "Reset Home shelves" else "Undo reset",
                    )
                }
            }
            Column(
                // Room for the glow around a focused row.
                Modifier.panelScroll(scroll).padding(focusRoom / 2),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!jellyfin) {
                    ToggleRow("Watchlist in menu", layout.menu, { update(layout.copy(menu = !layout.menu)) })
                }
                ArrangeList(
                    ids = ids,
                    name = names::getValue,
                    open = open,
                    onOpen = { id ->
                        val shelf = layout.shelf(id)
                        if (!shelf.visible) change(shelf.copy(visible = true))
                        // Channels have one card shape, and the guide chooses them.
                        open = id.takeIf { open != id && id != LIVE_TV }
                    },
                    onClose = { open = null },
                    onArrange = { update(preferences.layout.arranged(it)) },
                    scroll = scroll,
                    focus = focus,
                    label = { id ->
                        val shelf = layout.shelf(id)
                        val order =
                            layout.views.find { it.id == id }?.label
                                ?: shelf.order.label.takeIf { jellyfin && shelf.isLibrary }
                        ShelfLabel(
                            names.getValue(id),
                            order,
                            shelf.wide,
                            if (id == LIVE_TV) null else names.keys.indexOf(id),
                            Modifier.alpha(if (shelf.visible) 1f else 0.5f),
                        )
                    },
                    action = { id ->
                        val shelf = layout.shelf(id)
                        ToolbarButton(
                            if (shelf.visible) PlayerIcons.ShowPassword else PlayerIcons.HidePassword,
                            null,
                            {
                                if (open == id) open = null
                                change(shelf.copy(visible = !shelf.visible))
                            },
                            Modifier.semantics { toggleableState = ToggleableState(shelf.visible) },
                            contentDescription = "Show ${names.getValue(id)}",
                            cue = Cue.Tap,
                        )
                    },
                    options = { id ->
                        val shelf = layout.shelf(id)
                        val view = layout.views.find { it.id == id }
                        val unpin = {
                            open = null
                            undo = null
                            unpinned++
                            view?.let(preferences::toggleOnHome)
                            Unit
                        }
                        ShelfOptions(shelf, jellyfin && shelf.isLibrary, unpin.takeIf { view != null }, ::change)
                    },
                )
            }
        }
    }
    val remote = showsFocus()
    LaunchedEffect(unpinned) { if (remote) focus.requestAnnouncedFocus() }
}

/** Grows with its content but never shrinks, so closing a row can't move the dialog under a finger. */
@Composable
private fun Modifier.keepHeight(): Modifier {
    // Not state: writing it while measuring would measure again.
    val tallest = remember { intArrayOf(0) }
    return layout { measurable, constraints ->
        val panel = measurable.measure(constraints.copy(minHeight = constraints.constrainHeight(tallest[0])))
        tallest[0] = maxOf(tallest[0], panel.height)
        layout(panel.width, panel.height) { panel.place(0, 0) }
    }
}

private val Shelf.isLibrary get() =
    id != CONTINUE_WATCHING && id != NEXT_UP && id != SUGGESTED && id != WATCHLIST &&
        id != LIVE_TV && !id.startsWith(LibraryView.PREFIX)

private val ShelfOrder.icon: ImageVector
    get() =
        when (this) {
            ShelfOrder.Added -> PlayerIcons.Added
            ShelfOrder.Released -> PlayerIcons.Released
            ShelfOrder.Unwatched -> PlayerIcons.NotWatched
            ShelfOrder.Title -> PlayerIcons.Alphabet
        }

/** [library] is a Jellyfin library, which has an order. Home reads 20 titles at most of one, or of a pinned view. */
@Composable
private fun ShelfOptions(
    shelf: Shelf,
    library: Boolean,
    unpin: (() -> Unit)?,
    change: (Shelf) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val remote = showsFocus()
    if (menu) {
        val feedback = PlayerTheme.feedback
        BackHandler {
            feedback.play(Cue.Back)
            menu = false
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ShelfOrder.entries.forEach { order ->
                val selected = order == shelf.order
                ChoiceRow(
                    order.label,
                    null,
                    selected,
                    {
                        menu = false
                        change(shelf.copy(order = order))
                    },
                    if (selected) Modifier.focusRequester(focus) else Modifier,
                    order.icon,
                )
            }
        }
        LaunchedEffect(Unit) {
            chosen = true
            if (remote) focus.requestAnnouncedFocus()
        }
        return
    }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (library) {
            WideRow(
                { menu = true },
                Modifier.fillMaxWidth().focusRequester(focus).semantics {
                    contentDescription = "Order"
                    stateDescription = shelf.order.label
                },
                verticalPadding = 12.dp,
                cue = Cue.Open,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PlayerIcon(shelf.order.icon, null, Modifier.size(22.dp))
                    PlayerText(shelf.order.label, Modifier.weight(1f), style = PlayerTheme.type.label)
                    PlayerIcon(PlayerIcons.Chevron, null, Modifier.size(20.dp).rotate(90f))
                }
            }
            LaunchedEffect(Unit) { if (chosen && remote) focus.requestAnnouncedFocus() }
        }
        ChoiceGroup(listOf(true, false), shelf.wide, { if (it) "Wide" else "Posters" }, {
            change(shelf.copy(wide = it))
        }) { wide -> PlayerIcon(if (wide) PlayerIcons.Wide else PlayerIcons.Poster, null, Modifier.size(24.dp)) }
        val counts = if (library || unpin != null) limits.filterNotNull() else limits
        ChoiceGroup(counts, shelf.limit ?: counts.last(), { if (it == null) "All titles" else "$it titles" }, {
            change(shelf.copy(limit = it))
        }) { PlayerText(it?.toString() ?: "All", style = PlayerTheme.type.label) }
        if (unpin != null) ToolbarButton(PlayerIcons.Pin, "Unpin", unpin, cue = Cue.Tap)
    }
}

private val samples =
    listOf(
        R.drawable.shelf_0,
        R.drawable.shelf_1,
        R.drawable.shelf_2,
        R.drawable.shelf_3,
        R.drawable.shelf_4,
        R.drawable.shelf_5,
    )

/** The pictures show the card shape. They start at [first], so neighbours differ. Live TV has none. */
@Composable
private fun ShelfLabel(
    name: String,
    order: String?,
    wide: Boolean,
    first: Int?,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        // The name comes first: on a narrow phone or in large text the pictures shrink, then go.
        val room = maxWidth / LocalDensity.current.fontScale
        val pictures =
            if (room < 150.dp) {
                0.dp
            } else if (room < 260.dp) {
                60.dp
            } else {
                92.dp
            }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (first == null) {
                Box(Modifier.width(pictures).height(44.dp), contentAlignment = Alignment.Center) {
                    PlayerIcon(PlayerIcons.LiveTv, null, Modifier.size(28.dp))
                }
            } else if (pictures > 0.dp) {
                Row(
                    Modifier
                        .width(pictures)
                        .height(44.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .wrapContentWidth(Alignment.Start, true),
                    Arrangement.spacedBy(4.dp),
                    Alignment.CenterVertically,
                ) {
                    val size = if (wide) DpSize(58.dp, 33.dp) else DpSize(28.dp, 42.dp)
                    repeat(if (wide) 2 else 3) { index ->
                        Image(
                            painterResource(samples[(first + index) % samples.size]),
                            null,
                            Modifier.requiredSize(size).clip(RoundedCornerShape(5.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
            Column {
                PlayerText(name, style = PlayerTheme.type.bodyLarge, maxLines = 3)
                if (order != null) PlayerText(order, style = PlayerTheme.type.caption)
            }
        }
    }
}
