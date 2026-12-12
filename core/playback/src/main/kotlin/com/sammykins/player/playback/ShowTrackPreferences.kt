package com.sammykins.player.playback

import android.content.Context
import androidx.media3.common.C

private const val STORE = "show-track-preferences"

class LanguagePreferences(
    context: Context,
    serverId: String,
) {
    private val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private val key = "defaults:$serverId"

    var defaults: LanguageDefaults
        get() {
            val mode = store.getString("$key:mode", null)
            return LanguageDefaults(
                audio = store.getString("$key:audio", null)?.takeIf { it in languages },
                subtitles = store.getString("$key:subtitle", null)?.takeIf { it in languages },
                mode = SubtitleMode.entries.find { it.name == mode } ?: SubtitleMode.Automatic,
            )
        }
        set(value) {
            store
                .edit()
                .putString("$key:audio", value.audio)
                .putString("$key:subtitle", value.subtitles)
                .putString("$key:mode", value.mode.name)
                .apply()
        }

    companion object {
        val languages by lazy {
            java.util.Locale
                .getISOLanguages()
                .toSet()
        }
    }
}

/** Local to this installation. Audio and subtitle choices change independently. */
class ShowTrackPreferences(
    context: Context,
    serverId: String,
    showId: String,
) {
    private val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private val key = "${serverId.length}:$serverId$showId"
    private val audioKey = "$key:audio"
    private val subtitleKey = "$key:subtitle"

    internal fun applyTo(defaults: LanguageDefaults) =
        defaults.forShow(store.getString(audioKey, null), store.getString(subtitleKey, null))

    internal fun rememberLanguage(
        type: Int,
        language: String?,
    ) {
        val trackKey = if (type == C.TRACK_TYPE_AUDIO) audioKey else subtitleKey
        val tagged = language?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
        store.edit().putString(trackKey, tagged).apply()
    }

    internal fun rememberSubtitlesOff() {
        store.edit().putString(subtitleKey, "").apply()
    }

    companion object {
        /** Start Android's asynchronous load at app launch, before the first playback. */
        fun preload(context: Context) {
            context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        }
    }
}
