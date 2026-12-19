package com.sammykins.player.feature.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.MediaStore
import android.view.Display
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.QrCode
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.diagnostics.DeviceDetails
import com.sammykins.player.diagnostics.DeviceKind
import com.sammykins.player.diagnostics.ReportSession.Note
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** What the Report a problem page shows. The text is exactly what leaves the device, and only when asked. */
internal sealed interface ReportState {
    data object Loading : ReportState

    data class Ready(
        val text: String,
        val hasEvents: Boolean,
        val note: Note? = null,
        /** The address of the page a phone can open, while its code is on screen. */
        val phonePage: String? = null,
    ) : ReportState
}

private val Note.label
    get() =
        when (this) {
            Note.Copied -> "Copied"
            Note.Saved -> "Saved to Downloads"
            Note.NotSaved -> "Couldn’t save"
            Note.NoNetwork -> "No local network"
        }

internal enum class ReportAction { Share, Copy, Save, ShowCode, HideCode, Clear }

@Composable
internal fun ReportSection(
    state: ReportState,
    onAction: (ReportAction) -> Unit,
) {
    // The phone page is up only while this page is on screen: leaving it or stopping the app hides
    // the code, including one whose listener is still starting.
    val hide by rememberUpdatedState { onAction(ReportAction.HideCode) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { hide() }
    DisposableEffect(Unit) { onDispose { hide() } }
    if (state !is ReportState.Ready) return
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // The report takes no focus, so the last row scrolls it with Down and gives focus back with Up.
    val remoteScroll =
        Modifier.onPreviewKeyEvent {
            val direction =
                when (it.key) {
                    Key.DirectionDown -> if (scroll.canScrollForward) 1 else return@onPreviewKeyEvent false
                    Key.DirectionUp -> if (scroll.canScrollBackward) -1 else return@onPreviewKeyEvent false
                    else -> return@onPreviewKeyEvent false
                }
            if (it.type == KeyEventType.KeyDown) {
                scope.launch { scroll.scrollBy(direction * scroll.viewportSize / 2f) }
            }
            true
        }
    val note = state.note
    val last =
        if (state.hasEvents) {
            ReportAction.Clear
        } else if (touch()) {
            ReportAction.Copy
        } else {
            ReportAction.Save
        }

    @Composable
    fun Action(
        label: String,
        value: String,
        action: ReportAction,
    ) = PreferenceRow(label, value, { onAction(action) }, if (action == last) remoteScroll else Modifier)
    if (touch()) {
        Action("Share report", "Share", ReportAction.Share)
        Action("Copy report", if (note == Note.Copied) note.label else "Copy", ReportAction.Copy)
    } else {
        Action(
            "Send to phone",
            if (note == Note.NoNetwork) note.label else "Show code",
            ReportAction.ShowCode,
        )
        val saved = note == Note.Saved || note == Note.NotSaved
        Action("Save report", if (saved) note.label else "Downloads", ReportAction.Save)
    }
    if (state.hasEvents) Action("Clear record", "Clear", ReportAction.Clear)
    Column(Modifier.panelScroll(scroll).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PlayerText(state.text, style = PlayerTheme.type.label.copy(fontFamily = FontFamily.Monospace))
    }
    state.phonePage?.let { url ->
        PlayerDialog({ onAction(ReportAction.HideCode) }) {
            PhoneCode(url)
        }
    }
}

/** The code a phone scans, with the address spelled out for a camera that won't read it. */
@Composable
internal fun PhoneCode(url: String) =
    DialogPanel("Scan on the same Wi-Fi") {
        QrCode(url, Modifier.padding(vertical = 8.dp).size(220.dp))
        PlayerText(url, style = PlayerTheme.type.label)
    }

/** The model a person can buy and the software on it. Nothing here identifies this unit. */
internal fun Context.deviceDetails(): DeviceDetails {
    val app = packageManager.getPackageInfo(packageName, 0)
    val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val mode = display?.mode
    return DeviceDetails(
        appVersion = app.versionName.orEmpty(),
        appBuild = app.longVersionCode,
        manufacturer = Build.MANUFACTURER.orEmpty(),
        model = Build.MODEL.orEmpty(),
        android = Build.VERSION.RELEASE.orEmpty(),
        sdk = Build.VERSION.SDK_INT,
        abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
        kind =
            if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) DeviceKind.Tv else DeviceKind.Touch,
        displayWidth = mode?.physicalWidth ?: 0,
        displayHeight = mode?.physicalHeight ?: 0,
        refreshRate = mode?.refreshRate?.roundToInt() ?: 0,
    )
}

/** Opens Android's share sheet. False when nothing on the device accepts text. */
internal fun Context.shareReport(text: String): Boolean {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Shelfskip diagnostic report")
            .putExtra(Intent.EXTRA_TEXT, text)
    return try {
        startActivity(Intent.createChooser(send, null))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

internal fun Context.copyReport(text: String) {
    getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("Shelfskip diagnostic report", text))
}

/** Writes the report to the shared Downloads folder, which needs no permission from Android 10. */
internal fun Context.saveReport(text: String): Boolean =
    try {
        val values =
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "shelfskip-report.txt")
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        uri != null && contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
    } catch (_: Exception) {
        false
    }
