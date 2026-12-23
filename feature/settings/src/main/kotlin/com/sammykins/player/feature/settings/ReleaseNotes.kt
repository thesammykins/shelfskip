package com.sammykins.player.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.LinkText
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.QrCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** One paragraph or bullet of release notes. Each link covers [NoteLink.start] until [NoteLink.end] of [text]. */
internal data class NoteLine(
    val text: String,
    val links: List<NoteLink>,
)

internal data class NoteLink(
    val start: Int,
    val end: Int,
    val url: String,
)

internal fun noteLines(changes: String): List<NoteLine> =
    changes
        .lineSequence()
        .filter { it.isNotBlank() }
        .map { noteLine(it.removePrefix("- ")) }
        .toList()

private const val ESCAPABLE = "\\`*_{}[]()#+-.!<>"
private val bareUrl = Regex("""https://[^\s<>\[\]]+""")

/** Reads Markdown inline links, `<https://…>` and bare HTTPS addresses. Anything unsafe keeps its words, not its link. */
internal fun noteLine(source: String): NoteLine {
    val text = StringBuilder()
    val links = mutableListOf<NoteLink>()

    fun add(
        words: String,
        url: String?,
    ) {
        val start = text.length
        text.append(words)
        if (url != null && words.isNotEmpty()) links += NoteLink(start, text.length, url)
    }
    var i = 0
    while (i < source.length) {
        val c = source[i]
        if (c == '\\' && i + 1 < source.length && source[i + 1] in ESCAPABLE) {
            text.append(source[i + 1])
            i += 2
            continue
        }
        val image = source.startsWith("![", i)
        if (c == '[' || image) {
            val open = if (image) i + 1 else i
            val close = source.indexOf(']', open)
            val end = if (close >= 0 && source.startsWith("](", close)) destinationEnd(source, close + 2) else -1
            val inside = if (end >= 0) source.substring(close + 2, end).trim() else ""
            // Only a quoted title may follow the address, as in [a](https://… "title").
            val title = inside.substringAfter(' ', "").trimStart()
            if (end >= 0 && (title.isEmpty() || title[0] in "\"'(")) {
                val label = noteLine(source.substring(open + 1, close)).text
                val destination = inside.substringBefore(' ').removeSurrounding("<", ">")
                add(label, if (image) null else safeUrl(destination))
                i = end + 1
                continue
            }
        }
        if (c == '<') {
            val close = source.indexOf('>', i)
            val url = if (close > 0) safeUrl(source.substring(i + 1, close)) else null
            if (url != null) {
                add(url, url)
                i = close + 1
                continue
            }
        }
        if (source.startsWith("https://", i) && (i == 0 || !source[i - 1].isLetterOrDigit())) {
            val url = trimTrailing(bareUrl.matchAt(source, i)!!.value)
            add(url, safeUrl(url))
            i += url.length
            continue
        }
        text.append(c)
        i++
    }
    return NoteLine(text.toString(), links)
}

/** The index of the `)` that closes a link's destination, allowing balanced brackets inside it, or -1. */
private fun destinationEnd(
    source: String,
    from: Int,
): Int {
    var depth = 0
    for (i in from until source.length) {
        when (source[i]) {
            '(' -> depth++
            ')' -> if (depth == 0) return i else depth--
            '\n' -> return -1
        }
    }
    return -1
}

/** Drops sentence punctuation and an unmatched `)` from the end of a bare address, as GitHub does. */
private fun trimTrailing(url: String): String {
    var end = url.length
    while (end > 0) {
        val last = url[end - 1]
        val unmatched = last == ')' && url.take(end).count { it == '(' } < url.take(end).count { it == ')' }
        if (last in ".,:;!?'\"*_" || unmatched) end-- else break
    }
    return url.take(end)
}

/** Only absolute HTTPS addresses with a host and no user name, short enough to show as a QR code. */
internal fun safeUrl(url: String): String? {
    if (url.length > 1500 || url.any { it.isWhitespace() || it.isISOControl() }) return null
    val uri =
        try {
            URI(url)
        } catch (_: URISyntaxException) {
            return null
        }
    return url.takeIf {
        uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null
    }
}

private val releasePath =
    Regex("""/thesammykins/shelfskip/(?:releases/(?:tag|download)|blob|tree)/build-([1-9][0-9]*)(?:/.*)?""")

/** The build a link points into, for links to this project's numbered releases and their files. */
internal fun linkedBuild(url: String): Int? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (!uri.host.equals("github.com", ignoreCase = true)) return null
    return releasePath
        .matchEntire(uri.rawPath.orEmpty())
        ?.groupValues
        ?.get(1)
        ?.toIntOrNull()
}

/** False only when GitHub says the page doesn't exist, as for a release that isn't out yet. */
internal suspend fun isPublished(url: String): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val connection = URL(url).openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "HEAD"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.setRequestProperty("User-Agent", "Shelfskip-Android")
                connection.responseCode != HttpsURLConnection.HTTP_NOT_FOUND
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(true)
    }

