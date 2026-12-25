package com.sammykins.quest

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.core.net.toUri
import com.meta.spatial.compose.ComposeFeature
import com.meta.spatial.compose.ComposeViewPanelRegistration
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Lut
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Query
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.Vector3
import com.meta.spatial.isdk.IsdkSystem
import com.meta.spatial.mruk.MRUKFeature
import com.meta.spatial.mruk.MRUKLoadDeviceResult
import com.meta.spatial.runtime.ButtonBits
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.spatialaudio.AudioSessionId
import com.meta.spatial.spatialaudio.AudioType
import com.meta.spatial.spatialaudio.SpatialAudioFeature
import com.meta.spatial.toolkit.ActivityPanelRegistration
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.AvatarAttachment
import com.meta.spatial.toolkit.AvatarSystem
import com.meta.spatial.toolkit.Controller
import com.meta.spatial.toolkit.ControllerType
import com.meta.spatial.toolkit.DpPerMeterDisplayOptions
import com.meta.spatial.toolkit.Grabbable
import com.meta.spatial.toolkit.Mesh
import com.meta.spatial.toolkit.MeshCollision
import com.meta.spatial.toolkit.Panel
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelRenderMode
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.TransformParent
import com.meta.spatial.toolkit.UIPanelRenderOptions
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.toolkit.Visible
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature

private const val SCENE = "com.oculus.permission.USE_SCENE"
private const val HANDSET = "mesh://shelfskip-handset"

class CinemaActivity : AppSystemActivity() {
    private val app get() = application as QuestApplication
    private val session by lazy {
        CinemaSession(
            getSharedPreferences("seat", MODE_PRIVATE),
            StereoFilm(getSharedPreferences("stereo", MODE_PRIVATE)),
        ) { requestPermissions(arrayOf(SCENE), 2) }
    }
    private lateinit var rooms: MRUKFeature
    private lateinit var environments: CinemaRooms
    private lateinit var reality: RealityRenderer
    private lateinit var screen: Entity
    private lateinit var dashboard: Entity
    private lateinit var remote: Entity
    private lateinit var shell: Entity
    private var remoteVisible = true
    private var ready = false
    private var lastLight = -1
    private var lastSize = 0f
    private var catchingUp = false
    private var wall: WallPin? = null
    private val audio = SpatialAudioFeature()
    private var lastSession = 0
    private var lastChannels = 0

    override fun registerFeatures(): List<SpatialFeature> {
        rooms = MRUKFeature(this, systemManager)
        return listOf(VRFeature(this), ComposeFeature(), rooms, audio)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (app.video == null) return finish()
        window.insetsController?.hide(
            android.view.WindowInsets.Type
                .systemBars(),
        )
        systemManager.unregisterSystem<LocomotionSystem>()
        app.cinema = session
    }

    override fun registerPanels(): List<PanelRegistration> =
        listOf(
            session.film.registration(),
            ActivityPanelRegistration(
                R.id.cinema_screen,
                classIdCreator = { CinemaPlayback::class.java },
                settingsCreator = { screenSettings() },
            ),
            ActivityPanelRegistration(
                R.id.cinema_dashboard,
                classIdCreator = { CinemaScreen::class.java },
                settingsCreator = {
                    UIPanelSettings(
                        shape =
                            QuadShapeOptions(
                                width = 1280f / BROWSE_DP_PER_METRE,
                                height = (720f + 2 * BROWSE_GRIP_DP) / BROWSE_DP_PER_METRE,
                            ),
                        display = DpPerMeterDisplayOptions(dpPerMeter = BROWSE_DP_PER_METRE),
                    )
                },
            ),
            ComposeViewPanelRegistration(
                R.id.cinema_remote,
                { _, context ->
                    ComposeView(context).apply {
                        setContent {
                            val video = app.video ?: return@setContent
                            val controls = video.remote.current
                            CinemaRemote(session, controls, ::pin) {
                                if (controls != null) controls.close() else app.video = null
                            }
                        }
                    }
                },
                {
                    UIPanelSettings(
                        shape = QuadShapeOptions(width = REMOTE_WIDTH, height = REMOTE_HEIGHT),
                        display = DpPerMeterDisplayOptions(dpPerMeter = REMOTE_DP_PER_METRE),
                        rendering = UIPanelRenderOptions(renderMode = PanelRenderMode.Mesh()),
                    )
                },
            ),
        )

