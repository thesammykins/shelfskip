package com.sammykins.player.diagnostics

import java.io.Closeable

/**
 * What the Report a problem page shows and the one phone page behind it. The address on screen is
 * read from the open page, so there is never a listener without a visible code or a code without
 * a listener. Calls may come from any thread; slow work that finishes late is dropped.
 */
class ReportSession(
    private val openPage: (report: String) -> ReportPage?,
) : Closeable {
    enum class Note { Copied, Saved, NotSaved, NoNetwork }

    data class State(
        val text: String,
        val hasEvents: Boolean,
        val note: Note? = null,
        /** The address a phone can open, while its code is on screen. */
        val phonePage: String? = null,
    )

    private var shown: State? = null
    private var page: ReportPage? = null

    // Every request for a code, and everything that withdraws one, takes the next number.
    private var request = 0

    /** Null until the first report loads. */
    val state: State? @Synchronized get() = shown?.copy(phonePage = page?.url)

    /** A freshly built report replaces the last one, its note and its code. */
    @Synchronized
    fun loaded(
        text: String,
        hasEvents: Boolean,
    ) {
        withdraw()
        shown = State(text, hasEvents)
    }

    @Synchronized
    fun copied(text: String) = note(text, Note.Copied)

    @Synchronized
    fun saved(
        text: String,
        ok: Boolean,
    ) = note(text, if (ok) Note.Saved else Note.NotSaved)

    /** A note about a report that is no longer the one on screen says nothing true. */
    private fun note(
        text: String,
        note: Note,
    ) {
        shown = shown?.takeIf { it.text == text }?.copy(note = note) ?: shown
    }

    /** One press of Show code: the report it was for and its place in line. */
    class CodeRequest internal constructor(
        internal val number: Int,
        internal val text: String,
    )

    /**
     * Takes a place in line for a code, on the caller's thread and before any work is handed off, so
     * a hide that arrives while that work is still queued withdraws this request too.
     */
    @Synchronized
    fun requestCode(): CodeRequest? {
        val text = shown?.text ?: return null
        withdraw()
        return CodeRequest(request, text)
    }

    /** Starts the listener for [asked]. Blocks while it starts, so call it off the main thread. */
    fun open(asked: CodeRequest) {
        // Withdrawn while this call was waiting to run: nothing to start.
        if (synchronized(this) { asked.number != request }) return
        val opened =
            try {
                openPage(asked.text)
            } catch (_: java.io.IOException) {
                null
            }
        synchronized(this) {
            // Hidden, cleared, reloaded or asked again while the listener was starting.
            if (asked.number != request || shown?.text != asked.text) {
                opened?.close()
                return
            }
            page = opened
            shown = shown?.copy(note = Note.NoNetwork.takeIf { opened == null })
        }
    }

    @Synchronized
    fun hideCode() = withdraw()

    /** Hides the code only if [url] is still the one showing, for a timer that outlived its code. */
    @Synchronized
    fun expire(url: String) {
        if (page?.url == url) withdraw()
    }

    private fun withdraw() {
        request += 1
        page?.close()
        page = null
    }

    override fun close() = hideCode()
}
