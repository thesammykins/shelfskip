package com.sammykins.player.shared

import com.sammykins.player.feature.player.HomeResume
import com.sammykins.player.model.Title
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer

/** Only the most recent action on a cached shelf survives reconnect. Only Resume can run offline. */
internal class HomeActions {
    private var pending: ((PlexServer?, String?) -> Unit)? = null

    fun whenConnected(
        server: PlexServer?,
        action: (PlexServer) -> Unit,
    ) {
        if (server != null) action(server) else pending = { active, _ -> active?.let(action) }
    }

    fun resume(
        server: PlexServer?,
        cached: HomeSnapshot?,
        title: Title,
        play: (PlexServer?, HomeResume) -> Unit,
    ) {
        val id = server?.storageId ?: cached?.storageId ?: return
        val request = HomeResume(id, title)
        if (server != null) {
            play(server, request)
        } else {
            pending = { active, offlineId ->
                if ((active?.storageId ?: offlineId) == id) play(active, request)
            }
        }
    }

    fun finish(
        server: PlexServer? = null,
        offlineId: String? = null,
    ) {
        val action = pending
        pending = null
        action?.invoke(server, offlineId)
    }
}
