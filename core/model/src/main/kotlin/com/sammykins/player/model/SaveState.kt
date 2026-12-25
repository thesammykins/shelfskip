package com.sammykins.player.model

/** Saving several titles at once, such as a season or a playlist: what it would queue, worked out before it starts. */
sealed interface SaveState {
    /** What is being saved, such as "Season 1" or the show's name. */
    val name: String

    /** What it holds: "episode", "film" or "title". */
    val noun: String

    /** [checked] of [total] titles have been read; [total] is null while the list loads. */
    data class Checking(
        override val name: String,
        override val noun: String,
        val checked: Int = 0,
        val total: Int? = null,
    ) : SaveState

    data class Failed(
        override val name: String,
        override val noun: String,
    ) : SaveState

    /**
     * [sizes] are what each title still to save takes, in order, and [originalBytes] what their original files take
     * together. [saved] already have a download, ready or under way. [noOriginal] have no file to save: none is a
     * single original in the playback range. [freeBytes] is what the storage, or the viewer's limit when [limited],
     * has left once downloads already under way finish. It is null when the storage is out.
     */
    data class Plan(
        override val name: String,
        override val noun: String,
        val sizes: List<Long>,
        val originalBytes: Long,
        val saved: Int,
        val noOriginal: Int,
        val freeBytes: Long?,
        val quality: DownloadQuality = DownloadQuality.Original,
        val limited: Boolean = false,
        /** Whether the server makes smaller copies, so there is a quality to choose. */
        val converts: Boolean = true,
        val storage: StorageChoice? = null,
    ) : SaveState {
        val neededBytes: Long = sizes.sum()
        val fits: Boolean get() = freeBytes != null && neededBytes <= freeBytes

        /** How many of the first titles fit in [freeBytes]. */
        val fitting: Int by lazy {
            var left = freeBytes ?: return@lazy 0
            sizes.takeWhile { size -> (size <= left).also { if (it) left -= size } }.size
        }
    }
}

/** What a viewer can do with a [SaveState] on screen. */
interface SaveActions {
    /** Checks the whole show instead of one of its seasons. Null when there is no more to add. */
    val widen: (() -> Unit)?

    fun select(quality: DownloadQuality)

    /** Sends the downloads to the place at [index] of [StorageChoice.labels]. */
    fun selectPlace(index: Int)

    fun retry()

    /** Queues what fits. */
    fun start()

    fun close()
}

/** Where downloads can go, when there is more than one place. */
data class StorageChoice(
    val labels: List<String>,
    val chosen: Int,
)

/** Bytes as gigabytes with one decimal, as storage is sold. */
fun gigabytes(bytes: Long): String = "%.1f GB".format(bytes / 1e9)

/** A running time as "2 h 5 min", or "45 min" under an hour. */
fun duration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
}
