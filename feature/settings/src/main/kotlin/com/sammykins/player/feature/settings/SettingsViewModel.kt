package com.sammykins.player.feature.settings

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.LayoutSetting
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PanelTheme
import com.sammykins.player.core.designsystem.PosterBackground
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.core.designsystem.rememberAttachedDisplay
import com.sammykins.player.diagnostics.Diagnostics
import com.sammykins.player.diagnostics.ReportPage
import com.sammykins.player.diagnostics.ReportSession
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.DownloadLimit
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.PlaybackOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import com.sammykins.player.diagnostics.report as buildReport

class SettingsViewModel(
    private val settings: PlayerSettings,
    private val preferences: LanguagePreferences,
    private val onDownloadNetworkChange: suspend () -> Unit,
    private val artwork: ArtworkStore,
) : ViewModel() {
    var artworkBytes by mutableLongStateOf(0L)
        private set

    init {
        // The size follows a changed choice, and background saving while the page is open.
        viewModelScope.launch {
            while (true) {
                artworkBytes = artwork.size()
                delay(2_000)
            }
        }
    }

    /** On a full disk the choice stays as it was, and so does the page. */
    private fun save(write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                write()
            } catch (e: IOException) {
                Log.w("Settings", "Couldn't save a setting", e)
            }
        }
    }

    fun setSavedArtwork(value: SavedArtwork) {
        save { settings.setSavedArtwork(value) }
    }

    fun clearArtwork() {
        viewModelScope.launch {
            artwork.clear()
            artworkBytes = artwork.size()
        }
    }

    var languages by mutableStateOf(preferences.defaults)
        private set

    fun changeLanguages(value: LanguageDefaults) {
        preferences.defaults = value
        languages = value
    }

    val values: StateFlow<Settings?> =
        settings.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    internal val updates = AppUpdater(viewModelScope)

    private val session = ReportSession { text -> ReportPage.localAddress()?.let { ReportPage(text, it) } }

    internal var problem by mutableStateOf<ReportState>(ReportState.Loading)
        private set

    /** Always reads the session, so work that finishes late can never put back what it started with. */
    private fun showProblem() {
        problem = session.state?.let { ReportState.Ready(it.text, it.hasEvents, it.note, it.phonePage) }
            ?: ReportState.Loading
    }

    /** Builds the report from the local record. Nothing leaves the device here. */
    internal fun loadReport(context: Context) {
        val app = context.applicationContext
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val events = Diagnostics.log?.events().orEmpty()
                session.loaded(buildReport(app.deviceDetails(), events), events.isNotEmpty())
            }
            showProblem()
        }
    }

    internal fun onReport(
        action: ReportAction,
        context: Context,
    ) {
        val text = (problem as? ReportState.Ready)?.text ?: return
        val app = context.applicationContext
        when (action) {
            ReportAction.Share -> {
                // A device with nothing to share to still gets the text somewhere it can paste from.
                if (!context.shareReport(text)) onReport(ReportAction.Copy, context)
            }

            ReportAction.Copy -> {
                app.copyReport(text)
                session.copied(text)
            }

            ReportAction.Save -> {
                viewModelScope.launch {
                    session.saved(text, withContext(Dispatchers.IO) { app.saveReport(text) })
                    showProblem()
                }
            }

            ReportAction.ShowCode -> {
                // Asked here, before the work is queued, so a hide that lands first also withdraws it.
                val asked = session.requestCode() ?: return
                viewModelScope.launch {
                    withContext(Dispatchers.IO) { session.open(asked) }
                    showProblem()
                    val url = session.state?.phonePage ?: return@launch
                    delay(ReportPage.LIFETIME_MILLIS)
                    session.expire(url)
                    showProblem()
                }
            }

            ReportAction.HideCode -> {
                session.hideCode()
            }

            ReportAction.Clear -> {
                session.hideCode()
                viewModelScope.launch {
                    withContext(Dispatchers.IO) { Diagnostics.log?.clear() }
                    loadReport(app)
                }
            }
        }
        showProblem()
    }

    override fun onCleared() = session.close()

    fun setTheme(theme: PanelTheme) {
        save { settings.setTheme(theme) }
    }

    fun setBackground(background: PosterBackground) {
        save { settings.setBackground(background) }
    }

    fun setLayout(layout: LayoutSetting) {
        save { settings.setLayout(layout) }
    }

    fun setProfile(profile: ProfileSetting) {
        save { settings.setProfile(profile) }
    }

    fun setPlayback(playback: PlaybackOutput) {
        save { settings.setPlayback(playback) }
    }

    fun setQuality(quality: PlaybackQuality) {
        save { settings.setQuality(quality) }
    }

    var conversionSaveFailed by mutableStateOf<ConversionRule?>(null)
        private set

    fun setConversion(
        rule: ConversionRule,
        permission: ConversionPermission,
    ) {
        viewModelScope.launch {
            try {
                settings.setConversion(rule, permission)
                conversionSaveFailed = null
            } catch (_: IOException) {
                conversionSaveFailed = rule
            }
        }
    }

    fun setDownloadQuality(quality: DownloadQuality) {
        save { settings.setDownloadQuality(quality) }
    }

    fun setCues(cues: PlaybackCues) {
        save { settings.setCues(cues) }
    }

    fun setParties(enabled: Boolean) {
        save { settings.setParties(enabled) }
    }

    fun setAirPlay(enabled: Boolean) {
        save { settings.setAirPlay(enabled) }
    }

    fun setPlayWithScreenOff(enabled: Boolean) {
        save { settings.setPlayWithScreenOff(enabled) }
    }

    fun setDownloadLimit(limit: DownloadLimit) {
        save { settings.setDownloadLimit(limit) }
    }

    fun setUnmeteredDownloads(enabled: Boolean) {
        save {
            settings.setUnmeteredDownloads(enabled)
            onDownloadNetworkChange()
        }
    }
}

