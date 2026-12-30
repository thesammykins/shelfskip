package com.sammykins.player.feature.details

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.mergedTitle
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.RemoteProgress
import com.sammykins.player.playback.Unsent

/** Details sends an explicit start to the player. Resolve it before offering Resume or Start over. */
internal fun PlaybackProgress.withPlexProgress(details: TitleDetails): TitleDetails {
    fun resolve(copy: Title): Title {
        val cut = details.cut(copy.id).title
        val remote = RemoteProgress(cut.offsetMs, cut.lastViewedAtMs, copy.guid, playCount = copy.playCount)
        val pending = pendingProgress(copy.id, remote) ?: return copy
        return copy.copy(
            offsetMs = (pending as? Unsent.Position)?.ms?.takeIf { it in 1 until copy.durationMs } ?: 0L,
            lastViewedAtMs = maxOf(cut.lastViewedAtMs ?: 0L, pending.atMs),
            watched = copy.watched || pending is Unsent.Watched,
        )
    }

    if (details.copies.isEmpty()) return details.copy(title = resolve(details.title))
    val copies = details.copies.map(::resolve)
    return details.copy(title = copies.mergedTitle { it }, copies = copies)
}
