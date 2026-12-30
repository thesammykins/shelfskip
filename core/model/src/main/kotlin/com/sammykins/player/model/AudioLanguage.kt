package com.sammykins.player.model

import java.util.Locale

private val isoLanguages by lazy {
    buildMap {
        for (code in Locale.getISOLanguages()) {
            val locale = Locale.forLanguageTag(code)
            // Android lists "und". An undetermined language must match a server that sends none.
            if (locale.language.isEmpty()) continue
            put(code, locale.language)
            put(locale.isO3Language, locale.language)
        }
        // Bibliographic aliases still common in Matroska files.
        putAll(mapOf("fre" to "fr", "ger" to "de", "chi" to "zh", "dut" to "nl", "cze" to "cs", "gre" to "el"))
    }
}

fun audioLanguage(tag: String?): String? = tag?.substringBefore('-')?.lowercase()?.let(isoLanguages::get)

fun String?.isCommentary() = this?.contains("commentary", ignoreCase = true) == true
