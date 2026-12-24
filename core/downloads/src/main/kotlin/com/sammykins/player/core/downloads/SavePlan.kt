package com.sammykins.player.core.downloads

import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SaveState
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

/** A plan on screen, and the files behind it. */
internal class SavePlan(
    val state: SaveState.Plan,
    /** The titles it queues, in order: each has no download yet, or one that failed and resumes. */
    val missing: List<Pair<Title, MediaPart>>,
)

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
 * Plans a save of [titles] in viewing order, each with the part the original-version policy picks, or null when it
 * picks none. [rows] are the current downloads, [free] is what [volume] has free and [allowance] is what the storage
 * limit leaves, if there is one.
 */
internal fun savePlan(
    name: String,
    noun: String,
    titles: List<Pair<Title, MediaPart?>>,
    storageId: String,
    rows: List<Download>,
    free: Long?,
    quality: DownloadQuality,
    volume: DownloadVolume = DownloadVolume.Internal,
    allowance: Long? = null,
): SavePlan {
    val downloads = rows.associateBy { it.part }
    val missing = mutableListOf<Pair<Title, MediaPart>>()
    val sizes = mutableListOf<Long>()
    var saved = 0
    var noOriginal = 0

    // Waiting jobs may restart from zero. Only deduct a partial once we match its current source.
    fun reserved(row: Download) =
        when (val state = row.state) {
            DownloadState.Queued, is DownloadState.WaitingForUnmetered -> row.part.size
            is DownloadState.Downloading -> (row.part.size - state.bytes).coerceAtLeast(0)
            is DownloadState.Paused -> (row.part.size - state.bytes).coerceAtLeast(0)
            else -> 0L
        }
    var room = free?.let { it - rows.filter { row -> row.volume == volume }.sumOf(::reserved) }
    // The limit covers every volume.
    var left = allowance?.let { it - rows.sumOf(::reserved) }
    // Two titles can share a file, such as a double episode or a playlist that repeats a film; queue it once.
    val planned = mutableSetOf<OriginalPart>()
    for ((title, part) in titles) {
        if (part == null || (part.size ?: 0) <= 0) {
            noOriginal++
            continue
        }
        val original = title.saved(storageId, part, quality)
        val row = downloads[original]
        val kept = row != null && row.state !is DownloadState.Failed
        if (!planned.add(original)) {
            if (kept) saved++
            continue
        }
        if (kept) {
            val waiting = row.state == DownloadState.Queued || row.state is DownloadState.WaitingForUnmetered
            if (waiting) {
                val partial = row.resumableBytes(title, part)
                if (row.volume == volume) room = room?.plus(partial)
                left = left?.plus(partial)
            }
            saved++
            continue
        }
        missing += title to part
        // A partial on another volume starts again on this one.
        sizes += original.size - if (row?.volume == volume) row.resumableBytes(title, part) else 0L
    }
    val limited = left != null && room != null && left < room
    val originals = missing.sumOf { (_, part) -> requireNotNull(part.size) }
    val state =
        SaveState.Plan(name, noun, sizes, originals, saved, noOriginal, if (limited) left else room, quality, limited)
    return SavePlan(state, missing)
}

/** The download that keeps [part] of this title on the server or viewer [storageId]. */
fun Title.saved(
    storageId: String,
    part: MediaPart,
    quality: DownloadQuality,
): OriginalPart {
    val bytes = quality.estimate(durationMs, requireNotNull(part.size))
    return originalPart(storageId, part.titleId ?: id, part.id, bytes).copy(quality = quality)
}
