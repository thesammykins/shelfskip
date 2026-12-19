package com.sammykins.player.feature.details

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.model.WatchlistId
import com.sammykins.player.plex.PlexWatchlist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Membership {
    Pending,
    Listed,
    Unlisted,
    Failed,
    ;

    fun action(click: () -> Unit): ButtonAction =
        when (this) {
            Pending -> ButtonAction("Checking Watchlist", {}, PlayerIcons.BookmarkPending, iconOnly = true)
            Listed -> ButtonAction("Remove from Watchlist", click, PlayerIcons.Bookmark, iconOnly = true)
            Unlisted -> ButtonAction("Add to Watchlist", click, PlayerIcons.BookmarkAdd, iconOnly = true)
            Failed -> ButtonAction("Retry Watchlist", click, PlayerIcons.BookmarkError, iconOnly = true)
        }
}

internal class WatchlistModel(
    private val watchlist: PlexWatchlist,
    private val id: WatchlistId,
) : ViewModel() {
    var membership by mutableStateOf(Membership.Pending)
        private set
    private var busy = false
    private var revision = watchlist.changes.value

    init {
        viewModelScope.launch {
            watchlist.changes.collect { current ->
                if (current != revision) refresh()
            }
        }
    }

    fun refresh() = request(null)

    fun toggle() {
        when (membership) {
            Membership.Pending -> return

            Membership.Listed -> request(false)

            Membership.Unlisted -> request(true)

            // A lost response can mean the write succeeded. Check before offering another change.
            Membership.Failed -> refresh()
        }
    }

    private fun request(listed: Boolean?) {
        if (busy) return
        busy = true
        revision = watchlist.changes.value
        membership = Membership.Pending
        viewModelScope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (listed == null) watchlist.contains(id) else listed.also { watchlist.set(id, it) }
                    }.getOrNull()
                }
            busy = false
            // Each set publishes once. Another page may have finished a write while we were busy.
            if (listed != null) revision++
            if (revision != watchlist.changes.value) {
                refresh()
                return@launch
            }
            membership =
                when (result) {
                    true -> Membership.Listed
                    false -> Membership.Unlisted
                    null -> Membership.Failed
                }
        }
    }
}
