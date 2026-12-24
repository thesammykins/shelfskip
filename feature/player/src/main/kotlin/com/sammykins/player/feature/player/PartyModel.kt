package com.sammykins.player.feature.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.party.Connection
import com.sammykins.player.party.DirectParty
import com.sammykins.player.party.LocalOriginal
import com.sammykins.player.party.Match
import com.sammykins.player.party.Participation
import com.sammykins.player.party.PartyItem
import com.sammykins.player.party.PartyLibrary
import com.sammykins.player.party.PartyQueue
import com.sammykins.player.party.PartyRoom
import com.sammykins.player.party.PartySession
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface PartyState {
    data class Entry(
        val error: String? = null,
    ) : PartyState

    data class Busy(
        val label: String,
    ) : PartyState

    data object Lobby : PartyState

    data class Pick(
        val label: String,
        val titles: List<Title> = emptyList(),
        val query: String? = null,
    ) : PartyState

    data class Versions(
        val choices: List<LocalOriginal>,
    ) : PartyState

    data class Watching(
        val original: LocalOriginal,
        val index: Int,
    ) : PartyState

    data class Problem(
        val label: String,
        val retry: () -> Unit,
    ) : PartyState

    data class Finished(
        val label: String,
    ) : PartyState
}

class PartyModel internal constructor(
    context: Context,
    internal val server: PlexServer,
    internal var quality: PlaybackQuality,
) : ViewModel() {
    private val prefs = context.getSharedPreferences("party", Context.MODE_PRIVATE)
    val address get() = prefs.getString("address", "").orEmpty()
    private val preferenceKey = "mode:${server.storageId}"
    internal val together = TogetherModel(server, viewModelScope)
    val canInvite get() = !active && together.member != null

    fun watchTogether(title: Title) {
        together.title = title
    }

    internal var preference by mutableStateOf(
        prefs.getString(preferenceKey, null)?.let { saved -> PartyMode.entries.find { it.name == saved } },
    )
        private set
    internal var mode by mutableStateOf(preference)
        private set

    internal fun selectMode(choice: PartyMode) {
        prefs.edit { putString(preferenceKey, choice.name) }
        preference = choice
        mode = choice
    }

    internal fun selfHostedOnce() {
        together.close()
        mode = PartyMode.SelfHosted
    }

    internal var screen by mutableStateOf<PartyState>(PartyState.Entry())
        private set
    internal var room by mutableStateOf<PartySession?>(null)
        private set
    internal var joined by mutableStateOf<Connection.Joined?>(null)
        private set
    val active get() = room != null && screen !is PartyState.Finished
    val watching get() = (room != null && screen is PartyState.Watching) || together.page is TogetherPage.Video
    val label get() = if (active) joined?.let { "Party · ${it.connectedCount}" } ?: "Reconnecting…" else "Party"
    internal var dismissed by mutableStateOf(false)
    private val library by lazy { PartyLibrary(server, quality) }
    private var work: Job? = null
    private var index = -1
    private var current: PartyQueue? = null
    private var following by mutableStateOf<PartyQueue?>(null)
    internal val hasNext get() = following != null
    private var pending: PartyQueue? = null
    private var selected: LocalOriginal? = null
    private var autoplay = false

    fun connect(
        address: String,
        invite: String?,
    ) {
        if (room != null) return
        val domain =
            address
                .trim()
                .lowercase()
                .removePrefix("wss://")
                .removeSuffix("/party")
        val url = "https://$domain/party".toHttpUrlOrNull()
        if (url == null || !domain.matches(Regex("[a-z0-9.-]+(:[0-9]+)?"))) {
            screen = PartyState.Entry("Enter the party server hostname")
            return
        }
        val session =
            try {
                PartyRoom(viewModelScope, url.toString(), invite)
            } catch (_: IllegalArgumentException) {
                screen = PartyState.Entry("Enter the 24-character invite")
                return
            }
        observe(session, domain)
    }

    fun direct(
        address: String,
        invite: String?,
    ) {
        if (room != null) return
        val session =
            try {
                if (invite ==
                    null
                ) {
                    DirectParty.host(viewModelScope)
                } else {
                    DirectParty.join(viewModelScope, address.trim(), invite)
                }
            } catch (_: IllegalArgumentException) {
                screen = PartyState.Entry("Check the host address and direct invite")
                return
            }
        observe(session, null)
    }

    private fun observe(
        session: PartySession,
        domain: String?,
    ) {
        room = session
        screen = PartyState.Busy("Connecting…")
        viewModelScope.launch {
            session.connection.collect { connection ->
                joined = connection as? Connection.Joined
                when (connection) {
                    is Connection.Joined -> {
                        if (index == -1 && domain != null) prefs.edit { putString("address", domain) }
                        val state = connection.state
                        if (state.index != index) {
                            work?.cancel()
                            index = state.index
                            val item = state.item
                            when {
                                item == null -> {
                                    screen = PartyState.Lobby
                                    val title = together.title
                                    together.title = null
                                    if (title != null && session.host) play(title.id)
                                }

                                session.host -> {
                                    val original = selected
                                    if (original == null || original.item(session) != item) {
                                        session.close()
                                    } else {
                                        current = pending
                                        screen = PartyState.Watching(original, index)
                                        following = null
                                        val queue = requireNotNull(current)
                                        work =
                                            viewModelScope.launch {
                                                try {
                                                    following = withContext(Dispatchers.IO) { queue.next(server) }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    // A failed lookahead must not interrupt playback. Retry at the end.
                                                }
                                            }
                                    }
                                }

                                else -> {
                                    match(item)
                                }
                            }
                        } else if (session.host && screen is PartyState.Busy && selected != null &&
                            pending !== current
                        ) {
                            // The connection may have dropped before the server received load.
                            session.load(state.sequence, requireNotNull(selected).item(session), autoplay)
                        }
                    }

                    is Connection.Ended -> {
                        work?.cancel()
                        screen =
                            PartyState.Finished(
                                when (connection.code) {
                                    4000 -> "Party ended"
                                    4001 -> "Invite invalid or expired"
                                    4002 -> "Party full"
                                    else -> "Couldn’t connect to the party"
                                },
                            )
                    }

                    else -> {
                        return@collect
                    }
                }
            }
        }
    }

    private fun <T> fetch(
        read: suspend () -> T,
        show: (T) -> Unit,
    ) {
        work?.cancel()
        screen = PartyState.Busy("Checking your library…")
        work =
            viewModelScope.launch {
                try {
                    show(withContext(Dispatchers.IO) { read() })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    problem("Couldn’t open this selection") { fetch(read, show) }
                }
            }
    }

    private fun problem(
        message: String,
        retry: () -> Unit,
    ) {
        status(Participation.Missing)
        screen = PartyState.Problem(message, retry)
    }

    internal fun requestPause() {
        room?.requestPause()
    }

    internal fun answerPause(accept: Boolean) {
        room?.answerPause(accept)
    }

    internal fun status(value: Participation) {
        joined?.let { room?.status(it.state.sequence, value) }
    }

    internal fun lobby() {
        work?.cancel()
        pending = null
        selected = null
        screen = PartyState.Lobby
    }

    fun play(
        id: String,
        part: String? = null,
        details: TitleDetails? = null,
        remaining: List<Title>? = null,
    ) {
        if (room?.host != true || joined == null) return
        fetch({ details ?: server.details(id) }) { resolved ->
            val title = resolved.title
            if (title.kind !is TitleKind.Movie && title.kind !is TitleKind.Episode) {
                return@fetch problem("Choose a movie or episode", ::lobby)
            }
            pending =
                if (remaining == null) {
                    PartyQueue.SingleOrSeries(title)
                } else {
                    PartyQueue.Playlist.from(listOf(title) + remaining)
                }
            selected = null
            autoplay = true
            val chosen =
                if (part == null) {
                    quality.preferred(resolved.cut(id).versions)
                } else {
                    resolved.versions.firstNotNullOfOrNull {
                        it.parts.singleOrNull()?.takeIf { file ->
                            file.id == part
                        }
                    }
                }
            if (chosen == null) prepare(requireNotNull(pending), true) else choose(LocalOriginal(resolved, chosen))
        }
    }

    fun browse() {
        work?.cancel()
        if (room?.host == true) {
            screen = PartyState.Pick("Movie, series or playlist", query = "")
        } else {
            joined?.state?.item?.let { search(it.series ?: it.name) }
        }
    }

    fun search(query: String) {
        val item = joined?.state?.item
        val host = room?.host == true
        fetch({
            server.search(query).titles.filter {
                when (it.kind) {
                    is TitleKind.Show -> host || item?.series != null
                    is TitleKind.Movie -> host || item?.series == null
                    else -> false
                }
            }
        }) { titles ->
            val label =
                when {
                    titles.isEmpty() -> "No match in your library"
                    host -> "Choose a title"
                    item?.series != null -> "Choose your series"
                    else -> "Choose your movie"
                }
            if (!host && titles.isEmpty()) status(Participation.Missing)
            screen = PartyState.Pick(label, titles, query)
        }
    }

    fun playlists() =
        fetch(server::playlists) { titles ->
            screen = PartyState.Pick(if (titles.isEmpty()) "No video playlists" else "Choose a playlist", titles)
        }

    fun pick(title: Title) {
        if (room?.host != true) {
            joined?.state?.item?.let { match(it, title) }
            return
        }
        when (title.kind) {
            is TitleKind.Show, is TitleKind.Season -> {
                fetch({ server.children(title.id) }) { titles ->
                    screen = PartyState.Pick(if (titles.isEmpty()) "No episodes available" else title.name, titles)
                }
            }

            is TitleKind.Playlist -> {
                fetch({ PartyQueue.Playlist.open(server, title.id) }) {
                    if (it == null) problem("No playable queue", ::browse) else prepare(it, false)
                }
            }

            is TitleKind.Movie, is TitleKind.Episode -> {
                prepare(PartyQueue.SingleOrSeries(title), false)
            }

            else -> {
                problem("Unsupported title", ::browse)
            }
        }
    }

    private fun match(
        item: PartyItem,
        title: Title? = null,
    ) {
        status(Participation.Matching)
        fetch({ library.match(requireNotNull(room), item, title) }) { result ->
            when (result) {
                Match.ChooseTitle -> {
                    search(item.series ?: item.name)
                }

                Match.Missing -> {
                    problem("Missing from your library") { match(item, title) }
                }

                Match.DifferentCut -> {
                    status(Participation.Different)
                    screen = PartyState.Problem("Different cut or title") { match(item, title) }
                }

                is Match.Ambiguous -> {
                    screen = PartyState.Versions(result.choices)
                }

                is Match.Found -> {
                    choose(result.original)
                }
            }
        }
    }

    private fun prepare(
        queue: PartyQueue,
        play: Boolean,
    ) {
        pending = queue
        selected = null
        autoplay = play
        fetch({ server.details(queue.title.id) }) { details ->
            val parts = details.versions.mapNotNull { it.parts.singleOrNull() }
            val preferred = quality.preferred(details.cut(queue.title.id).versions)
            when {
                parts.isEmpty() -> {
                    problem("Original unavailable") { prepare(queue, play) }
                }

                preferred == null || (!play && parts.size > 1) -> {
                    screen = PartyState.Versions(parts.map { LocalOriginal(details, it) })
                }

                else -> {
                    choose(LocalOriginal(details, preferred))
                }
            }
        }
    }

    internal fun choose(original: LocalOriginal) {
        val session = room ?: return
        val item =
            try {
                original.item(session)
            } catch (_: IllegalArgumentException) {
                return problem("Incomplete title or runtime", ::browse)
            }
        if (session.host) {
            // Guests learn the selection only when the host starts it. Nothing is sent while browsing.
            selected = original
            screen = PartyState.Busy("Opening ${item.name}…")
            joined?.let { session.load(it.state.sequence, item, autoplay) }
        } else {
            screen = PartyState.Watching(original, index)
        }
    }

    internal fun playbackProblem(value: Participation) {
        val previous = screen as? PartyState.Watching ?: return
        val label = if (value == Participation.Different) "Different runtime" else "Original unavailable"
        screen = PartyState.Problem(label) { screen = previous }
    }

    fun next(
        sequence: Int,
        automatic: Boolean = false,
    ) {
        val session = room ?: return
        if (!session.host || joined?.state?.sequence != sequence) return
        val queue = current ?: return
        if (screen !is PartyState.Watching) return
        val next = following
        if (!automatic && next == null) return
        session.pause(sequence)
        status(Participation.Matching)
        if (next != null) {
            prepare(next, true)
        } else {
            fetch({ queue.next(server) }) { result ->
                if (result == null) session.close() else prepare(result, true)
            }
        }
    }

    override fun onCleared() {
        together.close()
        room?.close()
    }
}
