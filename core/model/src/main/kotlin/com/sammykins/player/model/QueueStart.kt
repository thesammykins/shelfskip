package com.sammykins.player.model

/** Titles one queue takes from a library. Longer than anyone watches in a sitting. */
const val QUEUE_LIMIT = 200

/** Where a queued title starts: its file and place, with the details already read for it. */
class QueueStart(
    val titleId: String,
    val partId: String,
    val startMs: Long,
    val details: TitleDetails,
)

/**
 * Null when none of [title]'s files fits this quality. With [resume] a title stands for every cut and starts in the
 * one the viewer stopped partway through, unless [exact] keeps to the file a playlist names.
 */
fun PlaybackQuality.start(
    title: Title,
    details: TitleDetails,
    resume: Boolean,
    exact: Boolean = false,
): QueueStart? {
    val listed = details.cut(title.id)
    val cut = if (exact || !resume) listed else details.resumed ?: listed
    val part = preferred(cut.versions) ?: return null
    val found = cut.title
    val partway = resume && !found.watched && found.offsetMs in 1 until found.durationMs
    return QueueStart(part.titleId ?: found.id, part.id, if (partway) found.offsetMs else 0L, details)
}
