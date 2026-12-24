package com.sammykins.player.playback

import android.content.Context
import android.util.Pair
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.model.audioLanguage
import com.sammykins.player.model.isCommentary

internal fun Format.audioKey() = "$id:$language:$sampleMimeType:$channelCount:$roleFlags:$label"

internal fun Original.rolesFor(
    format: Format,
    text: Boolean,
): TrackRoles? {
    if (roles.isEmpty() || format.id?.startsWith(SIDECAR_PREFIX) == true) return null
    val language = if (text) format.language?.substringBefore('-') else audioLanguage(format.language)
    val channels = if (text) null else format.channelCount.takeIf { it > 0 } ?: return null
    return roles[TrackSignature(language ?: return null, format.label?.takeIf(String::isNotBlank), channels)]
}

private enum class Priority { Commentary, Fallback, Language, Original, Preferred, Selected }

private fun Original.priority(
    format: Format,
    preferred: String?,
    selected: String?,
): Priority {
    if (selected != null && format.audioKey() == selected) return Priority.Selected
    val flags = rolesFor(format, false)
    val language = audioLanguage(format.language)
    return when {
        flags?.commentary == true || format.roleFlags and C.ROLE_FLAG_COMMENTARY != 0 ||
            format.label.isCommentary() -> Priority.Commentary

        preferred != null && preferred == language -> Priority.Preferred

        flags?.dubbed == true || format.roleFlags and C.ROLE_FLAG_DUB != 0 -> Priority.Fallback

        flags?.original == true -> Priority.Original

        language != null && language == originalLanguage -> Priority.Language

        else -> Priority.Fallback
    }
}

/** Media3 resolves explicit overrides first, then audio, then subtitles, before the first frame. */
@OptIn(UnstableApi::class)
internal class LanguageSelector(
    context: Context,
    private val defaults: LanguageDefaults,
    @Volatile var original: Original,
    private val preferences: ShowTrackPreferences?,
) : DefaultTrackSelector(context) {
    @Volatile private var pickedAudio: Format? = null

    @Volatile private var pickedText: Format? = null

    /** An override holds for one file, so a split film needs the choice again in the next. */
    fun picked(
        group: Tracks.Group,
        index: Int,
    ) {
        if ((original as? Original.Stream)?.rest.isNullOrEmpty()) return
        when (group.type) {
            C.TRACK_TYPE_AUDIO -> pickedAudio = group.getTrackFormat(index)
            C.TRACK_TYPE_TEXT -> pickedText = group.getTrackFormat(index)
        }
    }

    override fun selectAudioTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        mixedSupports: IntArray,
        params: Parameters,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        val source = original
        val selected = preferences?.selectedAudio ?: pickedAudio?.audioKey()
        val preferred = audioLanguage(defaults.audio)
        val priorities = mutableMapOf<Format, Priority>()
        // Media3 keeps an extra supports entry for unmapped groups. It has no renderer.
        val renderers = 0 until mappedTrackInfo.rendererCount
        for (renderer in renderers) {
            if (mappedTrackInfo.getRendererType(renderer) != C.TRACK_TYPE_AUDIO) continue
            val groups = mappedTrackInfo.getTrackGroups(renderer)
            for (g in 0 until groups.length) {
                val group = groups[g]
                for (t in 0 until group.length) {
                    if (mappedTrackInfo.getTrackSupport(renderer, g, t) != C.FORMAT_HANDLED) continue
                    val format = group.getFormat(t)
                    priorities[format] = source.priority(format, preferred, selected)
                }
            }
        }
        // Leave quality, renderer constraints and tie-breaking to Media3 within the best playable tier.
        val best = priorities.values.maxOrNull()
        if (best != null && priorities.values.any { it != best }) {
            val filtered =
                Array(rendererFormatSupports.size) { r ->
                    val supports = rendererFormatSupports[r]
                    if (r !in renderers ||
                        mappedTrackInfo.getRendererType(r) != C.TRACK_TYPE_AUDIO
                    ) {
                        return@Array supports
                    }
                    Array(supports.size) { g ->
                        val group = mappedTrackInfo.getTrackGroups(r)[g]
                        IntArray(group.length) { t ->
                            val priority = priorities[group.getFormat(t)]
                            if (priority == best) supports[g][t] else C.FORMAT_UNSUPPORTED_TYPE
                        }
                    }
                }
            val choice =
                super.selectAudioTrack(
                    mappedTrackInfo,
                    filtered,
                    mixedSupports,
                    params,
                )
            if (choice != null) return choice
        }
        return super.selectAudioTrack(
            mappedTrackInfo,
            rendererFormatSupports,
            mixedSupports,
            params,
        )
    }

    override fun selectTextTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        pickedText?.language?.let { language ->
            val wanted = params.buildUpon().setPreferredTextLanguage(language).build()
            return super.selectTextTrack(mappedTrackInfo, rendererFormatSupports, wanted, selectedAudioLanguage)
        }
        val choice =
            super.selectTextTrack(mappedTrackInfo, rendererFormatSupports, params, selectedAudioLanguage) ?: return null
        val track = choice.first
        return choice.takeIf {
            defaults.accepts(
                selectedAudioLanguage,
                track.group.getFormat(track.tracks.first()).language,
            )
        }
    }
}
