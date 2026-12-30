package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.sammykins.player.model.ServerStatus

// One focus owner per scene, as on the D-pad.

private const val TV = "id:tv_1080p"

/** Stand-in poster colours: warm, cool and green, so the scheme visibly follows the seed. */
private val PreviewSeeds = listOf(Color(0xFFC4572A), Color(0xFF2A6FC4), Color(0xFF3E8E4F))

class ProfileProvider : PreviewParameterProvider<DisplayProfile> {
    override val values = DisplayProfile.entries.asSequence()
}

data class PreviewScene(
    val profile: DisplayProfile,
    val layout: Layout,
)

class SceneProvider : PreviewParameterProvider<PreviewScene> {
    override val values =
        DisplayProfile.entries.asSequence().flatMap { profile -> Layout.entries.map { PreviewScene(profile, it) } }
}

internal data class PreviewLook(
    val profile: DisplayProfile,
    val theme: PanelTheme,
)

internal class LookProvider : PreviewParameterProvider<PreviewLook> {
    override val values =
        DisplayProfile.entries.asSequence().flatMap { profile ->
            PanelTheme.entries.map { PreviewLook(profile, it) }
        }
}

@Preview(widthDp = 320, heightDp = 420, fontScale = 2f)
@Preview(widthDp = 480, heightDp = 260)
@Composable
private fun CheckRowFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        val focus = remember { FocusRequester() }
        PlayerBackground {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CheckRow("Rae Whitaker", checked = true, {}, Modifier.focusRequester(focus))
                CheckRow("Mika Ainsworth-Patel (living room)", checked = true, {})
                CheckRow("Noor", checked = false, {})
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Preview(widthDp = 320, heightDp = 340, fontScale = 1.6f)
@Composable
private fun ResultRowFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        val focus = remember { FocusRequester() }
        PlayerBackground {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                CatalogPoster(
                    "After the Signal",
                    "2025",
                    null,
                    {},
                    focusModifier = Modifier.focusRequester(focus),
                    asRow = true,
                    rowPoster = listPoster,
                    unwatchedEpisodes = 38,
                    progress = 0.6f,
                )
                CatalogPoster("Signal Fire", "Movie · 2023", null, {}, asRow = true)
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Preview(widthDp = 320, heightDp = 310)
@Composable
private fun LibraryPosterFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        val focus = remember { FocusRequester() }
        PlayerBackground {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CatalogPoster(
                    "Quiet Hours",
                    "2025",
                    null,
                    {},
                    Modifier.weight(1f),
                    focusModifier = Modifier.focusRequester(focus),
                    unwatchedEpisodes = 4,
                    progress = 0.6f,
                )
                CatalogPoster("Night Current", "2024", null, {}, Modifier.weight(1f), unwatchedEpisodes = 138)
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Preview(widthDp = 360, heightDp = 520)
@Preview(widthDp = 840, heightDp = 360)
@Composable
private fun CastPlayerPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme, input = Input.Touch) {
        CastPlayer("Living room", "Southern Passage", 6_240_000, 1_927_000, true, {
        }, {}, {}, {}, quality = "Original", changeQuality = {})
    }
}

@Preview(device = TV)
@Composable
private fun ConnectionPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        Connecting("Living room")
    }
}

@Preview(device = TV)
@Preview(widthDp = 411, heightDp = 860)
@Composable
private fun SetupPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    val phone = LocalWindowInfo.current.containerSize.run { width < height }
    PlayerTheme(look.profile, panelTheme = look.theme, input = if (phone) Input.Touch else Input.Remote) {
        val wall =
            remember {
                SetupWall().apply {
                    offer(listOf(List(17) { "$it" }), complete = true, room = 17)
                    tiles.take(11).forEachIndexed { index, tile ->
                        val image = ImageBitmap(2, 3)
                        Canvas(image).drawRect(
                            0f,
                            0f,
                            2f,
                            3f,
                            Paint().apply { color = PreviewSeeds[index % PreviewSeeds.size] },
                        )
                        tile.image = image
                        tile.settled = true
                    }
                }
            }
        ArrivalScreen(
            "Living room",
            landing = null,
            wall = wall,
            posters = { SetupPosters(wall, emptyList(), complete = true, cacheOnly = false) },
        ) { 0f }
    }
}