/** The artwork saved on this device. */
interface ArtworkStore {
    suspend fun size(): Long

    suspend fun clear()
}

/** The Settings screen with its view model. Changes apply at once, because `app` themes from the same store. */
@Composable
fun SettingsRoute(
    settings: PlayerSettings,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    userName: String,
    askAtLaunch: Boolean?,
    onAskAtLaunch: () -> Unit,
    onSwitchUser: () -> Unit,
    serverId: String,
    onDownloadNetworkChange: suspend () -> Unit,
    artwork: ArtworkStore,
    showUpdates: Boolean = true,
    homeSettings: (@Composable (close: () -> Unit) -> Unit)? = null,
    onParty: (() -> Unit)? = null,
    airPlay: Boolean = false,
    screenOffPlayback: Boolean = false,
    automaticConversion: Boolean = false,
    plex: Boolean = true,
    trailers: Boolean = false,
    /** Its player has no swipes for levels and never asks whether anyone is watching. */
    quest: Boolean = false,
    servers: Map<String, String> = emptyMap(),
    serversOff: Set<String> = emptySet(),
    onServersOff: (Set<String>) -> Unit = {},
    onPairLibraries: (() -> Unit)? = null,
    pairing: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val model =
        viewModel(key = serverId) {
            SettingsViewModel(settings, LanguagePreferences(context, serverId), onDownloadNetworkChange, artwork)
        }
    val loaded by model.values.collectAsStateWithLifecycle()
    // Turning off the server in use brings a new model. Its values are the same, so keep the page on screen.
    var values by remember { mutableStateOf(loaded) }
    if (loaded != null) values = loaded
    LaunchedEffect(model) { model.loadReport(context) }
    val detected: DisplayProfile = ProfileSetting.Automatic.resolve(rememberAttachedDisplay())
    SettingsScreen(
        state = values?.let { SettingsState.Ready(it, detected) } ?: SettingsState.Loading,
        destinations = destinations,
        selected = selected,
        onSelect = onSelect,
        onTheme = model::setTheme,
        onBackground = model::setBackground,
        onLayout = model::setLayout,
        onProfile = model::setProfile,
        onPlayback = model::setPlayback,
        languages = model.languages,
        onLanguages = model::changeLanguages,
        onQuality = model::setQuality,
        onConversion = if (automaticConversion) model::setConversion else null,
        conversionSaveFailed = model.conversionSaveFailed,
        onDownloadQuality = model::setDownloadQuality,
        plex = plex,
        trailers = trailers,
        quest = quest,
        userName = userName,
        askAtLaunch = askAtLaunch,
        onAskAtLaunch = onAskAtLaunch,
        onSwitchUser = onSwitchUser,
        onCues = model::setCues,
        onUnmeteredDownloads = model::setUnmeteredDownloads,
        onDownloadLimit = model::setDownloadLimit,
        onSavedArtwork = model::setSavedArtwork,
        artworkBytes = model.artworkBytes,
        onClearArtwork = model::clearArtwork,
        update = model.updates.state,
        onUpdate = if (showUpdates) ({ model.updates.press(context) }) else null,
        homeSettings = homeSettings,
        onParty = onParty,
        onParties = model::setParties,
        report = model.problem,
        onReport = { model.onReport(it, context) },
        onAirPlay = if (airPlay) model::setAirPlay else null,
        onPlayWithScreenOff = if (screenOffPlayback) model::setPlayWithScreenOff else null,
        servers = servers,
        serversOff = serversOff,
        onServersOff = onServersOff,
        onPairLibraries = onPairLibraries,
        pairing = pairing,
    )
}
