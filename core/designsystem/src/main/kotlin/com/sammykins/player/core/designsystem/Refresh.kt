package com.sammykins.player.core.designsystem

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
