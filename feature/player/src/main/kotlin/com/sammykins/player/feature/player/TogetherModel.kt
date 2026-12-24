package com.sammykins.player.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.party.LocalOriginal
import com.sammykins.player.plex.PlexFriend
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.TogetherRoom
import com.sammykins.player.plex.TogetherSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface TogetherPage {
    data object Home : TogetherPage

    data object Loading : TogetherPage

    data class Problem(
        val message: String,
        val retry: () -> Unit,
    ) : TogetherPage

    data class Invitations(
        val rooms: List<TogetherRoom>,
    ) : TogetherPage

    data class Invite(
        val title: String,
        val friends: List<PlexFriend>,
        val send: (Set<Long>) -> Unit,
    ) : TogetherPage

    data class Lobby(
        val room: TogetherRoom,
    ) : TogetherPage

    data class Finished(
        val room: TogetherRoom,
    ) : TogetherPage

    data class Video(
        val room: TogetherRoom,
        val original: LocalOriginal,
        val startWhenReady: Boolean,
    ) : TogetherPage
}

internal class TogetherModel(
    private val server: PlexServer,
    private val scope: CoroutineScope,
) {
    private val api = server.together
    private var job: Job? = null
    var member by mutableStateOf<Long?>(null)
        private set
    var page by mutableStateOf<TogetherPage>(TogetherPage.Home)
        private set
    var session by mutableStateOf<TogetherSession?>(null)
        private set
    var title: Title? = null
    private var lobby: TogetherRoom? = null
    private var newRoom: String? = null

    init {
        scope.launch {
            member = withContext(Dispatchers.IO) { runCatching { api.memberId() }.getOrNull() }
        }
    }

    private fun <T> load(
        retry: () -> Unit,
        read: () -> T,
        show: (T) -> Unit,
    ) {
        job?.cancel()
        page = TogetherPage.Loading
        job =
            scope.launch {
                try {
                    show(withContext(Dispatchers.IO) { read() })
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    page = TogetherPage.Problem("Plex Watch Together is unavailable", retry)
                }
            }
    }

    fun enter() {
        val selected = title
        if (member == null) {
            load(::enter, api::memberId) {
                member = it
                if (it == null) {
                    page = TogetherPage.Problem("Watch Together isn’t available on this account", ::enter)
                } else {
                    enter()
                }
            }
        } else if (selected != null) {
            invite(selected, null)
        } else {
            page = TogetherPage.Home
        }
    }

    fun invitations(): Unit = load(::invitations, api::rooms) { page = TogetherPage.Invitations(it) }

    fun invite(
        selected: Title?,
        room: TogetherRoom?,
    ): Unit =
        load({ invite(selected, room) }, api::friends) { friends ->
            val choices = friends.filterNot { friend -> room?.users?.any { it.id == friend.id } == true }
            page =
                TogetherPage.Invite(selected?.name ?: requireNotNull(room).title, choices) { ids ->
                    // A timed-out mutation might already have succeeded. Refresh instead of sending twice.
                    load(::invitations, {
                        if (room == null) {
                            api.create(server, requireNotNull(selected), ids)
                        } else {
                            api.invite(room, ids)
                            api.rooms().first { it.id == room.id }
                        }
                    }) { created ->
                        if (room == null) newRoom = created.id
                        join(created)
                    }
                }
        }

    fun join(room: TogetherRoom) {
        if (room.itemId(server) == null) {
            page = TogetherPage.Problem("Open this invitation on the server sharing this title", ::invitations)
            return
        }
        session?.close()
        session = null
        lobby = room
        load({ join(room) }, {
            api.rooms().first { it.id == room.id }
        }) { fresh ->
            lobby = fresh
            session = api.join(fresh)
            page = TogetherPage.Lobby(fresh)
        }
    }

    fun watch(
        room: TogetherRoom,
        quality: PlaybackQuality,
    ) {
        val item = requireNotNull(room.itemId(server))
        // Everyone in the room watches the cut it was made for.
        load({ watch(room, quality) }, { server.details(item).cut(item) }) { details ->
            val part =
                quality.preferred(details.versions) ?: details.versions.firstNotNullOfOrNull { it.parts.singleOrNull() }
            page =
                if (part == null) {
                    TogetherPage.Problem("Original unavailable") { join(room) }
                } else {
                    TogetherPage.Video(room, LocalOriginal(details, part), room.id == newRoom).also { newRoom = null }
                }
        }
    }

    fun finished(room: TogetherRoom) {
        page = TogetherPage.Finished(room)
    }

    fun problem(
        message: String,
        room: TogetherRoom,
    ) {
        page = TogetherPage.Problem(message) { join(room) }
    }

    fun end(
        room: TogetherRoom,
        exit: () -> Unit,
    ) {
        if (member != room.owner) return exit()
        session?.close()
        session = null
        lobby = null
        load(::invitations, { api.remove(room) }) { exit() }
    }

    fun back(exit: () -> Unit) {
        job?.cancel()
        val previous = lobby
        when {
            previous != null && session != null -> page = TogetherPage.Lobby(previous)
            page == TogetherPage.Home || title != null -> exit()
            else -> page = TogetherPage.Home
        }
    }

    fun close() {
        job?.cancel()
        session?.close()
        session = null
        lobby = null
        page = TogetherPage.Home
    }
}
