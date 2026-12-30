package com.sammykins.player.model

@ConsistentCopyVisibility
data class TitleProviderId private constructor(
    val namespace: String,
    private val value: String,
) {
    override fun toString() = "$namespace:$value"

    companion object {
        fun parse(
            namespace: String,
            value: String,
        ): TitleProviderId? {
            val id = value.trim().lowercase()
            val provider = namespace.lowercase()
            val number =
                when (provider) {
                    "imdb" -> id.takeIf { it.startsWith("tt") }?.drop(2) ?: return null
                    "tmdb", "tvdb" -> id
                    else -> return null
                }
            if (number.any { it !in '0'..'9' } || number.toLongOrNull()?.let { it > 0 } != true) return null
            return TitleProviderId(provider, id)
        }
    }
}

enum class PairedProvider { Plex, Jellyfin }

data class PairedCopy(
    val provider: PairedProvider,
    val title: Title,
)

/** Link only these two source libraries. Return the original titles, never a title with another copy's place. */
fun pairedTitles(
    plex: List<Title>,
    jellyfin: List<Title>,
): List<List<PairedCopy>> {
    val copies =
        plex.distinctBy(Title::id).map { PairedCopy(PairedProvider.Plex, it) } +
            jellyfin.distinctBy(Title::id).map { PairedCopy(PairedProvider.Jellyfin, it) }
    val rows =
        copies.indices.toList().copyGroups(
            id = Int::toString,
            identities = { index ->
                val title = copies[index].title
                val kind =
                    when (val type = title.kind) {
                        is TitleKind.Movie -> {
                            "movie"
                        }

                        is TitleKind.Show -> {
                            "show"
                        }

                        is TitleKind.Episode -> {
                            val range = type.episodeEnd?.let { "${type.season}:${type.episode}:$it" }
                            "episode:${range.orEmpty()}"
                        }

                        else -> {
                            null
                        }
                    }
                if (kind == null) emptyList() else title.providerIds.map { "$kind:$it" }
            },
        )
    return rows
        .flatMap { members ->
            val group = members.map(copies::get)
            val idsByProvider = group.flatMap { it.title.providerIds }.groupBy(TitleProviderId::namespace)
            val conflicting = idsByProvider.values.any { it.distinct().size > 1 }
            if (conflicting || group.distinctBy(PairedCopy::provider).size == 1) {
                members.map(::listOf)
            } else {
                listOf(members)
            }
        }.sortedBy { it.first() }
        .map { it.map(copies::get) }
}
