package com.sammykins.player.core.tvhome

import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Title
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.flow.Flow
import okhttp3.Call
import okhttp3.HttpUrl

/** One viewer's unfinished titles, as their server lists them. */
class LauncherSource private constructor(
    internal val storageId: String,
    /** Something was watched, so the list may differ. */
    internal val changes: Flow<*>,
    internal val calls: Call.Factory,
    internal val artworkUrl: (Artwork, width: Int, height: Int) -> HttpUrl,
    internal val unfinished: () -> List<Title>,
) {
    constructor(server: PlexServer) :
        this(
            server.storageId,
            server.viewingProgressChanges,
            server.calls,
            server::artworkUrl,
            server::continueWatching,
        )

    /** Jellyfin can't take a card off its list, so [shown] leaves out those the viewer removed on this device. */
    constructor(server: Jellyfin, changes: Flow<*>, shown: (Title) -> Boolean) :
        this(server.storageId, changes, server.calls, server::artworkUrl, { server.resume().filter(shown) })
}