/** Opens [url] in a browser. False when nothing but Android TV's placeholder could open it. */
internal fun openInBrowser(
    context: Context,
    url: String,
): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    return try {
        when (intent.resolveActivity(context.packageManager)?.packageName) {
            null, "com.android.tv.frameworkpackagestubs" -> {
                false
            }

            else -> {
                context.startActivity(intent)
                true
            }
        }
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * Steers the remote through release notes: to the next link once all of it is in view, otherwise half a screen, so
 * nobody skips the words between links. The update row and the notes share it.
 */
internal class NoteReader(
    private val scroll: ScrollState,
    private val scope: CoroutineScope,
    private val fade: Float,
) {
    private val row = FocusRequester()
    private val requesters = mutableListOf<FocusRequester>()
    private val places = mutableMapOf<Int, LayoutCoordinates>()
    private var viewport: LayoutCoordinates? = null
    private var current = -1

    val rowModifier: Modifier =
        Modifier
            .focusRequester(row)
            .onFocusChanged { if (it.isFocused) current = -1 }
            .onPreviewKeyEvent(::key)

    val notesModifier: Modifier = Modifier.onGloballyPositioned { viewport = it }.onPreviewKeyEvent(::key)

    fun Modifier.link(index: Int): Modifier {
        while (requesters.size <= index) requesters += FocusRequester()
        return focusRequester(requesters[index])
            .onFocusChanged { if (it.isFocused) current = index }
            .onGloballyPositioned { places[index] = it }
    }

    /** Whether all of link [index] is in view once the notes have scrolled [by] more pixels. */
    private fun visible(
        index: Int,
        by: Float = 0f,
    ): Boolean {
        val view = viewport?.takeIf { it.isAttached } ?: return false
        val place = places[index]?.takeIf { it.isAttached } ?: return false
        val box = view.localBoundingBoxOf(place, clipBounds = false)
        // A link under a faded edge is too dim to count as in view.
        val after = scroll.value + by
        val top = if (after > 0f) fade else 0f
        val bottom = view.size.height - if (after < scroll.maxValue) fade else 0f
        return box.top - by >= top && box.bottom - by <= bottom
    }

    private fun key(event: KeyEvent): Boolean {
        val down =
            when (event.key) {
                Key.DirectionDown -> true
                Key.DirectionUp -> false
                else -> return false
            }
        if (event.type != KeyEventType.KeyDown) return false
        val count = requesters.size
        val next =
            if (down) {
                (current + 1 until count).firstOrNull { visible(it) }
            } else {
                (current - 1 downTo 0).firstOrNull { visible(it) }
            }
        if (next != null) {
            requesters[next].requestFocus()
            return true
        }
        if (if (down) scroll.canScrollForward else scroll.canScrollBackward) {
            val by = (if (down) 1 else -1) * scroll.viewportSize / 2f
            val moved = by.coerceIn(-scroll.value.toFloat(), (scroll.maxValue - scroll.value).toFloat())
            // Focus never stays on a link scrolled out of view.
            if (current >= 0 && !visible(current, moved)) row.requestFocus()
            scope.launch { scroll.scrollBy(by) }
            return true
        }
        if (!down && current >= 0) {
            row.requestFocus()
            return true
        }
        // At the end, links scrolled away above must not take focus.
        return down && count > 0
    }
}

private sealed interface LinkDialog {
    data class Scan(
        val url: String,
    ) : LinkDialog

    data class Unpublished(
        val build: Int,
    ) : LinkDialog
}

/** The notes, one paragraph or bullet each. A link opens in a browser, as a QR code without one, or not at all if unpublished. */
@Composable
internal fun ReleaseNotes(
    changes: String,
    reader: NoteReader,
) {
    val lines = remember(changes) { noteLines(changes) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<LinkDialog?>(null) }
    var opening by remember { mutableStateOf(false) }

    fun open(url: String) {
        if (opening) return
        opening = true
        scope.launch {
            val build = linkedBuild(url)
            dialog =
                when {
                    build != null && !isPublished(url) -> LinkDialog.Unpublished(build)
                    openInBrowser(context, url) -> null
                    else -> LinkDialog.Scan(url)
                }
            opening = false
        }
    }
    var first = 0
    for (line in lines) {
        if (line.links.isEmpty()) {
            PlayerText(line.text)
        } else {
            val offset = first
            LinkText(
                line.text,
                line.links.map { it.start until it.end },
                { open(line.links[it].url) },
                linkModifier = { with(reader) { Modifier.link(offset + it) } },
            )
        }
        first += line.links.size
    }
    dialog?.let { shown ->
        LinkDialogPanel(shown) { dialog = null }
    }
}

@Composable
private fun LinkDialogPanel(
    dialog: LinkDialog,
    close: () -> Unit,
) = PlayerDialog(close) { LinkDialogContent(dialog, close) }

@Composable
private fun LinkDialogContent(
    dialog: LinkDialog,
    close: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val title =
        when (dialog) {
            is LinkDialog.Scan -> "Scan to open on your phone"
            is LinkDialog.Unpublished -> "0.1.${dialog.build} isn’t published yet"
        }
    DialogPanel(title, Modifier.widthIn(max = 420.dp)) {
        when (dialog) {
            is LinkDialog.Scan -> {
                QrCode(dialog.url, Modifier.size(200.dp).semantics { contentDescription = dialog.url })
                PlayerText(dialog.url.removePrefix("https://"), style = PlayerTheme.type.caption)
            }

            is LinkDialog.Unpublished -> {
                PlayerText("Check again after it’s released.")
            }
        }
        PlayerButton(ButtonAction("Done", close, cue = Cue.Back), Modifier.focusRequester(focus))
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

private class LinkDialogs : PreviewParameterProvider<LinkDialog> {
    override val values =
        sequenceOf(
            LinkDialog.Scan("https://github.com/thesammykins/shelfskip/releases/tag/build-395"),
            LinkDialog.Unpublished(420),
        )
}

@Preview(widthDp = 960, heightDp = 540)
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun LinkDialogPreview(
    @PreviewParameter(LinkDialogs::class) dialog: LinkDialog,
) = DialogPreview { LinkDialogContent(dialog) {} }