    private fun screenSettings() =
        UIPanelSettings(
            shape = QuadShapeOptions(width = SCREEN_WIDTH, height = SCREEN_HEIGHT),
            display = DpPerMeterDisplayOptions(dpPerMeter = 400f),
        )

    override fun onSceneReady() {
        super.onSceneReady()
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        // Avoid spending most of the depth buffer on the first few centimetres in front of the eye.
        scene.setDepthParams(0.10f, 100f)
        // The far corners of the IMAX screen are about 28 m from the seat.
        systemManager.findSystem<IsdkSystem>().setScenePointerDistance(32f)
        reality = RealityRenderer(scene, systemManager.findSystem<AvatarSystem>())
        reality.update(100)
        environments = CinemaRooms(this, session, rooms, reality)
        if (checkSelfPermission(SCENE) == PackageManager.PERMISSION_GRANTED) {
            rooms.loadSceneFromDevice().whenComplete { result, error ->
                if (result != MRUKLoadDeviceResult.SUCCESS) Log.w("Cinema", "Room unavailable: $result", error)
            }
        }
        ready = true
    }

    override fun onRecenter(isUserInitiated: Boolean) {
        super.onRecenter(isUserInitiated)
        session.center = true
    }

    override fun onSceneTick() {
        super.onSceneTick()
        if (!ready || isFinishing) return
        val video = app.video
        session.inProgress = video?.remote?.inProgress == true
        if (session.leaveRequested) return leave()
        var head: Pose? = null
        for (entity in Query.where { has(AvatarAttachment.id) }.eval()) {
            if (!entity.isLocal()) continue
            val type = entity.getComponent<AvatarAttachment>().type
            val pose = entity.tryGetComponent<Transform>()?.transform ?: continue
            if (type == "head") head = pose
            val input = entity.tryGetComponent<Controller>() ?: continue
            if (!input.isActive) continue
            if (input.type == ControllerType.CONTROLLER) shortcuts(input.changedButtons and input.buttonState)
        }
        // LOCAL_FLOOR reports the origin before the first tracked head pose.
        val eye = head?.takeIf { it.t.y > 0f } ?: return
        if (!::screen.isInitialized) {
            val start = eye.level() * Pose(Vector3(0f, 0f, 2.8f))
            screen =
                Entity.create(listOf(Panel(R.id.cinema_screen), Transform(start), Grabbable(), Scale(), Visible(true)))
            dashboard = Entity.create(listOf(Panel(R.id.cinema_dashboard), Transform(), Visible(false)))
            remote = Entity.create(listOf(Panel(R.id.cinema_remote), Transform(), Visible(true)))
            session.center = true
            registerMeshCreator(HANDSET) { _: Entity -> handsetShell() }
            shell =
                Entity.create(
                    listOf(
                        Mesh(HANDSET.toUri(), MeshCollision.NoCollision),
                        Transform(Pose()),
                        TransformParent(remote),
                        Visible(true),
                    ),
                )
            Log.i(
                "Cinema",
                "Placed screen: vertical offset=${start.t.y - eye.t.y}, distance=${(start.t - eye.t).length()}",
            )
        }
        environments.placeDashboard(eye, dashboard, playing = video != null)
        val virtual = environments.place(eye, screen, browsingOnly = video == null)
        val level = if (virtual) session.reality.level else 100
        reality.update(level)
        val light = if (virtual) 100 else session.light
        if (level > 0 && lastLight != light) tint(light)
        if (!virtual) placeScreen(eye)
        environments.update(eye, screen, video?.remote?.current)
        session.film.update(screen, video?.remote)
        if (remoteVisible != (video != null)) {
            remoteVisible = video != null
            screen.setComponent(Visible(remoteVisible))
            remote.setComponent(Visible(remoteVisible))
            shell.setComponent(Visible(remoteVisible))
            session.setup = false
            session.roomControl = false
            Log.i("Cinema", if (remoteVisible) "Playback in room" else "Dashboard in room")
        }
        if (video == null) return
        attachAudio()
        val grip = session.gripOffset
        session.gripOffset = Offset.Zero
        if (grip != Offset.Zero) {
            val current = remote.getComponent<Transform>().transform
            remote.setComponent(Transform(current * Pose(Vector3(grip.x, -grip.y, 0f))))
        } else {
            environments.dockRemote(remote)
        }
    }

    override fun onResume() {
        super.onResume()
        session.reality.access = checkSelfPermission(SCENE) == PackageManager.PERMISSION_GRANTED
    }

    override fun onPause() {
        session.reality.save()
        super.onPause()
    }

