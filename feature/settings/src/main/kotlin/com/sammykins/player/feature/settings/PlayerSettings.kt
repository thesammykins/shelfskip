package com.sammykins.player.feature.settings

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.sammykins.player.core.designsystem.LayoutSetting
import com.sammykins.player.core.designsystem.PanelTheme
import com.sammykins.player.core.designsystem.PosterBackground
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.DownloadLimit
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.FilmTrailers
import com.sammykins.player.model.HideControls
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.ResumeRewind
import com.sammykins.player.model.SkipLength
import com.sammykins.player.model.StillWatching
import com.sammykins.player.model.StreamConversion
import com.sammykins.player.model.SubtitleProvider
import com.sammykins.player.playback.BufferSize
import com.sammykins.player.playback.DialogueBoost
import com.sammykins.player.playback.PictureFit
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.SubtitleStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** How much server artwork stays on the device. */
enum class SavedArtwork(
    val label: String,
) {
    Library("Whole library"),
    Home("Home only"),
    None("Don’t save"),
}

/** The look the app is set to. Material and Automatic are the defaults on every device. */
data class Settings(
    val theme: PanelTheme = PanelTheme.Material,
    val background: PosterBackground = PosterBackground.Grain,
    val layout: LayoutSetting = LayoutSetting.Automatic,
    val profile: ProfileSetting = ProfileSetting.Automatic,
    val playback: PlaybackOutput = PlaybackOutput(),
    val quality: PlaybackQuality = PlaybackQuality(),
    val conversion: StreamConversion = StreamConversion(),
    val downloadQuality: DownloadQuality = DownloadQuality.Original,
    val downloadLimit: DownloadLimit = DownloadLimit.None,
    val cues: PlaybackCues = PlaybackCues(),
    val unmeteredDownloads: Boolean = false,
    val savedArtwork: SavedArtwork = SavedArtwork.Library,
    val parties: Boolean = true,
    /** Off until asked for: with it off the app never looks for AirPlay receivers. */
    val airPlay: Boolean = false,
    /** Unset pauses on lock and offers the choice when the viewer returns. */
    val playWithScreenOff: Boolean? = null,
)

/**
 * The stored settings. Keep one per process: `app` holds it, reads [values] to theme the app, and
 * passes it to the Settings route. A stored value this build doesn't know reads as its default.
 */
