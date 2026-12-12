package com.sammykins.player.probe.report

import android.content.Context
import android.os.Build
import android.view.WindowManager
import org.json.JSONObject

/**
 * Whether the window manager will blur behind a window. The `blur` command shows it on screen,
 * since this flag says only that the platform allows it.
 */
internal fun blurSection(context: Context): JSONObject {
    val json = JSONObject().put("renderEffectAvailable", Build.VERSION.SDK_INT >= 31)
    if (Build.VERSION.SDK_INT >= 31) {
        json.put("crossWindowBlurEnabled", context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled)
    }
    return json
}
