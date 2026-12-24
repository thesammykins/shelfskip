package com.sammykins.player.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sammykins.player.model.Title
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The card a viewer is taking off Continue Watching. It stays in place with Undo until they move on, and only then
 * does [send] tell the server. Plex can't put an episode back once it's gone, so there is nothing to reverse.
 */
internal class Removal(
    private val preferences: HomePreferences,
    private val scope: CoroutineScope,
    private val send: suspend (Title) -> Unit,
) {
    var title by mutableStateOf<Title?>(null)
        private set

    /** The last card the server refused to remove. */
    var failed by mutableStateOf<String?>(null)
        private set

    fun start(title: Title) {
        finish()
        failed = null
        this.title = title
    }

    fun undo() {
        title = null
    }

    fun finish() {
        val leaving = title ?: return
        title = null
        preferences.update(preferences.layout.without(leaving))
        // Closing Home finishes a removal, and must not cancel it.
        scope.launch(NonCancellable) {
            try {
                withContext(Dispatchers.IO) { send(leaving) }
            } catch (_: Exception) {
                preferences.update(preferences.layout.with(leaving))
                failed = leaving.cardId
            }
        }
    }
}

/** Leaving Home or the app counts as moving on. */
@Composable
internal fun FinishRemoval(removal: Removal?) {
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { removal?.finish() }
    DisposableEffect(removal) { onDispose { removal?.finish() } }
}
