package com.sammykins.quest

import android.graphics.Color
import com.meta.spatial.runtime.MaterialSidedness
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.TriangleMesh
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// A bevel, an aluminium edge and a rubber back behind the touchable panel.
internal fun handsetShell(): SceneMesh {
    val radius = 54f / REMOTE_DP_PER_METRE
    val rings = floatArrayOf(radius, radius + 0.002f, radius + 0.002f, radius - 0.003f, 0f)
    val depth = floatArrayOf(0.001f, 0.003f, 0.012f, 0.018f, 0.018f)
    val shades =
        intArrayOf(0xff777f8b.toInt(), 0xff495360.toInt(), 0xff252930.toInt(), 0xff15171c.toInt(), 0xff15171c.toInt())
    val sides = 36
    val count = sides * rings.size
    val positions = FloatArray(count * 3)
    val normals = FloatArray(count * 3)
    for (i in 0 until count) {
        val ring = i / sides
        val corner = i % sides / 9
        val angle = (corner + i % 9 / 8.0) * PI / 2
        if (ring != rings.lastIndex) {
            val x = (REMOTE_WIDTH / 2 - radius) * if (corner == 0 || corner == 3) 1 else -1
            val y = (REMOTE_HEIGHT / 2 - radius) * if (corner < 2) 1 else -1
            positions[3 * i] = x + rings[ring] * cos(angle).toFloat()
            positions[3 * i + 1] = y + rings[ring] * sin(angle).toFloat()
        }
        positions[3 * i + 2] = depth[ring]
        normals[3 * i + 2] = 1f
    }
    val indices = IntArray(sides * (6 * (rings.size - 2) + 3))
    var index = 0
    for (i in 0 until count - sides) {
        val next = if ((i + 1) % sides == 0) i + 1 - sides else i + 1
        indices[index++] = i
        indices[index++] = next
        indices[index++] = i + sides
        if (i + sides < count - sides) {
            indices[index++] = next
            indices[index++] = next + sides
            indices[index++] = i + sides
        }
    }
    val material =
        SceneMaterial(SceneTexture(Color.valueOf(Color.WHITE))).apply {
            setUnlit(true)
            setSidedness(MaterialSidedness.DOUBLE_SIDED)
        }
    val mesh = TriangleMesh(count, indices.size, intArrayOf(0, indices.size), arrayOf(material))
    mesh.updateGeometry(0, positions, normals, FloatArray(count * 2), IntArray(count) { shades[it / sides] })
    mesh.updatePrimitives(0, indices)
    return SceneMesh.fromTriangleMesh(mesh, false)
}
