package com.sammykins.quest

import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3
import com.meta.spatial.mruk.MRUKAnchor
import com.meta.spatial.mruk.MRUKFeature
import com.meta.spatial.mruk.MRUKPlane
import com.meta.spatial.mruk.SurfaceType
import com.meta.spatial.toolkit.getAbsoluteTransform
import java.util.UUID

internal const val SCREEN_WIDTH = 3.2f
internal const val SCREEN_HEIGHT = 1.8f

internal fun MRUKFeature.wallBehind(
    eye: Pose,
    film: Pose,
): WallPin? {
    val room = getCurrentRoom() ?: return null
    val walls = room.walls.associateBy { it.getComponent<MRUKAnchor>().uuid }
    // The viewer may be looking down at the remote when they tap Pin.
    val ray = (film.t - eye.t).normalize()
    val hit =
        raycastRoomAll(room.anchor.uuid, eye.t, ray, 12f, SurfaceType.PLANE)
            .filter { it.sceneAnchorUuid in walls }
            .minByOrNull { it.hitDistance } ?: return null
    val anchor = getAbsoluteTransform(walls.getValue(hit.sceneAnchorUuid))
    val local = anchor.inverse() * hit.hitPosition
    val side = if (anchor.forward().dot(eye.t - anchor.t) >= 0f) 1f else -1f
    return WallPin(hit.sceneAnchorUuid, local, side)
}

internal class WallPin(
    private val id: UUID,
    private val local: Vector3,
    private val side: Float,
) {
    class Fit(
        val pose: Pose,
        val size: Float,
    )

    fun resolve(
        rooms: MRUKFeature,
        wanted: Float,
    ): Fit? {
        val entity =
            rooms.getCurrentRoom()?.walls?.firstOrNull { it.getComponent<MRUKAnchor>().uuid == id } ?: return null
        val plane = entity.tryGetComponent<MRUKPlane>() ?: return null
        val low = plane.min
        val high = plane.max
        val width = high.x - low.x
        val height = high.y - low.y
        val size = minOf(wanted, width / SCREEN_WIDTH, height / SCREEN_HEIGHT)
        if (size < 0.5f) return null
        val dx = ((width - SCREEN_WIDTH * size) / 2).coerceAtLeast(0f)
        val dy = ((height - SCREEN_HEIGHT * size) / 2).coerceAtLeast(0f)
        val centerX = (low.x + high.x) / 2
        val centerY = (low.y + high.y) / 2
        val anchor = getAbsoluteTransform(entity)
        val point =
            anchor *
                Vector3(
                    local.x.coerceIn(centerX - dx, centerX + dx),
                    local.y.coerceIn(centerY - dy, centerY + dy),
                    side * 0.04f,
                )
        return Fit(Pose(point, Quaternion.lookRotation(anchor.forward() * -side)), size)
    }
}
