package com.sammykins.player.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.model.isCommentary
import java.util.Locale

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
        val languages by lazy { Locale.getISOLanguages().toSet() }

        fun orderedLanguages(): List<String> {
            val first = listOf(Locale.getDefault().language, "en").distinct().filter { it in languages }
            return first + (languages - first.toSet()).sortedBy { Locale.forLanguageTag(it).displayLanguage }
        }
    }
}

/** Local to this installation. Audio and subtitle choices change independently. */
class ShowTrackPreferences(
    context: Context,
    serverId: String,
    title: Title,
) {
    private val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private val scope = "${serverId.length}:$serverId"
    internal val seriesName = (title.kind as? TitleKind.Episode)?.show?.takeIf(String::isNotBlank)
    private val show =
        when (val kind = title.kind) {
            is TitleKind.Show -> title.guid ?: title.id
            is TitleKind.Episode -> kind.showId
            else -> null
        }?.takeIf(String::isNotBlank)?.let { "$scope$it" }
    private val item = "title:$scope${title.guid ?: title.id}"
    private val audioKey = "$item:audio"
    private val subtitleKey = show?.let { "$it:subtitle" }
    private val promptKey = show?.takeIf { title.kind is TitleKind.Episode }?.let { "$it:askedAudio" }
    internal val selectedAudio get() = store.getString("$item:track", null)

    // Older versions stored the last episode's language under this series key.
    val seriesAudio: SeriesAudio?
        get() {
            val key = show ?: return null
            val saved = store.getString("$key:audio", null)
            if (saved == "") return SeriesAudio.Original
            return audioLanguage(saved)?.let { SeriesAudio.Language(it) } ?: SeriesAudio.FollowPlayback
        }

    fun setSeriesAudio(choice: SeriesAudio) {
        val key = requireNotNull(show)
        val value =
            when (choice) {
                SeriesAudio.FollowPlayback -> null
                SeriesAudio.Original -> ""
                is SeriesAudio.Language -> requireNotNull(audioLanguage(choice.code))
            }
        store.edit().putString("$key:audio", value).apply()
    }

    /** Consume on display so dismissing the question also counts as “Just this once”. */
    internal fun takeSeriesAudioOffer(
        track: PlaybackTrack,
        previousLanguage: String?,
    ): SeriesAudio.Language? {
        val key = promptKey ?: return null
        if (track.selected || track.commentary || track.label.isCommentary() ||
            track.mime?.startsWith("audio/") != true
        ) {
            return null
        }
        val code = audioLanguage(track.language) ?: return null
        if (code == audioLanguage(previousLanguage) || store.getBoolean(key, false)) return null
        val choice = SeriesAudio.Language(code)
        if (choice == seriesAudio) return null
        store.edit().putBoolean(key, true).apply()
        return choice
    }

    internal fun applyTo(defaults: LanguageDefaults): LanguageDefaults {
        val preferred =
            when (val choice = seriesAudio) {
                null, SeriesAudio.FollowPlayback -> defaults.audio
                SeriesAudio.Original -> null
                is SeriesAudio.Language -> choice.code
            }
        return defaults.forShow(
            store.getString(audioKey, null) ?: preferred,
            subtitleKey?.let { store.getString(it, null) },
        )
    }

    internal fun rememberLanguage(
        type: Int,
        format: Format,
    ) {
        val tagged = format.language?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
        if (type == C.TRACK_TYPE_AUDIO) {
            store
                .edit()
                .putString(audioKey, tagged)
                .putString("$item:track", format.audioKey())
                .apply()
        } else {
            subtitleKey?.let { store.edit().putString(it, tagged).apply() }
        }
    }

    internal fun rememberSubtitlesOff() {
        subtitleKey?.let { store.edit().putString(it, "").apply() }
    }

    companion object {
        /** Start Android's asynchronous load at app launch, before the first playback. */
        fun preload(context: Context) {
            context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        }
    }
}
