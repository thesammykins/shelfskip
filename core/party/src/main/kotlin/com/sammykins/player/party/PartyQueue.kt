package com.sammykins.player.party

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexServer

/** Immutable host cursor. Only advance it after the room acknowledges the new item index. */
sealed interface PartyQueue {
    val title: Title

    fun next(server: PlexServer): PartyQueue?

    class Playlist private constructor(
        private val entries: List<Title>,
        private val position: Int,
    ) : PartyQueue {
        override val title = entries[position]

        override fun next(server: PlexServer) =
            if (position == entries.lastIndex) null else Playlist(entries, position + 1)

        companion object {
            fun from(entries: List<Title>) = Playlist(entries, 0)

            fun open(
                server: PlexServer,
                id: String,
            ): Playlist? {
                val titles = server.playlistEntries(id)
                if (titles.isEmpty() || titles.any { it.kind !is TitleKind.Movie && it.kind !is TitleKind.Episode }) {
                    return null
                }
                return Playlist(titles, 0)
            }
        }
    }

    class SingleOrSeries(
        override val title: Title,
    ) : PartyQueue {
        init {
            require(title.kind is TitleKind.Movie || title.kind is TitleKind.Episode)
        }

        override fun next(server: PlexServer) =
            if (title.kind is TitleKind.Episode) server.nextEpisode(title.id)?.let(::SingleOrSeries) else null
    }
}
