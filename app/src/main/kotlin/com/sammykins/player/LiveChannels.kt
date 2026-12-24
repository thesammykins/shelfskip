package com.sammykins.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.plex.PlexHttpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The channels [servers] offer this viewer, read again every two minutes unless a film is [playing]. Null until
 * every server has answered, unless one already has channels. An outage keeps a server's last answer.
 */
@Composable
internal fun <S : Any> rememberLiveChannels(
    servers: List<S>,
    playing: Boolean,
    read: (S) -> List<LiveChannel<*>>,
): List<LiveChannel<*>>? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(read)
    val lineups =
        servers.map { server ->
            key(server) {
                var channels by remember { mutableStateOf<List<LiveChannel<*>>?>(null) }
                LaunchedEffect(lifecycle, playing) {
                    if (playing) return@LaunchedEffect
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        while (true) {
                            val answer = withContext(Dispatchers.IO) { runCatching { current(server) } }
                            channels = answer.getOrElse { if (it.refused) emptyList() else channels }
                            delay(120_000)
                        }
                    }
                }
                channels
            }
        }
    val known = lineups.filterNotNull().flatten()
    return known.takeIf { it.isNotEmpty() || (lineups.isNotEmpty() && null !in lineups) }
}

/** The server answered that this viewer has no Live TV, as Plex does for a shared library. */
private val Throwable.refused: Boolean
    get() {
        val status = (this as? PlexHttpException)?.status ?: (this as? JellyfinError)?.status
        return status == 401 || status == 403 || status == 404
    }