@Preview(widthDp = 640, heightDp = 220)
@Composable
private fun ServerFocusPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        PlayerBackground {
            Box(Modifier.padding(24.dp)) {
                val names = mapOf("a" to "Studio 1", "b" to "Studio 2")
                ServerPicker(ServerFilter(names, "a", {}, mapOf("a" to ServerStatus.NotResponding), {}, false, false))
            }
        }
    }
}

/** Give a dialog body the loose constraints it gets in its own window. */
@Composable
fun DialogPreview(
    modifier: Modifier = Modifier,
    profile: DisplayProfile = DisplayProfile.Tv,
    input: Input = Input.Remote,
    panelTheme: PanelTheme = PanelTheme.Material,
    content: @Composable () -> Unit,
) {
    PlayerTheme(profile, input = input, panelTheme = panelTheme) {
        PlayerBackground(modifier) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Popover(content = content) }
        }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun MenuFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) = DialogPreview(profile = look.profile, panelTheme = look.theme) { LanguagesPreview() }

@Preview(widthDp = 320, heightDp = 400, fontScale = 1.6f)
@Preview(widthDp = 1024, heightDp = 700)
@Composable
private fun TouchMenu() = DialogPreview(input = Input.Touch) { LanguagesPreview() }

@Preview(widthDp = 960, heightDp = 540)
@Preview(widthDp = 640, heightDp = 360, fontScale = 1.6f)
@Composable
private fun LongLanguage() =
    DialogPreview {
        val language = "Chinese (Traditional, Hong Kong)"
        ChoiceMenu("Subtitle language", listOf(language, "English", "Portuguese (Brazil)"), language, { it }) {}
    }

/** The surface a pop-up slides in on, where it comes to rest. */
@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun CornerFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) = PlayerTheme(look.profile, panelTheme = look.theme) { CornerScene() }

@Preview(widthDp = 840, heightDp = 870)
@Preview(widthDp = 840, heightDp = 870, fontScale = 2f)
@Composable
private fun CornerTouch() = PlayerTheme(input = Input.Touch) { CornerScene() }

@Composable
private fun CornerScene() =
    PlayerBackground {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
            PopoverPanel(sheet = false) {
                val sorts = listOf("Title", "Added", "Released", "Rating")
                ChoiceMenu("Sort by", sorts, "Added", { it }) {}
            }
        }
    }

