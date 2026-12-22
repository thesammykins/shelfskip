package com.sammykins.player.feature.details

import com.sammykins.player.core.downloads.Download
import com.sammykins.player.core.downloads.DownloadState
import com.sammykins.player.core.downloads.OriginalPart
import com.sammykins.player.core.downloads.resumableBytes
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

/** Saving the chosen season or the whole show: what it would queue, worked out before anything starts. */
internal sealed interface SeasonSave {
    /** What is being saved, such as "Season 1" or the show's name. */
    val name: String

    /** [checked] of [total] episodes have been read; [total] is null while the seasons load. */
    data class Checking(
        override val name: String,
        val checked: Int = 0,
        val total: Int? = null,
    ) : SeasonSave

    data class Failed(
        override val name: String,
        val wholeShow: Boolean,
        val quality: DownloadQuality,
    ) : SeasonSave

    /**
     * [missing] are the episodes Save queues, in viewing order: each has no download yet, or one
     * that failed and resumes. [saved] already have a download, ready or under way. [noOriginal]
     * have no single-file original in the playback range, so they are left out, as Play would offer
     * a choice for them. [freeBytes] is what the volume has left once downloads already under way
     * finish, or null when it is not mounted.
     */
    data class Plan(
        override val name: String,
        val missing: List<Pair<Title, MediaPart>>,
        val saved: Int,
        val noOriginal: Int,
        val freeBytes: Long?,
        val quality: DownloadQuality = DownloadQuality.Original,
        private val resumed: Map<Pair<Title, MediaPart>, Long> = emptyMap(),
    ) : SeasonSave {
        fun bytes(episode: Pair<Title, MediaPart>) =
            quality.estimate(episode.first.durationMs, requireNotNull(episode.second.size)) - (resumed[episode] ?: 0L)

        val neededBytes: Long = missing.sumOf(::bytes)
        val fits: Boolean get() = freeBytes != null && neededBytes <= freeBytes

        /** The first episodes, in order, that fit in [freeBytes]; all of [missing] when it fits. */
        val fitting: List<Pair<Title, MediaPart>> by lazy {
            var left = freeBytes ?: return@lazy emptyList()
            missing.takeWhile { episode ->
                val size = bytes(episode)
                (size <= left).also { if (it) left -= size }
            }
        }
    }
}

/** What to play after row [index] of a list in viewing order, past any episodes that row's file already plays. */
internal fun List<Pair<Title, MediaPart?>>.following(index: Int): Title? {
    val (title, file) = this[index]
    val current = title.kind as? TitleKind.Episode
    val end = current?.episodeEnd
    return drop(index + 1)
        .firstOrNull { (next, part) ->
            val later = next.kind as? TitleKind.Episode
            val number = later?.episode
            val covered = end != null && number != null && later.season == current.season && number <= end
            !covered && part?.repeats(file, next.offsetMs) != true
        }?.first
}

/**
 * Plans [name] from its [episodes] in viewing order, each with the part the original-version
 * policy picks, or null when it picks none. [rows] are the current downloads and [free] the
 * volume's free bytes.
 */
internal fun seasonPlan(
    name: String,
    episodes: List<Pair<Title, MediaPart?>>,
    key: (Title, MediaPart) -> OriginalPart,
    rows: List<Download>,
    free: Long?,
    quality: DownloadQuality,
): SeasonSave.Plan {
    val downloads = rows.associateBy { it.part }
    val resumed = mutableMapOf<Pair<Title, MediaPart>, Long>()
    val missing = mutableListOf<Pair<Title, MediaPart>>()
    var saved = 0
    var noOriginal = 0
    // Waiting jobs may restart from zero. Only deduct a partial once we match its current source.
    var reserved =
        rows.sumOf {
            when (val state = it.state) {
                DownloadState.Queued, is DownloadState.WaitingForUnmetered -> it.part.size
                is DownloadState.Downloading -> (it.part.size - state.bytes).coerceAtLeast(0)
                else -> 0L
            }
        }
    // Two episodes can share a file, such as a double episode; queue it once.
    val planned = mutableSetOf<OriginalPart>()
    for ((episode, part) in episodes) {
        if (part == null || (part.size ?: 0) <= 0) {
            noOriginal++
            continue
        }
        val original = key(episode, part)
        val row = downloads[original]
        if (!planned.add(original)) {
            saved++
            continue
        }
        if (row != null && row.state !is DownloadState.Failed) {
            if (row.state == DownloadState.Queued || row.state is DownloadState.WaitingForUnmetered) {
                reserved -= row.resumableBytes(episode, part)
            }
            saved++
            continue
        }
        val item = episode to part
        missing += item
        if (row != null) resumed[item] = row.resumableBytes(episode, part)
    }
    return SeasonSave.Plan(name, missing, saved, noOriginal, free?.let { it - reserved }, quality, resumed)
}

/** Bytes as gigabytes with one decimal, as storage is sold. */
internal fun gigabytes(bytes: Long): String = "%.1f GB".format(bytes / 1e9)
