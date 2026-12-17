package com.sammykins.quest

import android.graphics.Color
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Vector3
import com.meta.spatial.mruk.MRUKFeature
import com.meta.spatial.mruk.MRUKPlane
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.DepthWrite
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.TriangleMesh
import com.meta.spatial.toolkit.getAbsoluteTransform
import kotlin.math.sin

// Both effects use a single reusable additive mesh, independent of the movie surface.
internal class RoomEffects(
    private val columns: Int,
    rows: Int,
    private val patches: Int,
    reality: RealityRenderer,
) {
    private val stride = (columns + 1) * (rows + 1)
    private val colors = IntArray(stride * patches)
    private val positions = FloatArray(colors.size * 3)
    private val normals = FloatArray(positions.size) { if (it % 3 == 2) -1f else 0f }
    private val uv = FloatArray(colors.size * 2)
    private val material =
        reality.material(SceneTexture(Color.valueOf(Color.WHITE)), AlphaMode.ADDITIVE).apply {
            setDepthWrite(DepthWrite.DISABLE)
        }
    private val count = columns * rows * patches * 6
    private val triangles = TriangleMesh(colors.size, count, intArrayOf(0, count), arrayOf(material))
    val mesh: SceneMesh

    init {
        val winding = intArrayOf(0, columns + 1, 1, 1, columns + 1, columns + 2)
        val indices =
            IntArray(count) { i ->
                val cell = i / 6
                val patch = cell / (columns * rows)
                patch * stride + (cell / columns % rows) * (columns + 1) + cell % columns + winding[i % 6]
            }
        triangles.updateGeometry(0, positions, normals, uv, colors)
        triangles.updatePrimitives(0, indices)
        mesh = SceneMesh.fromTriangleMesh(triangles, false)
    }

    private fun point(
        index: Int,
        position: Vector3,
        rgb: Vector3,
    ) {
        positions[index * 3] = position.x
        positions[index * 3 + 1] = position.y
        positions[index * 3 + 2] = position.z
        colors[index] = Color.rgb(rgb.x.coerceIn(0f, 1f), rgb.y.coerceIn(0f, 1f), rgb.z.coerceIn(0f, 1f))
    }

    private fun upload() {
        triangles.updateGeometry(0, positions, normals, uv, colors)
        mesh.updateWithTriangleMesh(triangles, false)
    }

    private var lastHouse = -1f

    fun reflectHouse(house: Float) {
        if (house == lastHouse) return
        lastHouse = house
        for (y in -1..1) {
            for (x in -1..1) {
                val light = house * (0.28f - 0.07f * x * x - 0.04f * y * y)
                point(
                    (y + 1) * 3 + x + 1,
                    Vector3(x * SCREEN_WIDTH / 2, y * SCREEN_HEIGHT / 2, 0f),
                    Vector3(1f, 0.95f, 0.88f) * light,
                )
            }
        }
        upload()
    }

    fun fire(
        time: Float,
        strength: Float,
    ): Float {
        var heat = 0f
        for (i in 0 until patches) {
            val phase = i * 2.4f
            val wave = 0.65f + 0.19f * sin(time * 9f + phase) + 0.16f * sin(time * 13f + i * 0.17f)
            val height = strength * wave
            heat += height
            val x = -1.85f + 3.7f * i / (patches - 1)
            for (y in 0..3) {
                val t = y / 3f
                val sway = 0.032f * t * t * sin(phase + time * 7f)
                for (j in 0..2) {
                    val p =
                        Vector3(
                            x + sway + (j - 1) * 0.039f * (1f - t * 0.95f),
                            -1.015f + t * height * 0.16f,
                            4.42f + 0.042f * sin(phase),
                        )
                    val light =
                        if (j ==
                            1
                        ) {
                            Vector3(1f, 0.64f - 0.5f * t, 0.15f) * (strength * (1f - t))
                        } else {
                            Vector3(0f)
                        }
                    point(i * stride + y * 3 + j, p, light)
                }
            }
        }
        upload()
        return heat / patches
    }

    fun reflect(
        rooms: MRUKFeature,
        screen: Pose,
        width: Float,
        eye: Vector3,
        left: Vector3,
        right: Vector3,
    ) {
        val room = rooms.getCurrentRoom()
        colors.fill(Color.BLACK)
        if (room != null) {
            val inverse = screen.inverse()
            for ((index, entity) in (room.floors + room.walls).take(patches).withIndex()) {
                val plane = entity.tryGetComponent<MRUKPlane>() ?: continue
                val pose = getAbsoluteTransform(entity)
                val offset = if (pose.forward().dot(eye - pose.t) > 0f) 0.012f else -0.012f
                for (y in 0..columns) {
                    for (x in 0..columns) {
                        val pos =
                            pose *
                                Vector3(
                                    plane.min.x + (plane.max.x - plane.min.x) * x / columns,
                                    plane.min.y + (plane.max.y - plane.min.y) * y / columns,
                                    offset,
                                )
                        val local = (inverse * pos) / width
                        val distance =
                            Vector3(
                                (kotlin.math.abs(local.x) - 0.5f).coerceAtLeast(0f),
                                (
                                    kotlin.math.abs(local.y) -
                                        0.28125f
                                ).coerceAtLeast(0f),
                                local.z,
                            )
                        val tint = left.lerp(right, (local.x + 0.5f).coerceIn(0f, 1f))
                        point(
                            index * stride + y * (columns + 1) + x,
                            pos,
                            tint * (0.45f / (1f + 18f * distance.dot(distance))),
                        )
                    }
                }
            }
        }
        upload()
    }
}
