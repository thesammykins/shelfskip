package com.sammykins.quest

import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.core.net.toUri
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3
import com.meta.spatial.mruk.MRUKFeature
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.toolkit.Grabbable
import com.meta.spatial.toolkit.Mesh
import com.meta.spatial.toolkit.MeshCollision
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.Visible
import com.sammykins.player.feature.player.PlaybackRemote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal fun Pose.level(): Pose {
    val direction = forward()
    val flat = Vector3(direction.x, 0f, direction.z)
    return Pose(t, if (flat.length() > 0.01f) Quaternion.lookRotation(flat) else q)
}

private fun rgb(color: Int) =
    Vector3(Color.red(color).toFloat(), Color.green(color).toFloat(), Color.blue(color).toFloat()) / 255f

internal class CinemaRooms(
    private val activity: CinemaActivity,
    private val session: CinemaSession,
    private val rooms: MRUKFeature,
    private val reality: RealityRenderer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loaded = mutableMapOf<Space, RoomMesh>()
    private val loading = mutableSetOf<Space>()
    private val objects = mutableMapOf<String, Entity>()
    private var active = Space.Home
    private var anchor = Pose()
    private var seatOrigin = Pose()
    private var seat = Seat()
    private var dock: Dock? = null
    private var homeScreen: Pose? = null
    private var dashboard = false
    private var panelOrigin: Pose? = null
    private var panelTravel = Offset.Zero
    private var panelPlaying = false
    private var cloth: RoomEffects? = null
    private var flicker: RoomEffects? = null
    private var reflection: RoomEffects? = null
    private var lastTick = 0L
    private var lastSample = 0L
    private var house = session.house
    private var left = Vector3(0f)
    private var right = Vector3(0f)
    private var targetLeft = left
    private var targetRight = right
    private var current: PlaybackRemote.Controls? = null

    private fun show(
        name: String,
        pose: Pose,
        mesh: () -> SceneMesh,
    ) {
        val existing = objects[name]
        if (existing != null) {
            existing.setComponent(Transform(pose))
            existing.setComponent(Visible(true))
            return
        }
        val path = "mesh://shelfskip-$name"
        activity.registerMeshCreator(path) { _: Entity -> mesh() }
        objects[name] =
            Entity.create(listOf(Mesh(path.toUri(), MeshCollision.NoCollision), Transform(pose), Visible(true)))
    }

    private fun load(space: Space) {
        if (!loading.add(space)) return
        scope.launch {
            try {
                loaded[space] = withContext(Dispatchers.IO) { RoomMesh(activity.assets, space) }
            } catch (error: IOException) {
                Log.e("Cinema", "Cannot load $space", error)
                if (session.space == space) {
                    session.space = active
                    session.error = "Room unavailable"
                }
            } finally {
                loading.remove(space)
            }
        }
    }

    fun placeDashboard(
        eye: Pose,
        panel: Entity,
        playing: Boolean,
    ) {
        val move = session.browseOffset
        session.browseOffset = Offset.Zero
        if (session.center || panelPlaying != playing) {
            panelPlaying = playing
            panelOrigin = null
            panelTravel = Offset.Zero
        }
        val visible = !playing || session.browsing
        panel.showWhen(visible)
        if (!visible) return
        val origin = panelOrigin
        if (origin == null) {
            val offset = Vector3(0f, if (playing) -0.41f else -0.21f, 0.97f)
            val pose = eye.level() * Pose(offset, Quaternion.lookRotation(offset))
            panelOrigin = pose
            panel.setComponent(Transform(pose))
        } else if (move != Offset.Zero) {
            // Keep both grips reachable from the seat, even after repeated drags.
            panelTravel =
                Offset(
                    (panelTravel.x + move.x).coerceIn(-0.55f, 0.55f),
                    (panelTravel.y + move.y).coerceIn(-0.55f, 0.22f),
                )
            panel.setComponent(Transform(origin * Pose(Vector3(panelTravel.x, -panelTravel.y, 0f))))
        }
    }

    fun place(
        eye: Pose,
        screen: Entity,
        browsingOnly: Boolean,
    ): Boolean {
        val requested = session.space
        val space =
            if (requested != Space.Home && requested !in loaded) {
                load(requested)
                active
            } else {
                requested
            }
        val changedRoom = space != active
        if (session.center) {
            anchor = eye.level()
            dock = null
            session.parked = false
            session.dock = Dock.Centre
        }
        if (changedRoom ||
            (space != Space.Home && (session.center || seat != session.seat || dashboard != browsingOnly))
        ) {
            dashboard = browsingOnly
            dock = null
            if (changedRoom) {
                objects.values.forEach { it.setComponent(Visible(false)) }
                // Both rates keep a 24 fps film on an even cadence. The lounge misses 120 Hz.
                val hz = if (space == Space.Cinema || space == Space.Linus) 120f else 72f
                if (!activity.scene.requestExactDisplayRate(hz)) Log.w("Cinema", "Display declined $hz Hz")
            }
            if (active == Space.Home) homeScreen = screen.getComponent<Transform>().transform
            active = space
            session.center = false
            session.error = null
            if (space == Space.Home) {
                screen.setComponent(Transform(requireNotNull(homeScreen)))
                screen.setComponent(Scale(Vector3(session.size)))
            } else {
                if (changedRoom && session.firstSeat) {
                    session.roomControl = false
                    session.setup = true
                }
                seat = session.seat
                // Move the room around the seated viewer, keeping the horizon and screen level.
                val posture = if (seat.upright) Vector3(0f, 0.1f, 0.14f) else Vector3(0f, 0f, 0.08f)
                val origin = anchor * Pose(Vector3(0f, -seat.heightCm / 100f, -seat.forwardCm / 100f) - posture)
                seatOrigin = origin
                val room = loaded.getValue(space)
                val (mount, width) =
                    when (space) {
                        Space.Gold, Space.Imax -> requireNotNull(room.rig).screen
                        Space.Cinema -> Vector3(0f, 0.25f, 8.786f) to 10.4f
                        Space.Linus -> Vector3(0f, 0.34f, 2.46f) to 2.546f
                        Space.Lounge -> Vector3(0f, 0.32f, 4.436f) to 3.72f
                        Space.Home -> error("Passthrough has no fixed screen")
                    }
                if (changedRoom) {
                    show(space.name, origin) { room.create(reality) }
                    show("${space.name}-spill", origin) { room.createSpill(reality) }
                    room.rig?.let { rig -> show("${space.name}-projector", origin) { rig.create(reality) } }
                    if (space == Space.Lounge) {
                        val fire = flicker ?: RoomEffects(2, 3, 112, reality).also { flicker = it }
                        show("fire", origin) { fire.mesh }
                    }
                    screen.setComponent(Grabbable(enabled = false))
                } else {
                    objects.getValue(space.name).setComponent(Transform(origin))
                    objects.getValue("${space.name}-spill").setComponent(Transform(origin))
                    objects["${space.name}-projector"]?.setComponent(Transform(origin))
                    if (space == Space.Lounge) objects.getValue("fire").setComponent(Transform(origin))
                }
                val projection = origin * Pose(mount)
                if (dashboard) {
                    if (space != Space.Linus && space != Space.Lounge) {
                        val surface = cloth ?: RoomEffects(2, 2, 1, reality).also { cloth = it }
                        show("cloth", projection) { surface.mesh }
                        objects.getValue("cloth").setComponent(Scale(Vector3(width / SCREEN_WIDTH)))
                    }
                } else {
                    objects["cloth"]?.showWhen(false)
                    screen.setComponent(Transform(projection))
                    screen.setComponent(Scale(Vector3(width / SCREEN_WIDTH)))
                }
            }
            Log.i("Cinema", "Space: $space")
        }
        return active != Space.Home
    }

    fun dockRemote(remote: Entity) {
        if (session.parked) dock = null
        // The centre remote intercepts rays aimed at the lower dashboard.
        val targetDock = if (session.browsing && session.dock == Dock.Centre) Dock.Right else session.dock
        if (session.touching || session.parked || dock == targetDock) return
        dock = targetDock
        val side = if (dock == Dock.Left) -1f else 1f
        val rig = loaded[active]?.rig
        val holder =
            when {
                dock == Dock.Centre -> null
                rig != null -> if (dock == Dock.Left) rig.leftDock else rig.rightDock
                active == Space.Linus -> Vector3(side * 0.3905f, -0.445f, 0.493f)
                active == Space.Cinema && dock == Dock.Right -> Vector3(0.49f, -0.6f, 0.275f)
                else -> null
            }
        val target =
            if (holder == null) {
                val offset = Vector3(targetDock.x, -0.27f, 0.36f)
                anchor * Pose(offset, Quaternion.lookRotation(offset))
            } else {
                val base = seatOrigin * holder
                Pose(base, Quaternion.lookRotation(base - anchor.t)) * Pose(Vector3(0f, REMOTE_HEIGHT / 2, 0f))
            }
        remote.setComponent(Transform(target))
    }

    fun update(
        eye: Pose,
        screen: Entity,
        control: PlaybackRemote.Controls?,
    ) {
        val now = SystemClock.uptimeMillis()
        val full = session.reality.level == 100
        if (active != Space.Home) {
            objects.getValue(active.name).showWhen(!full)
            if (full) {
                objects["${active.name}-spill"]?.showWhen(false)
                objects["${active.name}-projector"]?.showWhen(false)
                objects["fire"]?.showWhen(false)
                objects["cloth"]?.showWhen(false)
                return
            }
            objects["cloth"]?.showWhen(dashboard && active != Space.Linus && active != Space.Lounge)
        }
        val elapsed = (now - lastTick).coerceAtMost(100)
        if (elapsed < if (active == Space.Home) 100 else 40) return
        lastTick = now
        if (active == Space.Home && rooms.getCurrentRoom() == null && reflection == null) return
        current = control
        val dark = session.blackout
        val glow = if (dark) 0f else session.glow
        if (glow > 0f && control != null && now - lastSample >= 125) {
            lastSample = now
            control.sampleLight { a, b ->
                if (current === control) {
                    targetLeft = rgb(a)
                    targetRight = rgb(b)
                }
            }
        }
        if (now - lastSample > 500) {
            targetLeft = Vector3(0f)
            targetRight = targetLeft
        }
        left = left.lerp(targetLeft, elapsed / 250f)
        right = right.lerp(targetRight, elapsed / 250f)
        val a = left * glow
        val b = right * glow
        if (active == Space.Home) {
            if (objects["spill"] == null || !objects.getValue("spill").getComponent<Visible>().isVisible) {
                val spill = reflection ?: RoomEffects(8, 8, 12, reality).also { reflection = it }
                show("spill", Pose()) { spill.mesh }
            }
            reflection?.reflect(
                rooms,
                screen.getComponent<Transform>().transform,
                SCREEN_WIDTH * session.size,
                eye.t,
                a,
                b,
            )
            return
        }
        val target = session.houseTarget
        val step = elapsed / 2000f
        house += (target - house).coerceIn(-step, step)
        if (dashboard) cloth?.reflectHouse(house)
        val fire = active == Space.Lounge && !dark && session.fire > 0f
        val spill = fire || glow > 0f
        objects.getValue("${active.name}-spill").showWhen(spill)
        objects["fire"]?.showWhen(fire)
        val heat = if (fire) flicker?.fire(now % 60000 / 1000f, session.fire) ?: 0f else 0f
        val room = loaded.getValue(active)
        room.illuminate(if (dark) 0f else house, !dark && session.aisle, a, b, heat)
        room.rig?.let { rig ->
            val picture = !dark && (control != null || session.inProgress)
            objects.getValue("${active.name}-projector").showWhen(picture)
            if (picture) rig.illuminate(a, b)
        }
    }

    private fun Entity.showWhen(visible: Boolean) {
        if (getComponent<Visible>().isVisible != visible) setComponent(Visible(visible))
    }

    fun close() {
        scope.cancel()
        current = null
        objects.keys.forEach { activity.unregisterMeshCreator("mesh://shelfskip-$it") }
    }
}