    private fun shortcuts(pressed: Int) {
        if (pressed == 0) return
        val control = app.video?.remote?.current ?: return
        when {
            pressed and (ButtonBits.ButtonA or ButtonBits.ButtonX) != 0 -> {
                control.toggle()
            }

            pressed and (ButtonBits.ButtonThumbLL or ButtonBits.ButtonThumbRL) != 0 -> {
                control.skip(-control.skipBackMs)
            }

            pressed and (ButtonBits.ButtonThumbLR or ButtonBits.ButtonThumbRR) != 0 -> {
                control.skip(control.skipForwardMs)
            }
        }
    }

    private fun placeScreen(eye: Pose) {
        if (session.snap) {
            session.snap = false
            val film = screen.getComponent<Transform>().transform
            val target = rooms.wallBehind(eye, film)
            if (target == null) {
                session.error = "No wall in view"
            } else {
                wall = target
                session.mode = Placement.Wall
            }
        }
        val pinned = if (session.mode == Placement.Wall) wall?.resolve(rooms, session.size) else null
        if (session.mode == Placement.Wall && pinned == null) {
            session.mode = Placement.Free
            session.error = "Wall unavailable"
        }
        if (pinned != null) session.size = pinned.size
        if (lastSize != session.size) {
            lastSize = session.size
            screen.setComponent(Scale(Vector3(lastSize)))
        }
        val centered = eye * Pose(Vector3(0f, 0f, 2.8f))
        val movable = session.mode == Placement.Free && app.video != null && !session.browsing
        if (screen.getComponent<Grabbable>().enabled != movable) screen.setComponent(Grabbable(enabled = movable))
        when {
            session.center -> {
                if (pinned == null) screen.setComponent(Transform(eye.level() * Pose(Vector3(0f, 0f, 2.8f))))
                session.center = false
            }

            pinned != null -> {
                screen.setComponent(Transform(pinned.pose))
            }

            session.mode == Placement.Follow -> {
                val current = screen.getComponent<Transform>().transform
                val delta = (current.t - centered.t).length()
                catchingUp = delta > if (catchingUp) 0.05f else 0.55f
                if (catchingUp) screen.setComponent(Transform(current.lerp(centered, 0.045f)))
            }
        }
    }

    private fun pin() {
        session.error = null
        if (checkSelfPermission(SCENE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(SCENE), 1)
            return
        }
        if (rooms.getCurrentRoom() != null) {
            session.snap = true
            return
        }
        rooms.loadSceneFromDevice().whenComplete { result, error ->
            runOnUiThread {
                if (result == MRUKLoadDeviceResult.SUCCESS) {
                    session.snap = true
                } else {
                    Log.w("Cinema", "Room load failed: $result", error)
                    session.error = "Room unavailable"
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1 && requestCode != 2) return
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        session.reality.access = granted
        when {
            !granted -> session.error = "No room access"
            requestCode == 1 -> pin()
            else -> session.reality.select(50)
        }
    }

    private fun attachAudio() {
        val control = app.video?.remote?.current ?: return
        val id = control.audioSessionId()
        val channels = control.audioChannels()
        if (id <= 0 || channels <= 0 || (lastSession == id && lastChannels == channels)) return
        val type =
            when (channels) {
                1 -> AudioType.MONO
                2 -> AudioType.STEREO
                else -> AudioType.SOUNDFIELD
            }
        if (lastSession != id) audio.registerAudioSessionId(id, id)
        screen.setComponent(AudioSessionId(id, type))
        lastSession = id
        lastChannels = channels
        Log.i("Cinema", "Screen audio: $type, $channels source channels")
    }

    private fun tint(light: Int) {
        lastLight = light
        val levels = IntArray(16) { it * 17 * light / 100 }
        val lut = Lut()
        for (r in levels.indices) {
            for (g in levels.indices) {
                for (b in levels.indices) {
                    lut.setMapping(r, g, b, levels[r], levels[g], levels[b])
                }
            }
        }
        scene.setPassthroughLUT(lut)
    }

    private fun leave() {
        app.cinema = null
        openPanel(LibraryActivity::class.java)
    }

    override fun onSpatialShutdown() {
        ready = false
        session.film.clear()
        if (::remote.isInitialized) unregisterMeshCreator(HANDSET)
        if (::environments.isInitialized) environments.close()
        super.onSpatialShutdown()
    }

    override fun onDestroy() {
        if (app.cinema === session) {
            app.cinema = null
            if (isFinishing) app.closeLibrary()
        }
        super.onDestroy()
    }
}
