package com.sammykins.player

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What a library or show still has to play, in order. The page it came from stays behind the player, which returns
 * for each next title. Collections and playlists keep their own queue, because their page shows it.
 */
internal class PlayQueue<T : Any>(
    titles: List<Title>,
    private val open: suspend (Title) -> T?,
) {
    var rest = titles
        private set

    /** Opens the first title that can play, or [pick] without those before it. Null once nothing is left. */
    suspend fun next(pick: String? = null): T? {
        if (pick != null) rest = rest.dropWhile { it.cardId != pick }
        while (rest.isNotEmpty()) {
            val title = rest.first()
            rest = rest.drop(1)
            val opened =
                withContext(Dispatchers.IO) {
                    try {
                        open(title)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            if (opened != null) return opened
        }
        return null
    }
}

/** A show in a queue plays one of its episodes. Specials wait until there is nothing else. */
internal fun List<Title>.shuffledEpisodes(unwatched: Boolean = false): List<Title> {
    val open = filter { !unwatched || !it.watched }
    return open.filter { (it.kind as? TitleKind.Episode)?.season != 0 }.ifEmpty { open }.shuffled()
}
