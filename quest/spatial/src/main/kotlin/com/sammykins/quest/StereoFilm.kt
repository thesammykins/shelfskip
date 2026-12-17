package com.sammykins.quest

import android.content.SharedPreferences
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.StereoMode
import com.meta.spatial.toolkit.MediaPanelRenderOptions
import com.meta.spatial.toolkit.MediaPanelSettings
import com.meta.spatial.toolkit.Panel
import com.meta.spatial.toolkit.PixelDisplayOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.TransformParent
import com.meta.spatial.toolkit.VideoSurfacePanelRegistration
import com.sammykins.player.feature.player.PlaybackRemote
import com.sammykins.player.model.StereoLayout
import com.sammykins.player.playback.Projection

internal enum class FilmMode(
    val label: String,
    val layout: StereoLayout? = null,
) {
    Auto("Auto"),
    Flat("2D"),
    FullSbs("Full SBS", StereoLayout.FullSbs),
    HalfSbs("Half SBS", StereoLayout.HalfSbs),
    FullTopBottom("Over-under", StereoLayout.FullTopBottom),
    HalfTopBottom("Half O/U", StereoLayout.HalfTopBottom),
}

internal class StereoFilm(
    private val preferences: SharedPreferences?,
) {
    private var file: String? = null
    var mode by mutableStateOf(FilmMode.Auto)
        private set

    fun choose(choice: FilmMode) {
        mode = choice
        val key = file ?: return
        preferences?.edit { if (choice == FilmMode.Auto) remove(key) else putString(key, choice.name) }
    }

    private data class Picture(
        val owner: PlaybackRemote,
        val size: Size,
        val format: StereoLayout,
    ) {
        val stereo = if (format.sideBySide) StereoMode.LeftRight else StereoMode.UpDown
        val aspect = size.width.toFloat() / size.height * format.aspectScale
    }

    private var picture: Picture? = null
    private var panel: Entity? = null

    fun registration() =
        VideoSurfacePanelRegistration(
            R.id.cinema_film,
            surfaceConsumer = { entity, surface ->
                if (entity == panel) picture?.let { it.owner.projection = Projection(surface, it.aspect) }
            },
            settingsCreator = {
                val film = requireNotNull(picture)
                val width = minOf(SCREEN_WIDTH, SCREEN_HEIGHT * film.aspect)
                MediaPanelSettings(
                    shape = QuadShapeOptions(width = width, height = width / film.aspect),
                    display = PixelDisplayOptions(film.size.width, film.size.height),
                    rendering = MediaPanelRenderOptions(stereoMode = film.stereo, zIndex = -1),
                )
            },
        )

    fun update(
        screen: Entity,
        remote: PlaybackRemote?,
    ) {
        val controls = remote?.current
        if (controls == null) {
            if (remote == null || !remote.inProgress) clear()
            return
        }
        if (file != controls.fileKey) {
            file = controls.fileKey
            val stored = preferences?.getString(controls.fileKey, null)
            mode = FilmMode.entries.firstOrNull { it.name == stored } ?: FilmMode.Auto
        }
        val layout = if (mode == FilmMode.Auto) controls.stereo else mode.layout
        if (layout == null || controls.size.width <= 0 || controls.size.height <= 0) return clear()
        picture?.let {
            if (it.owner === remote && it.size == controls.size && it.format == layout) return
        }
        clear()
        picture = Picture(remote, controls.size, layout)
        val offset = Vector3(0f, 0f, 0.002f)
        panel = Entity.create(listOf(Panel(R.id.cinema_film), TransformParent(screen), Transform(Pose(offset))))
    }

    fun clear() {
        picture?.owner?.projection = null
        panel?.destroy()
        panel = null
        picture = null
    }
}
