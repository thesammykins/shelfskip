package com.sammykins.player.playback

import android.content.Context
import android.util.Pair
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection

/** Media3 has already resolved audio and explicit overrides here, before the first frame. */
@OptIn(UnstableApi::class)
internal class LanguageSelector(
    context: Context,
    private val defaults: LanguageDefaults,
) : DefaultTrackSelector(context) {
    override fun selectTextTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): Pair<ExoTrackSelection.Definition, Int>? {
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
