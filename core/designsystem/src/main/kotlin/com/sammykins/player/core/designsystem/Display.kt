package com.sammykins.player.core.designsystem

import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The tokens that differ between screens. Glasses dim artwork, because black is see-through and a
 * lit lens tires the eye, and keep content central, because the corners sit in peripheral vision.
 * The insets are the 5% Google TV safe area on the 960 × 540 dp canvas, doubled for glasses.
 */
enum class DisplayProfile(
    internal val backdropBrightness: Float,
    internal val safeHorizontal: Dp,
    internal val safeVertical: Dp,
) {
    Tv(backdropBrightness = 1f, safeHorizontal = 48.dp, safeVertical = 27.dp),
    Projector(backdropBrightness = 1f, safeHorizontal = 48.dp, safeVertical = 27.dp),
    Glasses(backdropBrightness = 0.45f, safeHorizontal = 96.dp, safeVertical = 54.dp),
}

/** The display profile setting. Automatic is TV unless the display names itself as known glasses. */
enum class ProfileSetting {
    Automatic,
    Tv,
    Projector,
    Glasses,
    ;

    fun resolve(display: DisplayIdentity?): DisplayProfile =
        when (this) {
            Automatic -> {
                if (display != null &&
                    knownGlasses.any { it.matches(display) }
                ) {
                    DisplayProfile.Glasses
                } else {
                    DisplayProfile.Tv
                }
            }

            Tv -> {
                DisplayProfile.Tv
            }

            Projector -> {
                DisplayProfile.Projector
            }

            Glasses -> {
                DisplayProfile.Glasses
            }
        }
}

/** How a screen is arranged. */
enum class Layout { Backdrop, TonalRail, Floating }

/** The layout setting. Automatic gives Floating only on glasses; a layout picked by name stays everywhere. */
enum class LayoutSetting {
    Automatic,
    Backdrop,
    TonalRail,
    Floating,
    ;

    fun resolve(profile: DisplayProfile): Layout =
        when (this) {
            Automatic -> if (profile == DisplayProfile.Glasses) Layout.Floating else Layout.TonalRail
            Backdrop -> Layout.Backdrop
            TonalRail -> Layout.TonalRail
            Floating -> Layout.Floating
        }
}

/** What a display says about itself. Android reports no field for what kind of display it is. */
@Immutable
data class DisplayIdentity(
    val name: String?,
    val manufacturerPnpId: String?,
)

private class KnownGlasses(
    val name: String,
    val manufacturerPnpId: String,
) {
    fun matches(display: DisplayIdentity) =
        display.name.equals(name, ignoreCase = true) &&
            display.manufacturerPnpId.equals(manufacturerPnpId, ignoreCase = true)
}

/**
 * Glasses matched by name and manufacturer, as read from a box over adb. The Pocket TV Pro lists
 * glasses as its built-in screen, so whether a display is external says nothing. Add a pair when
 * someone has one to read.
 */
private val knownGlasses =
    listOf(
        // VITURE Luma Ultra; the box reports product ID 12595. Other VITURE models that report the same match too.
        KnownGlasses(name = "VITURE", manufacturerPnpId = "CVT"),
    )

/** The display the app is drawn on, updated when it changes, such as glasses being plugged in. */
@Composable
fun rememberAttachedDisplay(): DisplayIdentity? {
    val view = LocalView.current
    var identity by remember { mutableStateOf(view.display.identity()) }
    DisposableEffect(view) {
        val manager = view.context.getSystemService(DisplayManager::class.java)
        val listener =
            object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = refresh()

                override fun onDisplayRemoved(displayId: Int) = refresh()

                override fun onDisplayChanged(displayId: Int) = refresh()

                fun refresh() {
                    identity = view.display.identity()
                }
            }
        listener.refresh()
        manager.registerDisplayListener(listener, null)
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    return identity
}

/** Keeps the screen on while this is shown. */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
}

private fun Display?.identity(): DisplayIdentity? {
    if (this == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val info = deviceProductInfo ?: return null
    return DisplayIdentity(name = info.name, manufacturerPnpId = info.manufacturerPnpId)
}
