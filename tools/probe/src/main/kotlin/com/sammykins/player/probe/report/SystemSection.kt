package com.sammykins.player.probe.report

import android.app.ActivityManager
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File

/** Android version, chip, kernel, memory and the system features the platform declares. */
internal fun systemSection(context: Context): JSONObject {
    val activityManager = context.getSystemService(ActivityManager::class.java)
    val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
    val uiMode = context.getSystemService(UiModeManager::class.java).currentModeType
    return JSONObject()
        .put("release", Build.VERSION.RELEASE)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("securityPatch", Build.VERSION.SECURITY_PATCH)
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("hardware", Build.HARDWARE)
        .put("board", Build.BOARD)
        .put("supportedAbis", Build.SUPPORTED_ABIS.toList().toJsonArray { it })
        .put("socManufacturer", if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else null)
        .put("socModel", if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null)
        // Apps may not read /proc/version on 14; the release string is enough to name the kernel.
        .put("kernel", System.getProperty("os.version"))
        .put("cpuCores", Runtime.getRuntime().availableProcessors())
        .put("cpuParts", cpuParts())
        .put("totalMemoryBytes", memory.totalMem)
        .put("lowRamDevice", activityManager.isLowRamDevice)
        .put("memoryClassMb", activityManager.memoryClass)
        .put("glEsVersion", activityManager.deviceConfigurationInfo.glEsVersion)
        .put("uiModeType", uiMode)
        .put(
            "systemFeatures",
            context.packageManager.systemAvailableFeatures
                .mapNotNull { feature ->
                    feature.name?.let { "$it${if (feature.version != 0) " v${feature.version}" else ""}" }
                }.sorted()
                .toJsonArray { it },
        )
}

/** The distinct `CPU part` values, which name the core design (0xd05 is Cortex-A55). */
private fun cpuParts() =
    runCatching {
        File("/proc/cpuinfo")
            .readLines()
            .filter { it.startsWith("CPU part") }
            .map { it.substringAfter(':').trim() }
            .distinct()
            .toJsonArray { it }
    }.getOrElse { it.toString() }
