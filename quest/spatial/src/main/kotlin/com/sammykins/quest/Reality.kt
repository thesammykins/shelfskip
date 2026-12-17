package com.sammykins.quest

import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.EnvironmentDepthMode
import com.meta.spatial.runtime.MaterialSidedness
import com.meta.spatial.runtime.Scene
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.toolkit.AvatarSystem

internal class Reality(
    private val preferences: SharedPreferences?,
    val requestAccess: () -> Unit,
) {
    private var requested by mutableIntStateOf((preferences?.all?.get("reality") as? Int)?.takeIf { it in 0..100 } ?: 0)
    var access by mutableStateOf(true)
    val level get() = if (access || requested == 100) requested else 0

    fun select(value: Int) {
        requested = value.coerceIn(0, 100)
    }

    fun save() {
        preferences?.edit { putInt("reality", requested) }
    }
}

internal class RealityRenderer(
    private val scene: Scene,
    private val avatar: AvatarSystem,
) {
    private val materials = mutableListOf<SceneMaterial>()
    private var last = -1

    // Only scenery gets the reach adjustment. The remote uses its real mesh depth.
    fun material(
        texture: SceneTexture,
        mode: AlphaMode = AlphaMode.OPAQUE,
    ) = SceneMaterial(texture, mode, "reality").apply {
        setSidedness(MaterialSidedness.DOUBLE_SIDED)
        // Light adds RGB. Writing alpha would replace the camera feed with the room planes.
        if (mode == AlphaMode.ADDITIVE) setColorWrite(0b0111)
        setReach(last)
        materials.add(this)
    }

    private fun SceneMaterial.setReach(level: Int) {
        // The unlit shader uses the roughness channel for the slider, leaving the atlas intact.
        setRoughness(if (level in 1..99) level / 100f else 0f)
    }

    fun update(level: Int) {
        if (last == level) return
        materials.forEach { it.setReach(level) }
        val previous = last
        last = level
        val depth = level in 1..99
        if (depth && previous in 1..99) return
        if (!depth) scene.setEnvironmentDepthMode(EnvironmentDepthMode.OFF)
        // The room's shortened depth range would otherwise cut into the movie and dashboard.
        scene.enableHolePunching(!depth)
        scene.enablePassthrough(level > 0)
        if (depth) scene.setEnvironmentDepthMode(EnvironmentDepthMode.OCCLUSION)
        avatar.setShowHands(level == 0)
        Log.i("Cinema", "Reality: passthrough=${level > 0}, depth=$depth")
    }
}
