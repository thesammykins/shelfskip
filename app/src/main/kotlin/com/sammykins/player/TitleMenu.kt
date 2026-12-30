package com.sammykins.player

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sammykins.player.core.designsystem.ActionMenu
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.HoldTheme
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.TitleHold
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.core.downloads.SaveSource
import com.sammykins.player.core.downloads.TitleSaver
import com.sammykins.player.core.downloads.titleAndPart
import com.sammykins.player.feature.library.LibraryWatched
import com.sammykins.player.model.Destination
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.model.seriesDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What one server does for a held title. */
internal class TitleServer(
    val open: (Destination) -> Unit,
    /** Plays a title from an offset. Null while a party chooses what everyone watches. */
    val start: (suspend (Title, Long) -> Unit)?,
    /** The episode a show would play. */
    val next: (Title) -> Title?,
    val shuffle: ((Title) -> Unit)?,
    val mark: suspend (Title, Boolean) -> Unit,
    val seasons: (Title) -> List<Title>,
    val downloads: Downloads,
    val saves: SaveSource,
    val quality: PlaybackQuality,
    val downloadQuality: DownloadQuality,
)

/** A held title and the server it is on. */
internal class HeldTitle(
    val hold: TitleHold,
    val server: TitleServer,
)

/**
 * The one menu for a title, wherever it is held. Its order never changes, and it leaves out what the page already has
 * a button for. A show asks which episodes to mark; a film or an episode is marked at once.
 */
@Composable
internal fun TitleMenu(
    held: HeldTitle?,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var marking by remember { mutableStateOf<HeldTitle?>(null) }
    marking?.let {
        HoldTheme(it.hold) { LibraryWatched(it.server.seasons, it.hold.title, it.server.mark) { marking = null } }
    }
    var saver by remember { mutableStateOf<TitleSaver?>(null) }
    saver?.let {
        val failed by it.failed.collectAsStateWithLifecycle()
        LaunchedEffect(it, failed) { if (failed) context.say("Couldn’t start the download") }
    }
    if (held == null) return
    val title = held.hold.title
    val server = held.server
    val rows by server.downloads.all.collectAsStateWithLifecycle(emptyList())
    val saves by produceState(false, server) {
        value =
            withContext(Dispatchers.IO) { runCatching { server.saves.qualities().isNotEmpty() }.getOrDefault(false) }
    }

    fun work(
        failure: String,
        run: suspend () -> Unit,
    ) {
        scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("TitleMenu", failure, e)
                context.say(failure)
            }
        }
    }

    suspend fun download() {
        val (details, files) =
            withContext(Dispatchers.IO) { server.saves.find(title) }
                ?: return context.say("The server no longer has this")
        val offered = details.copy(versions = details.versions.filter { version -> version.parts.all { it in files } })
        val part = server.quality.preferred(offered)?.takeIf { (it.size ?: 0) > 0 }
        // Several cuts, or none that fits, is a choice for its own page.
        if (part == null) {
            title.destination?.let(server.open)
            return
        }
        val quality =
            withContext(Dispatchers.IO) { server.saves.qualities() }.find { it == server.downloadQuality }
                ?: DownloadQuality.Original
        saver =
            TitleSaver(scope, server.downloads, server.saves).also {
                it.save(details.cut(part.titleId).title, part, quality, details)
            }
        context.say("Added to Downloads")
    }

    val show = title.kind is TitleKind.Show
    val episode = title.kind as? TitleKind.Episode
    val choices =
        buildList {
            val play = held.hold.play
            val series = title.seriesDestination
            if (play != null) {
                val label = if (title.offsetMs in 1 until title.durationMs) "Resume" else "Play"
                add(ButtonAction(label, play, PlayerIcons.Play))
            } else if (series != null && !held.hold.linked) {
                add(ButtonAction("Go to series", { server.open(series) }, PlayerIcons.List, cue = Cue.Open))
            }
            val details = title.destination
            val open = {
                if (details != null) server.open(details)
            }
            if (title.kind is TitleKind.Movie && !held.hold.linked) {
                add(ButtonAction("Details", open, PlayerIcons.Info, cue = Cue.Open))
            }
            if (show) {
                server.start?.let { start ->
                    add(
                        ButtonAction("Play next episode", {
                            work("Couldn’t play this") {
                                val next = withContext(Dispatchers.IO) { server.next(title) }
                                if (next == null) context.say("No episodes") else start(next, next.offsetMs)
                            }
                        }, PlayerIcons.Play),
                    )
                }
                server.shuffle?.let { add(ButtonAction("Shuffle episodes", { it(title) }, PlayerIcons.Shuffle)) }
                add(ButtonAction("Mark watched…", { marking = held }, PlayerIcons.Watched, cue = Cue.Open))
                return@buildList
            }
            val status = if (title.watched) "unwatched" else "watched"
            val icon = if (title.watched) PlayerIcons.Unwatched else PlayerIcons.Watched
            add(
                ButtonAction("Mark $status", {
                    work("Couldn’t mark this $status") { server.mark(title, !title.watched) }
                }, icon),
            )
            // An episode's own page is one press away on its series page, but not where Series sits beside this menu.
            if (episode != null) add(ButtonAction("Episode details", open, PlayerIcons.Info, cue = Cue.Open))
            if (title.offsetMs in 1 until title.durationMs) {
                server.start?.let { start ->
                    add(
                        ButtonAction("Start over", {
                            work("Couldn’t play this") { start(title, 0) }
                        }, PlayerIcons.StartOver),
                    )
                }
            }
            val saved = rows.any { it.part.titleAndPart.first == title.id && it.state !is DownloadState.Failed }
            if (saves && !saved) {
                add(
                    ButtonAction("Download", {
                        work("Couldn’t start the download") { download() }
                    }, PlayerIcons.Download),
                )
            }
            held.hold.remove?.let { add(ButtonAction("Remove from Continue Watching", it, PlayerIcons.ClosePlayer)) }
        }
    val place = episode?.let { listOfNotNull(it.show.takeIf(String::isNotBlank), it.number).joinToString(" · ") }
    HoldTheme(held.hold) {
        ActionMenu(title.name, choices, detail = place?.takeIf { it.isNotEmpty() }, close = close)
    }
}

private fun Context.say(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
