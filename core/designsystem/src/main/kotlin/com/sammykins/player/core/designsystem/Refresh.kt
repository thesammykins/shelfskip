package com.sammykins.player.core.designsystem

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun refreshAction(
    subject: String,
    refresh: suspend () -> Unit,
): ButtonAction {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var running by remember { mutableStateOf(false) }
    return ButtonAction(
        if (running) "Refreshing $subject" else "Refresh $subject",
        {
            if (!running) {
                running = true
                scope.launch {
                    try {
                        refresh()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(context, "Couldn’t refresh $subject on Plex", Toast.LENGTH_SHORT).show()
                    } finally {
                        running = false
                    }
                }
            }
        },
        if (running) PlayerIcons.Refreshing else PlayerIcons.Refresh,
        iconOnly = true,
    )
}
