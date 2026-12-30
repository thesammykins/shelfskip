package com.sammykins.player.model

/** Union overlapping sets, including a later record that bridges two earlier groups. */
fun <T> List<T>.copyGroups(
    id: (T) -> String,
    identities: (T) -> List<String>,
    index: Map<String, List<String>> = emptyMap(),
): List<List<T>> {
    val parent = IntArray(size) { it }

    fun root(index: Int): Int {
        var i = index
        while (parent[i] != i) {
            parent[i] = parent[parent[i]]
            i = parent[i]
        }
        return i
    }
    val seen = HashMap<String, Int>()

    fun link(
        i: Int,
        key: String,
    ) {
        seen.putIfAbsent(key, i)?.let { parent[root(i)] = root(it) }
    }
    forEachIndexed { i, row ->
        for (key in identities(row)) link(i, key)
        val local = id(row)
        link(i, "local:${index[local]?.first() ?: local}")
    }
    return indices.groupBy(::root, ::get).values.map { group ->
        if (group.size == 1) group else group.distinctBy(id)
    }
}

private const val SAME_CUT_MS = 15_000L

/**
 * Copies of one film whose lengths are this close are one cut, whatever their edition tags say. Another length is
 * another cut with its own place. Copies of an episode are always one. Cuts and their copies keep this list's order.
 */
fun <T> List<T>.cuts(read: (T) -> Title): List<List<T>> {
    if (size < 2 || read(first()).kind !is TitleKind.Movie) return listOf(this)
    // Measure from the shortest copy, so a run of small differences can't join two cuts.
    var cut = 0
    var shortest = 0L
    val cuts = IntArray(size)
    for (i in indices.sortedBy { read(this[it]).durationMs }) {
        val length = read(this[i]).durationMs
        if (shortest <= 0 || length - shortest > SAME_CUT_MS) {
            shortest = length
            cut++
        }
        cuts[i] = cut
    }
    return indices.groupBy({ cuts[it] }, ::get).values.toList()
}

private val viewingOrder = compareBy<Title>({ it.lastViewedAtMs ?: 0L }, { it.offsetMs })

private val Title.partway get() = offsetMs in 1 until durationMs

/** Resume opens the cut stopped partway most recently, else the last one viewed. A tie keeps the first. */
internal val resumeOrder = compareBy<Title> { it.partway }.then(viewingOrder)

/** One card for every copy. The first gives the ID, name and artwork, and the cut to resume its length and place. */
fun <T> List<T>.mergedTitle(read: (T) -> Title): Title {
    val title = read(first())
    if (size == 1 && title.offsetMs <= title.durationMs) return title
    val cut = cuts(read).map { it.mergedCut(read) }.maxWith(resumeOrder)
    return title.copy(
        durationMs = cut.durationMs,
        offsetMs = cut.offsetMs,
        watched = cut.watched,
        episodeCounts = cut.episodeCounts,
        playCount = cut.playCount,
        lastViewedAtMs = cut.lastViewedAtMs,
        completionMs = cut.completionMs,
    )
}

private fun <T> List<T>.mergedCut(read: (T) -> Title): Title {
    val title = read(first())
    var latest = title
    for (i in 1 until size) latest = maxOf(latest, read(this[i]), viewingOrder)
    return title.copy(
        offsetMs = latest.offsetMs.coerceAtMost(title.durationMs),
        watched = latest.watched,
        episodeCounts = latest.episodeCounts,
        playCount = latest.playCount,
        lastViewedAtMs = latest.lastViewedAtMs,
    )
}
