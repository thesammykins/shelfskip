package com.sammykins.player.diagnostics

/** The part of the app an event came from. */
enum class Area { App, Playback, Downloads, Cast, Account, Updates }

/** Which media service a player opened for, never which server. */
enum class Provider { Plex, Jellyfin }

/**
 * Everything an event may say about itself, and the shape each value must have. A report can hold
 * nothing that has no entry here. A name comes only from an enum constant in the app's code, and
 * the exception fields only from [Values.thrown], so neither can carry text from a server or a file.
 */
enum class Field(
    internal val key: String,
    shape: String,
    internal val from: From = From.Text,
) {
    Provider("provider", NAME, From.Name),
    Source("source", NAME, From.Name),
    Reason("reason", NAME, From.Name),
    Recovery("recovery", NAME, From.Name),

    /** How far a cast got before it failed. */
    Stage("stage", NAME, From.Name),

    /** The kind of stream a cast sent: an original's format or a conversion. Never which stream. */
    Quality("quality", NAME, From.Name),

    /** What a receiver says it needs before it plays, such as a code or a password. Never which receiver. */
    Receiver("receiver", NAME, From.Name),

    /** How many receivers a picker could offer, and how many it could only name. Too short to hold a code. */
    Receivers("receivers", COUNT, From.Number),
    Restricted("restricted", COUNT, From.Number),

    /** Whether the receiver fetched any of the stream. */
    Served("served", "yes|no", From.Flag),
    Error("error", "ERROR_CODE_[A-Z0-9_]+"),
    HttpStatus("http", "[1-5]\\d\\d", From.Number),
    Container("container", "(video|audio|application)/[a-z0-9.+-]+"),
    Video("video", "video/[a-z0-9.+-]+"),
    Width("width", NUMBER, From.Number),
    Height("height", NUMBER, From.Number),
    FrameRate("fps", NUMBER, From.Number),
    Range("range", NAME, From.Name),
    Audio("audio", "audio/[a-z0-9.+-]+"),
    Channels("channels", NUMBER, From.Number),
    Decoder("decoder", "(c2|OMX|omx)\\.[A-Za-z0-9._-]+|[Ff]fmpeg[A-Za-z]*"),
    Passthrough("passthrough", "yes|no", From.Flag),
    Exception("exception", CLASS, From.Thrown),
    Cause("cause", CLASS, From.Thrown),
    Frames("at", "$FRAME(,$FRAME){0,${MAX_FRAMES - 1}}", From.Thrown),
    ;

    internal enum class From { Text, Name, Number, Flag, Thrown }

    private val shape = Regex(shape)

    internal fun accepts(value: String) =
        value.length <= MAX_VALUE && shape.matches(value) && (from != From.Text || Safe.of(value) != null)

    internal companion object {
        val byKey = entries.associateBy { it.key }
    }
}

private const val NAME = "[A-Z][A-Za-z0-9]{0,39}"
private const val MAX_VALUE = 900
private const val NUMBER = "\\d{1,6}"
private const val COUNT = "\\d{1,3}"
private const val CLASS = "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z0-9_$]+){1,12}"
internal const val FRAME = "[A-Za-z0-9_$]{1,60}\\.[A-Za-z0-9_$<>]{1,40}:\\d{1,6}"
internal const val MAX_FRAMES = 8

/**
 * A short machine word from a fixed vocabulary: an enum name, a Media3 error name, a MIME type, a
 * decoder or exception class name. The filter is a backstop for a caller's mistake, so a value
 * that could be an address, a token or an identifier becomes nothing.
 */
@JvmInline
value class Safe private constructor(
    val text: String,
) {
    override fun toString() = text

    companion object {
        private const val MAX = 80
        private val shape = Regex("[A-Za-z][A-Za-z0-9_.$/+-]*")
        private val address = Regex("\\d+\\.\\d+\\.\\d+")

        // Tokens and machine identifiers are long runs that mix letters and digits; words are not.
        private val opaque = Regex("(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{12,}")

        fun of(raw: String?): Safe? {
            if (raw == null || raw.length > MAX || !shape.matches(raw)) return null
            if ("//" in raw || address.containsMatchIn(raw) || opaque.containsMatchIn(raw)) return null
            return Safe(raw)
        }
    }
}

/** Collects one event's values. A value its field does not accept is left out. */
class Values internal constructor() {
    internal val pairs = LinkedHashMap<Field, String>()

    private fun put(
        field: Field,
        from: Field.From,
        value: String?,
    ) {
        if (value != null && field.from == from && field.accepts(value)) pairs[field] = value
    }

    /** A machine word Media3 or Android made, such as an error name, a MIME type or a decoder. */
    fun word(
        field: Field,
        value: String?,
    ) = put(field, Field.From.Text, value)

    /** One of the app's own enum constants. */
    fun name(
        field: Field,
        value: Enum<*>?,
    ) = put(field, Field.From.Name, value?.name)

    fun number(
        field: Field,
        value: Number?,
    ) = put(
        field,
        Field.From.Number,
        value?.toDouble()?.takeIf { it.isFinite() && it >= 0 }?.let { Math.round(it).toString() },
    )

    fun flag(
        field: Field,
        value: Boolean,
    ) = put(field, Field.From.Flag, if (value) "yes" else "no")

    /** The exception's class, its root cause's class and where it was thrown. Never a message. */
    fun thrown(error: Throwable) {
        put(Field.Exception, Field.From.Thrown, error.javaClass.name)
        val root = generateSequence(error) { it.cause }.take(MAX_CAUSES).last()
        if (root !== error) put(Field.Cause, Field.From.Thrown, root.javaClass.name)
        val one = Regex(FRAME)
        put(
            Field.Frames,
            Field.From.Thrown,
            root.stackTrace
                .asSequence()
                .take(MAX_FRAMES)
                .map { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber.coerceAtLeast(0)}" }
                .filter(one::matches)
                .joinToString(","),
        )
    }

    private companion object {
        const val MAX_CAUSES = 8
    }
}

/** One recorded event, as read back from the record. */
class Event internal constructor(
    val atMillis: Long,
    val area: Area,
    val name: String,
    val values: Map<Field, String>,
) {
    internal fun line(): String =
        buildString {
            append(atMillis)
                .append('\t')
                .append(area.name)
                .append('\t')
                .append(name)
            values.forEach { (field, value) -> append('\t').append(field.key).append('=').append(value) }
        }

    internal companion object {
        val names = Regex("[a-z]+(-[a-z]+){0,3}")

        /** Reads one stored line, keeping only what the allowlist would still accept today. */
        fun parse(line: String): Event? {
            val parts = line.split('\t')
            if (parts.size < 3) return null
            val at = parts[0].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val area = Area.entries.firstOrNull { it.name == parts[1] } ?: return null
            val name = parts[2].takeIf(names::matches) ?: return null
            val values = LinkedHashMap<Field, String>()
            for (part in parts.drop(3)) {
                val field = Field.byKey[part.substringBefore('=')] ?: continue
                val value = part.substringAfter('=', "")
                if (field.accepts(value)) values[field] = value
            }
            return Event(at, area, name, values)
        }
    }
}
