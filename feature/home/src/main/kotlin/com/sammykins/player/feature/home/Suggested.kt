package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.IsoFields

private const val SEEDS = 8
private const val SHOWN = 12

/** What one viewer last played, latest first, and what their server calls similar to it. Nothing else is asked. */
internal class Tastes(
    val played: () -> List<Title>,
    val like: (Title) -> List<Title>,
)

internal fun PlexServer.tastes() = Tastes(::recentlyPlayed) { related(it.id) }

internal fun Jellyfin.tastes() = Tastes(::recentlyPlayed) { similar(it.id) }

/**
 * Up to [SHOWN] titles. One that several recent plays point to comes first, and [week] shuffles the rest, so the shelf
 * changes from week to week and holds still in between.
 */
internal fun Tastes.suggest(week: Int): List<Title> {
    val seeds = played().take(SEEDS)
    val scores = mutableMapOf<String, Double>()
    val found = LinkedHashMap<String, Title>()
    var failure: IOException? = null
    for ((age, seed) in seeds.withIndex()) {
        val similar =
            try {
                like(seed)
            } catch (e: IOException) {
                failure = e
                continue
            }
        for ((rank, title) in similar.withIndex()) {
            if (title.watched || title.offsetMs > 0 || seeds.any { it.id == title.id }) continue
            found.putIfAbsent(title.id, title)
            scores.merge(title.id, 1.0 / (age + 3) / (rank + 5), Double::plus)
        }
    }
    if (found.isEmpty()) failure?.let { throw it }
    return found.values
        .sortedByDescending { scores.getValue(it.id) * (1 + "${it.id}:$week".hashCode().mod(100) / 100.0) }
        .take(SHOWN)
}

/** One key holds one model, and Home keeps its own under [storageId]. */
@Composable
internal fun suggestedModel(storageId: String) = viewModel(key = "$storageId/$SUGGESTED") { SuggestedModel() }

internal class SuggestedModel : ViewModel() {
    var hub by mutableStateOf<Hub?>(null)
        private set
    private var read: Instant? = null

    /** Home asks on every visit. What to suggest changes slowly, so most visits keep the shelf they had. */
    suspend fun refresh(tastes: Tastes) {
        val now = Instant.now()
        if (read?.let { Duration.between(it, now) < Duration.ofMinutes(30) } == true) return
        val week =
            LocalDate.now().let {
                it.get(IsoFields.WEEK_BASED_YEAR) * 100 +
                    it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
            }
        try {
            val titles = withContext(Dispatchers.IO) { tastes.suggest(week) }
            hub = Hub(SUGGESTED, "Suggested for you", titles).takeIf { titles.isNotEmpty() }
            read = now
        } catch (e: IOException) {
            // A shelf nobody asked for isn't worth an error. The next visit tries again.
            Log.w("Home", "No suggestions: ${e.javaClass.simpleName}")
        }
    }
}

/** Suggestions come after the server's own shelves, where they push nothing down when they arrive. */
internal fun HomeState.withSuggested(hub: Hub?): HomeState =
    if (hub == null || this !is HomeState.Hubs) this else HomeState.Hubs(hubs + hub)
