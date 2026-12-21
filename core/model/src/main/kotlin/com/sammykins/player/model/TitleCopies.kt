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

private val viewingOrder = compareBy<Title>({ it.lastViewedAtMs ?: 0L }, { it.offsetMs })

fun <T> List<T>.mergedTitle(read: (T) -> Title): Title {
    val title = read(first())
    if (size == 1 && title.offsetMs <= title.durationMs) return title
    var latest = title
    for (i in 1 until size) latest = maxOf(latest, read(this[i]), viewingOrder)
    return title.copy(
        offsetMs = latest.offsetMs.coerceAtMost(title.durationMs),
        watched = latest.watched,
        playCount = latest.playCount,
        lastViewedAtMs = latest.lastViewedAtMs,
    )
}
