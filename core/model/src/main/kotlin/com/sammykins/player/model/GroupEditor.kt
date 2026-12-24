package com.sammykins.player.model

/** A place in a playlist or collection. A film repeated in a playlist has several, each with its own [id]. */
data class GroupEntry(
    val id: String,
    val title: Title,
)

/** What this viewer can change in a playlist or collection. */
data class GroupEdit(
    val entries: List<GroupEntry>,
    /** Jellyfin sorts a collection itself. */
    val ordered: Boolean,
    /** Someone can share a playlist to add to, and still be the only one who can delete it. */
    val deletable: Boolean,
)

/** Where a title could go. [collections] is null when this viewer can’t change those. */
data class GroupChoices(
    val playlists: List<Title>,
    val collections: List<Title>?,
)

/** The playlists and collections on a server. Every call waits for the server. */
interface GroupEditor {
    fun choices(title: Title): GroupChoices

    /** A new playlist or collection with [title] in it. A show joins a playlist as its episodes. */
    fun create(
        name: String,
        title: Title,
        playlist: Boolean,
    ): Title

    fun add(
        title: Title,
        group: Title,
    )

    fun read(group: Title): GroupEdit

    /** Puts the entries in [order]. Those it doesn’t name keep their places. */
    fun arrange(
        group: Title,
        order: List<String>,
    )

    fun remove(
        group: Title,
        entry: String,
    )

    /** The titles in it stay in their library. */
    fun delete(group: Title)
}

/** The fewest moves that put [from] into the order of [to], each an entry and the one it goes after. */
fun moves(
    from: List<String>,
    to: List<String>,
): List<Pair<String, String?>> {
    val place = from.withIndex().associate { (index, id) -> id to index }
    val order = to.filter { it in place }
    // Those in the longest run already in order stay where they are.
    val length = IntArray(order.size) { 1 }
    val before = IntArray(order.size) { -1 }
    for (i in order.indices) {
        for (j in 0 until i) {
            if (place.getValue(order[j]) < place.getValue(order[i]) && length[j] >= length[i]) {
                length[i] = length[j] + 1
                before[i] = j
            }
        }
    }
    val stays =
        generateSequence(length.indices.maxByOrNull { length[it] }) {
            before[it].takeIf { i ->
                i >= 0
            }
        }.toSet()
    return order.indices.filter { it !in stays }.map { order[it] to order.getOrNull(it - 1) }
}
