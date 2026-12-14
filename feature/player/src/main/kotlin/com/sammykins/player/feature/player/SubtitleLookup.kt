package com.sammykins.player.feature.player

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.ConnectivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.QrCode
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.SubtitleProvider
import com.sammykins.player.model.SubtitleSource
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.SubtitleMatch
import kotlinx.coroutines.CancellationException
import java.util.Locale

private sealed interface Lookup {
    data object Languages : Lookup

    data object Offline : Lookup

    data class Search(
        val code: String,
    ) : Lookup

    data class Failed(
        val search: Search,
    ) : Lookup

    data class Results(
        val code: String,
        val matches: List<SubtitleMatch>,
    ) : Lookup

    data class Download(
        val results: Results,
        val match: SubtitleMatch,
    ) : Lookup

    data class Unavailable(
        val download: Download,
    ) : Lookup
}

private fun language(code: String) = Locale.forLanguageTag(code).displayLanguage

private fun Title.caption(): String =
    when (val type = kind) {
        is TitleKind.Episode -> {
            listOfNotNull(type.show, type.season?.let { "S$it" }, type.episode?.let { "E$it" })
                .joinToString(" ")
        }

        is TitleKind.Movie -> {
            listOfNotNull(name, type.year).joinToString(" · ")
        }

        else -> {
            name
        }
    }

