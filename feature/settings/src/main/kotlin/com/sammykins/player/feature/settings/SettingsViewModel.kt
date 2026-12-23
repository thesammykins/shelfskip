package com.sammykins.player.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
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
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.MarkerSkip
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
import kotlin.coroutines.cancellation.CancellationException
import com.sammykins.player.diagnostics.report as buildReport

internal sealed class UpdateState(
    val label: String,
    val changes: String = "",
) {
    data object Idle : UpdateState("Check for update")

    data object Checking : UpdateState("Checking…")

    data object Current : UpdateState("Up to date · Check again")

    class Available(
        val release: Release,
    ) : UpdateState("Download 0.1.${release.build}", release.changes)

    class Downloading(
        changes: String,
    ) : UpdateState("Downloading…", changes)

    class Ready(
        val installer: Intent,
        changes: String,
    ) : UpdateState("Install update", changes)

    data object Incompatible : UpdateState("Different signing key")

    data object Failed : UpdateState("Update unavailable · Try again")
}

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

    fun setSavedArtwork(value: SavedArtwork) {
        viewModelScope.launch { settings.setSavedArtwork(value) }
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

    internal var update by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set

    internal fun checkOrInstall(context: Context) {
        val state = update
        if (state is UpdateState.Checking || state is UpdateState.Downloading ||
            state is UpdateState.Incompatible
        ) {
            return
        }
        if (state is UpdateState.Ready) {
            try {
                context.startActivity(state.installer)
            } catch (_: android.content.ActivityNotFoundException) {
                update = UpdateState.Failed
            } catch (_: SecurityException) {
                update = UpdateState.Failed
            }
            return
        }
        val app = context.applicationContext
        update = if (state is UpdateState.Available) UpdateState.Downloading(state.changes) else UpdateState.Checking
        viewModelScope.launch {
            update =
                try {
                    if (state is UpdateState.Available) {
                        UpdateState.Ready(downloadRelease(app, state.release), state.changes)
                    } else {
                        newerRelease(app)?.let { UpdateState.Available(it) } ?: UpdateState.Current
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IncompatibleInstallation) {
                    UpdateState.Incompatible
                } catch (_: Exception) {
                    UpdateState.Failed
                }
        }
    }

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
        viewModelScope.launch { settings.setTheme(theme) }
    }

    fun setBackground(background: PosterBackground) {
        viewModelScope.launch { settings.setBackground(background) }
    }

    fun setLayout(layout: LayoutSetting) {
        viewModelScope.launch { settings.setLayout(layout) }
    }

    fun setProfile(profile: ProfileSetting) {
        viewModelScope.launch { settings.setProfile(profile) }
    }

    fun setPlayback(playback: PlaybackOutput) {
        viewModelScope.launch { settings.setPlayback(playback) }
    }

    fun setQuality(quality: PlaybackQuality) {
        viewModelScope.launch { settings.setQuality(quality) }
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
        viewModelScope.launch { settings.setDownloadQuality(quality) }
    }

    fun setAutoplay(value: EpisodeAutoplay) {
        viewModelScope.launch { settings.setAutoplay(value) }
    }

    fun setIntroSkip(value: MarkerSkip) {
        viewModelScope.launch { settings.setIntroSkip(value) }
    }

    fun setCreditsSkip(value: MarkerSkip) {
        viewModelScope.launch { settings.setCreditsSkip(value) }
    }

    fun setParties(enabled: Boolean) {
        viewModelScope.launch { settings.setParties(enabled) }
    }

    fun setAirPlay(enabled: Boolean) {
        viewModelScope.launch { settings.setAirPlay(enabled) }
    }

    fun setPlayWithScreenOff(enabled: Boolean) {
        viewModelScope.launch { settings.setPlayWithScreenOff(enabled) }
    }

    fun setUnmeteredDownloads(enabled: Boolean) {
        viewModelScope.launch {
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
) {
    val context = LocalContext.current
    val model =
        viewModel(key = serverId) {
            SettingsViewModel(settings, LanguagePreferences(context, serverId), onDownloadNetworkChange, artwork)
        }
    val values by model.values.collectAsStateWithLifecycle()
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
        userName = userName,
        askAtLaunch = askAtLaunch,
        onAskAtLaunch = onAskAtLaunch,
        onSwitchUser = onSwitchUser,
        onAutoplay = model::setAutoplay,
        onIntroSkip = model::setIntroSkip,
        onCreditsSkip = model::setCreditsSkip,
        onUnmeteredDownloads = model::setUnmeteredDownloads,
        onSavedArtwork = model::setSavedArtwork,
        artworkBytes = model.artworkBytes,
        onClearArtwork = model::clearArtwork,
        update = model.update,
        onUpdate = if (showUpdates) ({ model.checkOrInstall(context) }) else null,
        homeSettings = homeSettings,
        onParty = onParty,
        onParties = model::setParties,
        report = model.problem,
        onReport = { model.onReport(it, context) },
        onAirPlay = if (airPlay) model::setAirPlay else null,
        onPlayWithScreenOff = if (screenOffPlayback) model::setPlayWithScreenOff else null,
    )
}
