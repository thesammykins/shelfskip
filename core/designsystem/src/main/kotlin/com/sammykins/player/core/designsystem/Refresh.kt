package com.sammykins.player.core.designsystem

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * Runs [load] at once, then again whenever the page comes back on screen and [every] so often while it stays there,
 * so it follows what other devices watch. [load] hears whether this is one of those later runs.
 */
@Composable
fun KeepFresh(
    vararg keys: Any?,
    every: Duration,
    load: suspend (again: Boolean) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by rememberUpdatedState(load)
    LaunchedEffect(lifecycle, *keys) {
        current(false)
        var fresh = true
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                if (!fresh) current(true)
                fresh = false
                delay(every)
            }
        }
    }
}

@Composable
fun refreshAction(
    subject: String,
    refresh: suspend () -> Unit,
) = workAction(
    "Refresh $subject",
    "Refreshing $subject",
    PlayerIcons.Refresh,
    "Couldn’t refresh $subject on Plex",
    refresh,
)

/** An icon that turns while [work] runs, then says [failure] if it didn't finish. */
@Composable
fun workAction(
    name: String,
    busy: String,
    icon: ImageVector,
    failure: String,
    work: suspend () -> Unit,
): ButtonAction {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var running by remember { mutableStateOf(false) }
    return ButtonAction(
        if (running) busy else name,
        {
            if (!running) {
                running = true
                scope.launch {
                    try {
                        work()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
                    } finally {
                        running = false
                    }
                }
            }
        },
        if (running) PlayerIcons.Refreshing else icon,
        iconOnly = true,
    )
}