@Composable
internal fun SubtitleLookup(
    title: Title,
    server: PlexServer?,
    provider: SubtitleProvider,
    preferred: String?,
    close: () -> Unit,
    apply: suspend (SubtitleSource) -> Unit,
) {
    val network = LocalContext.current.getSystemService(ConnectivityManager::class.java)

    fun offline() = server == null || network?.activeNetwork == null
    var state by remember { mutableStateOf<Lookup>(if (offline()) Lookup.Offline else Lookup.Languages) }
    val page = state
    val back: () -> Unit = {
        when (page) {
            Lookup.Offline, Lookup.Languages -> close()
            is Lookup.Download -> state = page.results
            is Lookup.Unavailable -> state = page.download.results
            else -> state = Lookup.Languages
        }
    }
    BackHandler(onBack = back)
    val currentApply by rememberUpdatedState(apply)
    val currentClose by rememberUpdatedState(close)
    LaunchedEffect(page) {
        if (page !is Lookup.Search && page !is Lookup.Download) return@LaunchedEffect
        if (offline() || server == null) {
            state = Lookup.Offline
            return@LaunchedEffect
        }
        try {
            if (page is Lookup.Search) {
                val matches =
                    if (provider == SubtitleProvider.Stremio) {
                        server.stremioSubtitles(title, page.code)
                    } else {
                        server.findSubtitles(title.id, page.code)
                    }
                state = Lookup.Results(page.code, matches)
            } else if (page is Lookup.Download) {
                currentApply(page.match.download())
                currentClose()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state =
                when {
                    offline() -> Lookup.Offline
                    page is Lookup.Search -> Lookup.Failed(page)
                    else -> Lookup.Unavailable(page as Lookup.Download)
                }
        }
    }
    LookupPanel(title, provider, preferred, page, back) { state = it }
}

@Composable
private fun LookupPanel(
    title: Title,
    configured: SubtitleProvider,
    preferred: String?,
    page: Lookup,
    back: () -> Unit,
    open: (Lookup) -> Unit,
) {
    val provider = if (configured.browser) SubtitleProvider.Plex else configured
    val first = remember { FocusRequester() }
    val heading = if (page is Lookup.Results) "${language(page.code)} subtitles" else "Find subtitles"
    PlayerPanel(
        heading,
        back,
        Modifier.onPreviewKeyEvent {
            if (it.key != Key.DirectionLeft) return@onPreviewKeyEvent false
            if (it.type == KeyEventType.KeyDown) back()
            true
        },
    ) {
        @Composable
        fun Note(text: String) =
            PlayerText(
                text,
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = PlayerTheme.type.caption,
                color = PlayerTheme.colors.onSurfaceVariant,
            )

        @Composable
        fun Action(
            label: String,
            focus: Boolean = true,
            detail: String? = null,
            click: () -> Unit,
        ) {
            ChoiceRow(label, detail, false, click, if (focus) Modifier.focusRequester(first) else Modifier)
        }
        Note(title.caption())
        key(page) {
            when (page) {
                Lookup.Languages -> {
                    if (configured.browser) BrowserSearch(configured, title)
                    Note(provider.label)
                    val codes =
                        remember(preferred) {
                            listOfNotNull(preferred, Locale.getDefault().language, "en", "fr", "ja", "es")
                                .filter { it in LanguagePreferences.languages }
                                .distinct()
                        }
                    codes.forEachIndexed { i, code -> Action(language(code), i == 0) { open(Lookup.Search(code)) } }
                    var more by remember { mutableStateOf(false) }
                    Action("More languages", false) { more = true }
                    if (more) {
                        PlayerDialog(onDismissRequest = { more = false }) {
                            val all = remember { LanguagePreferences.languages.sortedBy(::language) }
                            ChoiceMenu("Language", all, codes.first(), ::language) { open(Lookup.Search(it)) }
                        }
                    }
                }

                Lookup.Offline -> {
                    Note("You’re offline.")
                    Action("Back to tracks", click = back)
                }

                is Lookup.Search, is Lookup.Download -> {
                    Note(if (page is Lookup.Search) "Searching ${provider.label}…" else "Getting subtitles…")
                    Action("Cancel", click = back)
                }

                is Lookup.Failed -> {
                    Note("Couldn’t search ${provider.label}.")
                    Action("Try again") { open(page.search) }
                    Action("Change language", false, click = back)
                }

                is Lookup.Unavailable -> {
                    Note("Couldn’t load this subtitle.")
                    Action("Other results", click = back)
                    Action("Try again", false) { open(page.download) }
                }

                is Lookup.Results -> {
                    if (page.matches.isEmpty()) {
                        Note("No matches in ${language(page.code)}.")
                    } else {
                        val source = page.matches.first().provider ?: provider.label
                        Note(if (provider == SubtitleProvider.Plex) "$source · Saved to Plex on selection" else source)
                    }
                    page.matches.forEachIndexed { i, match ->
                        val track = match.track
                        val format = if (track.format == Sidecar.Format.Srt) "SRT" else "WebVTT"
                        val detail =
                            listOfNotNull(
                                format,
                                "SDH".takeIf { track.sdh },
                                "Forced".takeIf { track.forced },
                            )
                        Action(track.label ?: "${provider.label} ${i + 1}", i == 0, detail.joinToString(" · ")) {
                            open(Lookup.Download(page, match))
                        }
                    }
                    Action("Change language", page.matches.isEmpty(), click = back)
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
    }
}

@Composable
private fun BrowserSearch(
    provider: SubtitleProvider,
    title: Title,
) {
    val context = LocalContext.current
    val url = remember(title, provider) { provider.browserSearch(title)?.takeIf { it.length <= 1500 } }
    if (url == null) {
        PlayerText("Browser search unavailable for this title", style = PlayerTheme.type.caption)
        return
    }
    var scan by remember { mutableStateOf(false) }
    ChoiceRow("Search ${provider.label}", "Browser only", false, {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
        try {
            when (intent.resolveActivity(context.packageManager)?.packageName) {
                null, "com.android.tv.frameworkpackagestubs" -> scan = true
                else -> context.startActivity(intent)
            }
        } catch (_: ActivityNotFoundException) {
            scan = true
        } catch (_: SecurityException) {
            scan = true
        }
    })
    if (scan) {
        val done = { scan = false }
        PlayerDialog(done) { BrowserCode(url, done) }
    }
}

@Composable
private fun BrowserCode(
    url: String,
    done: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    DialogPanel("Scan to search on your phone") {
        QrCode(url, Modifier.size(200.dp))
        PlayerButton(ButtonAction("Done", done), Modifier.focusRequester(focus))
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

private class LookupExamples : PreviewParameterProvider<Lookup> {
    override val values: Sequence<Lookup> get() {
        val example = Sidecar(1, Sidecar.Format.Srt, "en", "Southern.Passage.S01E09.WEB-DL", false, false)
        val match = SubtitleMatch(example, "OpenSubtitles") { error("Preview") }
        val results = Lookup.Results("en", listOf(match))
        val download = Lookup.Download(results, match)
        val search = Lookup.Search("en")
        return sequenceOf(
            Lookup.Languages,
            search,
            results,
            download,
            Lookup.Results("en", emptyList()),
            Lookup.Offline,
            Lookup.Failed(search),
            Lookup.Unavailable(download),
        )
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun FindSubtitles(
    @PreviewParameter(LookupExamples::class) page: Lookup,
) = LookupExample(page, Input.Remote)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun TouchLookup(
    @PreviewParameter(LookupExamples::class) page: Lookup,
) = LookupExample(page, Input.Touch)

@Composable
private fun LookupExample(
    page: Lookup,
    input: Input,
) = PlayerTheme(input = input) {
    Box(Modifier.padding(16.dp)) {
        val title = Title("example", "The crossing", 0, 0, TitleKind.Episode("Southern Passage", 1, 9))
        LookupPanel(title, SubtitleProvider.SubtitleCat, "en", page, {}) {}
    }
}

@Preview(widthDp = 420, heightDp = 380)
@Composable
private fun BrowserCodePreview() = PlayerTheme { BrowserCode("https://www.subtitlecat.com/?search=Example") {} }
