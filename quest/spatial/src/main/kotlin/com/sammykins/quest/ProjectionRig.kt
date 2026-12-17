package com.sammykins.quest

import android.graphics.Bitmap
import android.graphics.Color
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.DepthTest
import com.meta.spatial.runtime.DepthWrite
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.TriangleMesh
import org.json.JSONObject
import kotlin.math.sqrt

private fun JSONObject.vector(name: String): Vector3 {
    val values = getJSONArray(name)
    return Vector3(values.getDouble(0).toFloat(), values.getDouble(1).toFloat(), values.getDouble(2).toFloat())
}

internal class ProjectionRig private constructor(
    data: JSONObject,
    projector: JSONObject,
) {
    constructor(data: JSONObject) : this(data, data.getJSONObject("projector"))

    val screen = data.vector("mount") to data.getDouble("width").toFloat()
    val leftDock = data.getJSONObject("remoteBase").vector("left")
    val rightDock = data.getJSONObject("remoteBase").vector("right")
    private val tint = projector.vector("tintLinear")
    private val airCap = projector.getDouble("airCap").toFloat()
    private val lensCap = projector.getDouble("lensCap").toFloat()
    private val air = projector.getInt("airBaseSrgb")
    private val gain: FloatArray
    private val positions: FloatArray
    private val normals: FloatArray
    private val uv: FloatArray
    private val colors: IntArray
    private val indices: IntArray
    private lateinit var triangles: TriangleMesh
    private lateinit var mesh: SceneMesh

    init {
        val points = projector.getJSONArray("xyzGain")
        val size = points.length()
        gain = FloatArray(size)
        positions = FloatArray(size * 3)
        normals = FloatArray(size * 3) { if (it % 3 == 2) 1f else 0f }
        uv = FloatArray(size * 2) { if (it % 2 == 0) 0.25f else 0.5f }
        colors = IntArray(size) { Color.BLACK }
        repeat(size) { i ->
            val point = points.getJSONArray(i)
            repeat(3) { positions[i * 3 + it] = point.getDouble(it).toFloat() }
            gain[i] = point.getDouble(3).toFloat()
        }
        // Two texels in one draw keep the faint shaft from rounding to black in 8-bit vertex colours.
        val unit =
            Color
                .valueOf(
                    Color.rgb(air, air, air),
                ).convert(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.LINEAR_SRGB))
                .red()
        val ports = projector.getJSONArray("ports")
        repeat(ports.length()) { index ->
            val port = ports.getJSONObject(index)
            for (i in port.getInt("firstAirVertex") until port.getInt("endVertex")) {
                uv[i * 2] = 0.75f
                gain[i] /= unit
            }
        }
        val faces = projector.getJSONArray("indices")
        indices = IntArray(faces.length()) { faces.getInt(it).also { v -> require(v in gain.indices) } }
    }

    fun create(reality: RealityRenderer): SceneMesh {
        val palette =
            Bitmap.createBitmap(
                intArrayOf(Color.WHITE, Color.rgb(air, air, air)),
                2,
                1,
                Bitmap.Config.ARGB_8888,
            )
        val material =
            reality.material(SceneTexture(palette), AlphaMode.ADDITIVE).apply {
                setDepthTest(DepthTest.LESS_OR_EQUAL)
                setDepthWrite(DepthWrite.DISABLE)
            }
        triangles = TriangleMesh(colors.size, indices.size, intArrayOf(0, indices.size), arrayOf(material))
        triangles.updateGeometry(0, positions, normals, uv, colors)
        triangles.updatePrimitives(0, indices)
        mesh = SceneMesh.fromTriangleMesh(triangles, false)
        return mesh
    }

    fun illuminate(
        left: Vector3,
        right: Vector3,
    ) {
        if (!::mesh.isInitialized) return
        val mean = (left + right) * 0.5f
        val power = (0.2126f * mean.x + 0.7152f * mean.y + 0.0722f * mean.z).coerceIn(0f, airCap)
        // Even a black frame leaves a little light in the lens, but none in the air.
        val core = lensCap * sqrt(power / airCap).coerceAtLeast(0.08f)
        var changed = false
        for (i in colors.indices) {
            val level = (gain[i] * (if (uv[i * 2] < 0.5f) core else power)).coerceIn(0f, 1f)
            val color = Color.rgb(tint.x * level, tint.y * level, tint.z * level)
            if (color != colors[i]) {
                colors[i] = color
                changed = true
            }
        }
        if (changed) {
            triangles.updateGeometry(0, positions, normals, uv, colors)
            mesh.updateWithTriangleMesh(triangles, false)
        }
    }
}
