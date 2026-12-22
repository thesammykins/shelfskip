package com.sammykins.player.model

private val sami = Regex("""(?i)^\s*<sami\b[^<>]*>""")
private val sync = Regex("""(?i)<sync\b[^<>]*>""")
private val start = Regex("""(?i)\sstart\s*=\s*["']?(\d{1,10})["']?(?=\s|/?>)""")
private val paragraph = Regex("""(?i)<p\b[^<>]*>""")
private val channel = Regex("""(?i)\sclass\s*=\s*["']?([\w-]+)""")
private val style = Regex("""\.([\w-]+)\s*\{([^{}]*)\}""")
private val lang = Regex("""(?i)\blang\s*:\s*["']?([\w-]+)""")
private val space = Regex("""(?i)\s+|&(?:nbsp|#160|#xA0);?""")
private val tag = Regex("""<([^<>]*)>""")
private const val VTT_HEADER = "WEBVTT\n\n"

/** SAMI has a shared clock, but each paragraph class changes or clears its own language. */
internal fun String.samiToWebVtt(language: String?): ByteArray? {
    if (!sami.containsMatchIn(this)) return null
    val points = sync.findAll(this).iterator()
    if (!points.hasNext()) return null
    var point = points.next()
    val selected = samiChannel(point.range.first, language)
    val output = StringBuilder(VTT_HEADER)
    var previous = -1L
    var since = 0L
    var text = ""

    fun finish(end: Long) {
        if (text.isNotEmpty() && end > since) {
            output.appendLine("${since.timestamp()} --> ${end.timestamp()}")
            output.appendLine(text).appendLine()
        }
    }

    while (true) {
        val time =
            start
                .find(point.value)
                ?.groupValues
                ?.get(1)
                ?.toLong() ?: return null
        if (time < previous) return null
        previous = time
        val next = if (points.hasNext()) points.next() else null
        val block = substring(point.range.last + 1, next?.range?.first ?: length)
        val caption = block.caption(selected)
        if (caption != null) {
            finish(time)
            if (output.length > SubtitleSource.MAX_BYTES) return null
            since = time
            text = caption
        }
        point = next ?: break
    }
    // A file without a final blank SYNC must not leave its last caption up all film.
    finish(since + 5_000)
    if (output.length == VTT_HEADER.length) return null
    return output.toString().encodeToByteArray().takeIf { it.size <= SubtitleSource.MAX_BYTES }
}

private fun String.samiChannel(
    headerEnd: Int,
    language: String?,
): String? {
    val wanted = audioLanguage(language)
    val classes = paragraph.findAll(this, headerEnd).mapNotNull { it.channelName() }.toSet()
    if (wanted != null) {
        val languages =
            style.findAll(substring(0, headerEnd)).associate {
                it.groupValues[1].lowercase() to lang.find(it.groupValues[2])?.groupValues?.get(1)
            }
        classes.firstOrNull { languages[it]?.equals(language, true) == true }?.let { return it }
        classes.firstOrNull { audioLanguage(languages[it] ?: it.removeSuffix("cc")) == wanted }?.let { return it }
    }
    return classes.firstOrNull()
}

private fun MatchResult.channelName() =
    channel
        .find(value)
        ?.groupValues
        ?.get(1)
        ?.lowercase()

// Paragraphs and line breaks need not have closing tags. A missing language isn't a clear.
private fun String.caption(selected: String?): String? {
    val paragraphs = paragraph.findAll(this).iterator()
    val body =
        if (!paragraphs.hasNext()) {
            this
        } else {
            val match =
                paragraphs.asSequence().firstOrNull {
                    val name = it.channelName()
                    name == null || name == selected
                } ?: return null
            substring(match.range.last + 1, if (paragraphs.hasNext()) paragraphs.next().range.first else length)
        }
    return body
        .replace(space, " ")
        .replace(tag) { if (it.groupValues[1].trimEnd('/', ' ').equals("br", true)) "\n" else "" }
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")
        .replace("-->", "--&gt;")
}

private fun Long.timestamp(): String {
    fun Long.twoDigits() = toString().padStart(2, '0')
    val seconds = this / 1_000
    return "${(seconds / 3600).twoDigits()}:${(seconds / 60 % 60).twoDigits()}:${(seconds % 60).twoDigits()}." +
        (this % 1_000).toString().padStart(3, '0')
}