@Composable
private fun LanguagesPreview() {
    ChoiceMenu(
        "Subtitle language",
        listOf(
            "Arabic",
            "Chinese",
            "Dutch",
            "English",
            "French",
            "German",
            "Hindi",
            "Italian",
            "Japanese",
            "Korean",
            "Portuguese (Brazil)",
            "Spanish",
        ),
        "English",
        { it },
        choose = {},
    )
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ArrangeFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        PlayerBackground {
            val focus = remember { FocusRequester() }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Popover {
                    Panel {
                        val scroll = rememberScrollState()
                        Column(Modifier.panelScroll(scroll).padding(16.dp)) {
                            ArrangeList(
                                ids = listOf("Films", "Shows", "Kids"),
                                name = { it },
                                open = "Shows",
                                onOpen = {},
                                onClose = {},
                                onArrange = {},
                                scroll = scroll,
                                focus = focus,
                                label = { PlayerText(it, style = PlayerTheme.type.bodyLarge) },
                                action = { ToolbarButton(PlayerIcons.ShowPassword, null, {}) },
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ChoiceRow("Unwatched", null, true, {}, icon = PlayerIcons.NotWatched)
                                    ChoiceGroup(listOf(5, 10), 10, { "$it titles" }, {}) {
                                        PlayerText("$it", style = PlayerTheme.type.label)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

@Preview(widthDp = 360, heightDp = 88)
@Composable
private fun RatingFocus(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        val focus = remember { FocusRequester() }
        Row(Modifier.fillMaxSize().background(PlayerTheme.colors.surface).padding(20.dp)) {
            RatingButton(ButtonAction("7.8", {}, PlayerIcons.Info))
            RatingButton(ButtonAction("91%", {}, PlayerIcons.Info), Modifier.focusRequester(focus))
            RatingButton(ButtonAction("Fans 85%", {}, PlayerIcons.Info))
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

private data class ShellScene(
    val look: PreviewLook,
    val layout: Layout,
)

private class ShellProvider : PreviewParameterProvider<ShellScene> {
    override val values = LookProvider().values.flatMap { look -> Layout.entries.map { ShellScene(look, it) } }
}

/** The same sharp artwork crosses each panel. The video example never registers a blur source. */
@Preview(widthDp = 680, heightDp = 260)
@Composable
private fun PanelFinishPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Row(
        Modifier.fillMaxSize().background(Color(0xff141419)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf("Material", "Glass", "Tinted", "Solid").forEach { finish ->
            val theme = if (finish == "Material") PanelTheme.Material else PanelTheme.Glass
            val over = if (finish == "Tinted" || finish == "Solid") PanelOver.Video else PanelOver.Artwork
            Box(Modifier.weight(1f)) {
                PlayerTheme(
                    profile = profile,
                    panelTheme = theme,
                    reduceTransparency = finish == "Solid",
                ) {
                    val source = if (finish == "Glass") remember { GlassSource.Still() } else null
                    CompositionLocalProvider(LocalGlassSource provides source) {
                        Box(Modifier.fillMaxSize()) {
                            Box(
                                Modifier.fillMaxSize().artworkSource().background(
                                    Brush.linearGradient(
                                        0f to Color(0xff203a58),
                                        0.48f to Color(0xffebb087),
                                        0.481f to Color(0xff294259),
                                        0.55f to Color(0xff608898),
                                        0.551f to Color(0xffc18d77),
                                        1f to Color(0xff423756),
                                    ),
                                ),
                            )
                            Panel(
                                Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 8.dp),
                                over = over,
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    PlayerText(finish, style = PlayerTheme.type.title)
                                    PlayerText("Resume", style = PlayerTheme.type.body)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FakeArtwork(seed: Color) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.linearGradient(listOf(seed, seed.copy(red = seed.blue, blue = seed.red), Color(0xFF101014))),
        ),
    )
}

val PreviewDestinations =
    listOf(
        NavDestination("Home", PlayerIcons.Home),
        NavDestination("Library", PlayerIcons.Library),
        NavDestination("Search", PlayerIcons.Search),
        NavDestination("Downloads", PlayerIcons.Download),
        NavDestination("Profiles", PlayerIcons.Account),
        NavDestination("Settings", PlayerIcons.Settings),
    )

@Preview(widthDp = 360, heightDp = 400, fontScale = 1.6f)
@Composable
private fun MoreTouchPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme, input = Input.Touch) {
        Panel(level = PanelLevel.High) {
            MoreRows(
                listOf(
                    NavDestination("Live TV", PlayerIcons.LiveTv, pinned = true, onPin = {}),
                    NavDestination("Downloads", PlayerIcons.Download),
                    NavDestination("Watchlist", PlayerIcons.Bookmark),
                    NavDestination("Profiles", PlayerIcons.Account),
                    NavDestination("Party · 4", PlayerIcons.Party),
                    NavDestination("Settings", PlayerIcons.Settings),
                ),
                selected = 0,
                onSelect = {},
            )
        }
    }
}

@Preview(widthDp = 380, heightDp = 480)
@Composable
private fun MoreRemotePreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(look.profile, panelTheme = look.theme) {
        Panel(Modifier.fillMaxSize(), level = PanelLevel.High) {
            MoreRows(
                listOf(
                    NavDestination("Live TV", PlayerIcons.LiveTv, onPin = {}),
                    NavDestination("Downloads", PlayerIcons.Download),
                    NavDestination("Profiles", PlayerIcons.Account),
                    NavDestination("Settings", PlayerIcons.Settings),
                ),
                selected = 3,
                onSelect = {},
            )
        }
    }
}

@Composable
private fun DetailActions(focus: FocusRequester) {
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ButtonGroup(
            listOf(
                ButtonAction("Resume", {}, PlayerIcons.Play, primary = true),
                ButtonAction("Watch Together", {}, PlayerIcons.Party, revealLabelOnFocus = true),
                ButtonAction("Downloading", {}, PlayerIcons.Download, iconOnly = true, progress = 0.64f),
                ButtonAction("More", {}),
            ),
            actionModifier = { if (it == 1) Modifier.focusRequester(focus) else Modifier },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip("Unwatched", selected = true, onClick = {})
            FilterChip("Downloaded", selected = false, onClick = {})
        }
    }
}

@Preview(device = TV)
@Composable
private fun ComponentsPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    val profile = look.profile
    PlayerTheme(profile = profile, panelTheme = look.theme) {
        PosterTheme(seed = PreviewSeeds[0]) {
            PlayerBackground {
                val focus = remember { FocusRequester() }
                Row(
                    Modifier.padding(horizontal = profile.safeHorizontal, vertical = profile.safeVertical),
                    horizontalArrangement = Arrangement.spacedBy(40.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        PlayerText("Components", style = PlayerTheme.type.headline)
                        DetailActions(focus)
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            PlayToggle(playing = false, onToggle = {})
                            PlayToggle(playing = true, onToggle = {})
                            Loading()
                            Avatar("S")
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Panel(Modifier.width(300.dp)) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                PlayerText("Downloading · 4.2 of 61 GB", style = PlayerTheme.type.title)
                                MediaProgress(4.2f / 61, active = true)
                                ResumeLine(1_800_000L, 2_640_000L)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            PreviewSeeds.forEach { seed ->
                                MediaCard(onClick = {}, Modifier.width(72.dp)) { FakeArtwork(seed) }
                            }
                        }
                        WideRow(onClick = {}, Modifier.width(300.dp)) { PlayerText("Episode 1 · Pilot") }
                    }
                }
            }
        }
    }
}

/** Every format's badge, as Details shows them under a title. */
@Preview(widthDp = 960, heightDp = 180)
@Composable
private fun FormatBadgesPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(profile = look.profile, panelTheme = look.theme) {
        PosterTheme(seed = PreviewSeeds[0]) {
            PlayerBackground {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    listOf(FormatLogo.entries.take(5), FormatLogo.entries.drop(5)).forEach { logos ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            logos.forEach { FormatBadge(it) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FormatBadge(FormatLogo.Uhd)
                        FormatBadge(FormatLogo.DolbyVision)
                        FormatBadge(FormatLogo.DolbyAtmos)
                        FormatBadge("AAC")
                    }
                }
            }
        }
    }
}

/** Focus on a card and a row, which the components preview leaves unfocused. */
@Preview(device = TV)
@Composable
private fun CardFocusPreview() {
    PlayerTheme {
        PosterTheme(seed = PreviewSeeds[1]) {
            PlayerBackground {
                val card = remember { FocusRequester() }
                LaunchedEffect(Unit) { card.requestFocus() }
                Row(Modifier.padding(64.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    MediaCard(
                        onClick = {},
                        Modifier.width(160.dp).focusRequester(card),
                    ) { FakeArtwork(PreviewSeeds[1]) }
                    MediaCard(onClick = {}, Modifier.width(160.dp)) { FakeArtwork(PreviewSeeds[2]) }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        WideRow(onClick = {}, Modifier.width(360.dp)) { PlayerText("Episode 1 · Pilot") }
                        PlayToggle(playing = true, onToggle = {})
                    }
                }
            }
        }
    }
}

/** One scheme per poster: the same panel and buttons under three seeds. */
@Preview(device = TV)
@Composable
private fun PosterSchemesPreview() {
    PlayerTheme {
        PlayerBackground {
            Row(Modifier.padding(48.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                PreviewSeeds.forEach { seed ->
                    PosterTheme(seed = seed) {
                        Panel(Modifier.width(260.dp)) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                PlayerText("Title", style = PlayerTheme.type.headline)
                                PlayerText("Body text on the panel", color = PlayerTheme.colors.onSurfaceVariant)
                                PlayerButton(ButtonAction("Play", {}, PlayerIcons.Play, primary = true))
                                FilterChip("Unwatched", selected = true, onClick = {})
                            }
                        }
                    }
                }
            }
        }
    }
}

@Preview(device = TV)
@Composable
private fun HomeShellPreview(
    @PreviewParameter(ShellProvider::class) scene: ShellScene,
) {
    PlayerTheme(profile = scene.look.profile, layout = scene.layout, panelTheme = scene.look.theme) {
        PosterTheme(seed = PreviewSeeds[0]) {
            val focus = remember { FocusRequester() }
            ScreenShell(
                destinations = PreviewDestinations,
                selected = 0,
                onSelect = {},
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PlayerText("A Title", style = PlayerTheme.type.hero)
                        PlayerText("2024 · 2 h 14 min · 4K · Dolby Vision · Dolby Atmos")
                        DetailActions(focus)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            repeat(
                                6,
                            ) { MediaCard(onClick = {}, Modifier.width(72.dp)) { FakeArtwork(PreviewSeeds[it % 3]) } }
                        }
                    }
                },
            )
        }
    }
}

@Preview(widthDp = 840, heightDp = 390)
@Composable
private fun PlayerBackPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) {
    PlayerTheme(profile = look.profile, panelTheme = look.theme, input = Input.Touch) {
        Box(Modifier.fillMaxSize()) {
            FakeArtwork(PreviewSeeds[1])
            PlaybackBackHint(BackSwipe(true, 0f), true, { 0.72f }, Modifier.padding(16.dp))
            PlaybackBackHint(BackSwipe(false, Float.MAX_VALUE), false, { 0.33f }, Modifier.padding(16.dp))
        }
    }
}

@Preview(device = TV)
@Composable
private fun PlayerShellPreview(
    @PreviewParameter(ShellProvider::class) scene: ShellScene,
) {
    PlayerTheme(profile = scene.look.profile, layout = scene.layout, panelTheme = scene.look.theme) {
        PosterTheme(seed = PreviewSeeds[1]) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            PlayerShell(
                dockVisible = true,
                video = { FakeArtwork(PreviewSeeds[1]) },
                dock = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PlayerText("A Title", style = PlayerTheme.type.headline)
                        Timeline(
                            0.35f,
                            0.35f,
                            playing = true,
                            marks = listOf(0.2f, 0.5f, 0.8f),
                            onClick = {},
                            Modifier.fillMaxWidth(),
                        )
                        PlayerToolbar(Modifier.align(Alignment.CenterHorizontally)) {
                            PlayToggle(playing = true, onToggle = {}, Modifier.focusRequester(focus).size(64.dp, 48.dp))
                            ToolbarButton(PlayerIcons.Audio, "English · TrueHD", {})
                            ToolbarButton(PlayerIcons.Subtitles, "Off", {})
                        }
                    }
                },
            )
        }
    }
}

private class RailProvider : PreviewParameterProvider<ShellScene> {
    override val values = ShellProvider().values.filter { it.layout != Layout.Backdrop }
}

/** The rail with focus in it, open to show every name and a library the viewer pinned. */
@Preview(device = TV)
@Composable
private fun RailFocusedPreview(
    @PreviewParameter(RailProvider::class) scene: ShellScene,
) {
    PlayerTheme(
        profile = scene.look.profile,
        layout = scene.layout,
        panelTheme = scene.look.theme,
        allowLiveBlur = true,
    ) {
        PosterTheme(seed = PreviewSeeds[2]) {
            // Nothing else can take focus, so launch focus lands in the rail.
            ScreenShell(
                destinations =
                    PreviewDestinations.toMutableList().apply {
                        add(3, NavDestination("Documentaries", PlayerIcons.Movies, library = "docs"))
                    },
                selected = 1,
                onSelect = {},
                content = { PlayerText("Library", style = PlayerTheme.type.hero) },
            )
        }
    }
}
