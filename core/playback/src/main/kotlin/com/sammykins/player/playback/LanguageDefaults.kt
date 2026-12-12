package com.sammykins.player.playback

import java.util.Locale

enum class SubtitleMode { Automatic, Off, Foreign, Always }

data class LanguageDefaults(
    val audio: String? = null,
    val subtitles: String? = null,
    val mode: SubtitleMode = SubtitleMode.Automatic,
) {
    internal fun forShow(
        showAudio: String?,
        showSubtitle: String?,
    ) = copy(
        audio = showAudio ?: audio,
        subtitles = showSubtitle ?: subtitles,
        mode =
            when (showSubtitle) {
                null -> mode
                "" -> SubtitleMode.Off
                else -> SubtitleMode.Automatic
            },
    )

    internal val textLanguage get() = subtitles ?: Locale.getDefault().language

    // Media3 normalises ISO 639 codes on Format. A missing tag isn't evidence of foreign dialogue.
    internal fun accepts(
        selectedAudio: String?,
        selectedText: String?,
    ): Boolean {
        val language = selectedAudio?.substringBefore('-')
        return when (mode) {
            SubtitleMode.Automatic -> {
                true
            }

            SubtitleMode.Off -> {
                false
            }

            SubtitleMode.Foreign -> {
                !language.isNullOrBlank() && language != "und" && language != textLanguage &&
                    selectedText?.substringBefore('-') == textLanguage
            }

            SubtitleMode.Always -> {
                selectedText?.substringBefore('-') == textLanguage.substringBefore('-')
            }
        }
    }
}
