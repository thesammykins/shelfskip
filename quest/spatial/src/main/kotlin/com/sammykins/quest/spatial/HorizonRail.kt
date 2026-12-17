package com.sammykins.quest.spatial

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import metavrx.layout.window.compose.LocalPromoted
import metavrx.layout.window.compose.SpatialWindow
import metavrx.layout.window.compose.layout.WindowAnchor
import metavrx.layout.window.compose.layout.WindowModifier
import metavrx.layout.window.compose.layout.anchor
import metavrx.layout.window.compose.layout.size
import metavrx.layout.window.compose.state.WindowFallback
import metavrx.uiset.compose.Icon
import metavrx.uiset.compose.button.Button
import metavrx.uiset.compose.button.ButtonStyle
import metavrx.uiset.compose.theme.UiSetTheme

@Composable
internal fun HorizonRail(
    tabs: List<NavDestination>,
    selected: ImageVector?,
    onSelect: (Int) -> Unit,
    onBack: (() -> Unit)?,
    inline: Boolean = false,
) {
    val compact =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width
                .toDp() < 600.dp
        }
    if (inline) return Rail(tabs, selected, onSelect, onBack, compact)
    SpatialWindow(
        key = "navigation",
        modifier = WindowModifier.size(112.dp, 640.dp).anchor(WindowAnchor.Start),
        fallbackStrategy = WindowFallback.Inline,
    ) {
        Rail(tabs, selected, onSelect, onBack, compact && !LocalPromoted.current)
    }
}

@Composable
private fun Rail(
    tabs: List<NavDestination>,
    selected: ImageVector?,
    onSelect: (Int) -> Unit,
    onBack: (() -> Unit)?,
    compact: Boolean,
) {
    Column(
        Modifier
            .width(if (compact) 76.dp else 112.dp)
            .fillMaxHeight()
            .background(Color(0xff14171e))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (onBack != null) RailButton("Back", PlayerIcons.Back, false, compact, onBack)
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tabs.forEachIndexed { index, tab ->
                RailButton(tab.label, tab.icon, tab.icon == selected, compact) { onSelect(index) }
            }
        }
    }
}

@Composable
private fun RailButton(
    label: String,
    icon: ImageVector,
    active: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(if (compact) 60.dp else 72.dp).semantics { selected = active },
        style = if (active) ButtonStyle.Secondary else ButtonStyle.Borderless,
        expanded = true,
        shape = RoundedCornerShape(20.dp),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, if (compact) label else null)
            if (!compact) {
                BasicText(
                    label,
                    style = TextStyle(Color(0xffedf1fa), 15.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Preview(widthDp = 112, heightDp = 400)
@Preview(widthDp = 76, heightDp = 332)
@Composable
private fun RailPreview() {
    UiSetTheme {
        Rail(
            listOf(
                NavDestination("Home", PlayerIcons.Home),
                NavDestination("Library", PlayerIcons.Library),
                NavDestination("Downloads", PlayerIcons.Download),
                NavDestination("Settings", PlayerIcons.Settings),
            ),
            PlayerIcons.Library,
            {},
            {},
            with(LocalDensity.current) {
                LocalWindowInfo.current.containerSize.width
                    .toDp() < 112.dp
            },
        )
    }
}