class PlayerSettings(
    context: Context,
) {
    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.applicationContext.preferencesDataStoreFile("settings") }

    val values: Flow<Settings> =
        store.data
            .map { prefs ->
                Settings(
                    parties = prefs[Parties] ?: true,
                    airPlay = prefs[AirPlay] ?: false,
                    playWithScreenOff = prefs[PlayWithScreenOff],
                    theme = prefs[Theme].parse(PanelTheme.Material),
                    background = prefs[CatalogBackground].parse(PosterBackground.Grain),
                    layout = prefs[Layout].parse(LayoutSetting.Automatic),
                    profile = prefs[Profile].parse(ProfileSetting.Automatic),
                    playback =
                        PlaybackOutput(
                            // Android 12 has its own setting for a change that blanks the TV. Before that, ask.
                            matchFrameRate = prefs[MatchFrameRate] ?: (Build.VERSION.SDK_INT >= 31),
                            audioPassthrough = prefs[AudioPassthrough] ?: true,
                            speed = prefs[Speed].parse(PlaybackSpeed.Normal),
                            subtitleProvider = prefs[Provider].parse(SubtitleProvider.Plex),
                            dialogue = prefs[Dialogue].parse(DialogueBoost.Off),
                            pictureFit = prefs[Picture].parse(PictureFit.Fit),
                            buffer = BufferSize.entries.find { it.name == prefs[Buffer] },
                            subtitles =
                                SubtitleStyle(
                                    size = prefs[Size].parse(SubtitleStyle.Size.Original),
                                    colour = prefs[Colour].parse(SubtitleStyle.Colour.Original),
                                    background = prefs[Background].parse(SubtitleStyle.Background.Original),
                                    position = prefs[Position].parse(SubtitleStyle.Position.Original),
                                ),
                        ),
                    quality = readQuality(prefs),
                    conversion =
                        StreamConversion(
                            compatibility = prefs[Compatibility].parse(ConversionPermission.Ask),
                            autoQuality = prefs[AutoQuality].parse(ConversionPermission.Ask),
                        ),
                    downloadQuality = prefs[Download].parse(DownloadQuality.Original),
                    downloadLimit = prefs[Limit].parse(DownloadLimit.None),
                    cues =
                        PlaybackCues(
                            autoplay = prefs[Autoplay].parse(EpisodeAutoplay.Ten),
                            intro = prefs[SkipIntro].parse(MarkerSkip.Manual),
                            credits = prefs[SkipCredits].parse(MarkerSkip.Manual),
                            stillWatching = prefs[AskStillWatching].parse(StillWatching.Two),
                            skipBack = prefs[SkipBack].parse(SkipLength.Ten),
                            skipForward = prefs[SkipForward].parse(SkipLength.Ten),
                            rewind = prefs[Rewind].parse(ResumeRewind.Off),
                            swipeLevels = prefs[SwipeLevels] ?: false,
                            trailers = prefs[Trailers].parse(FilmTrailers.Off),
                            hideControls = prefs[Hide].parse(HideControls.Six),
                        ),
                    unmeteredDownloads = prefs[UnmeteredDownloads] ?: false,
                    savedArtwork = prefs[Artwork].parse(SavedArtwork.Library),
                )
            }.distinctUntilChanged()

    suspend fun setTheme(theme: PanelTheme) = store.edit { it[Theme] = theme.name }

    suspend fun setBackground(background: PosterBackground) = store.edit { it[CatalogBackground] = background.name }

    suspend fun setParties(enabled: Boolean) = store.edit { it[Parties] = enabled }

    suspend fun setAirPlay(enabled: Boolean) = store.edit { it[AirPlay] = enabled }

    suspend fun setPlayWithScreenOff(enabled: Boolean) {
        store.edit { it[PlayWithScreenOff] = enabled }
    }

    suspend fun setConversion(
        rule: ConversionRule,
        permission: ConversionPermission,
    ) {
        val key =
            when (rule) {
                ConversionRule.Compatibility -> Compatibility
                ConversionRule.AutoQuality -> AutoQuality
            }
        store.edit { it[key] = permission.name }
    }

    suspend fun setDownloadQuality(quality: DownloadQuality) = store.edit { it[Download] = quality.name }

    suspend fun setDownloadLimit(limit: DownloadLimit) = store.edit { it[Limit] = limit.name }

    suspend fun setUnmeteredDownloads(enabled: Boolean) = store.edit { it[UnmeteredDownloads] = enabled }

    suspend fun setSavedArtwork(value: SavedArtwork) = store.edit { it[Artwork] = value.name }

    suspend fun setQuality(quality: PlaybackQuality) =
        store.edit {
            it[Lowest] = quality.lowest.name
            it[Highest] = quality.highest.name
        }

    private fun readQuality(prefs: Preferences): PlaybackQuality {
        val low = prefs[Lowest].parse(Resolution.SD)
        val high = prefs[Highest].parse(Resolution.UHD)
        return if (low != Resolution.UNKNOWN &&
            high.ordinal <= low.ordinal
        ) {
            PlaybackQuality(low, high)
        } else {
            PlaybackQuality()
        }
    }

    suspend fun setLayout(layout: LayoutSetting) = store.edit { it[Layout] = layout.name }

    suspend fun setProfile(profile: ProfileSetting) = store.edit { it[Profile] = profile.name }

    suspend fun setCues(cues: PlaybackCues) =
        store.edit {
            it[Autoplay] = cues.autoplay.name
            it[SkipIntro] = cues.intro.name
            it[SkipCredits] = cues.credits.name
            it[AskStillWatching] = cues.stillWatching.name
            it[SkipBack] = cues.skipBack.name
            it[SkipForward] = cues.skipForward.name
            it[Rewind] = cues.rewind.name
            it[SwipeLevels] = cues.swipeLevels
            it[Trailers] = cues.trailers.name
            it[Hide] = cues.hideControls.name
        }

    /** Read when an original opens, so a change applies to the next playback. */
    suspend fun setPlayback(playback: PlaybackOutput) =
        store.edit {
            it[MatchFrameRate] = playback.matchFrameRate
            it[AudioPassthrough] = playback.audioPassthrough
            it[Speed] = playback.speed.name
            it[Provider] = playback.subtitleProvider.name
            it[Dialogue] = playback.dialogue.name
            it[Picture] = playback.pictureFit.name
            playback.buffer?.let { size -> it[Buffer] = size.name }
            it[Size] = playback.subtitles.size.name
            it[Colour] = playback.subtitles.colour.name
            it[Background] = playback.subtitles.background.name
            it[Position] = playback.subtitles.position.name
        }

    private companion object {
        val UnmeteredDownloads = booleanPreferencesKey("unmetered_downloads")
        val Limit = stringPreferencesKey("download_limit")
        val Artwork = stringPreferencesKey("saved_artwork")
        val Theme = stringPreferencesKey("theme")
        val CatalogBackground = stringPreferencesKey("catalog_background")
        val Parties = booleanPreferencesKey("watch_parties")
        val AirPlay = booleanPreferencesKey("airplay")
        val PlayWithScreenOff = booleanPreferencesKey("play_with_screen_off")
        val Layout = stringPreferencesKey("layout")
        val Profile = stringPreferencesKey("profile")
        val MatchFrameRate = booleanPreferencesKey("match_frame_rate")
        val AudioPassthrough = booleanPreferencesKey("audio_passthrough")
        val Speed = stringPreferencesKey("playback_speed")
        val Provider = stringPreferencesKey("subtitle_provider")
        val Dialogue = stringPreferencesKey("dialogue_boost")
        val Picture = stringPreferencesKey("picture_size")
        val Buffer = stringPreferencesKey("buffer_size")
        val Hide = stringPreferencesKey("hide_controls")
        val Size = stringPreferencesKey("subtitle_size")
        val Colour = stringPreferencesKey("subtitle_colour")
        val Background = stringPreferencesKey("subtitle_background")
        val Position = stringPreferencesKey("subtitle_position")
        val Lowest = stringPreferencesKey("lowest_resolution")
        val Highest = stringPreferencesKey("highest_resolution")
        val Compatibility = stringPreferencesKey("convert_if_original_fails")
        val AutoQuality = stringPreferencesKey("auto_quality")
        val Download = stringPreferencesKey("download_quality")
        val Autoplay = stringPreferencesKey("episode_autoplay")
        val SkipIntro = stringPreferencesKey("skip_intro")
        val SkipCredits = stringPreferencesKey("skip_credits")
        val AskStillWatching = stringPreferencesKey("still_watching")
        val SkipBack = stringPreferencesKey("skip_back")
        val SkipForward = stringPreferencesKey("skip_forward")
        val Rewind = stringPreferencesKey("rewind_on_resume")
        val SwipeLevels = booleanPreferencesKey("swipe_brightness_volume")
        val Trailers = stringPreferencesKey("trailers_before_films")
    }
}

private inline fun <reified T : Enum<T>> String?.parse(default: T): T =
    enumValues<T>().firstOrNull { it.name == this } ?: default
