package com.sammykins.quest

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.graphics.Color
import com.meta.spatial.core.Vector3
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.DepthTest
import com.meta.spatial.runtime.DepthWrite
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.TriangleMesh
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The Blender export batches surfaces by light source, not by furniture or texture.
private enum class Zone(
    val left: Float = 0.5f,
    val spill: Float = 1f,
    val heat: Float = 0f,
) {
    Fixtures(spill = 0f),
    Aisle(spill = 0f),
    Seats(spill = 0.55f),
    Centre,
    Left(0.9f),
    Right(0.1f),
    Hearth(heat = 1f),
    Mantel(heat = 0.28f),
    Floor(heat = 0.5f),
    Furniture(heat = 0.18f),
    Skyline(spill = 0f),
}

internal class RoomMesh(
    assets: AssetManager,
    space: Space,
) {
    private val name = space.name.lowercase()
    val rig =
        if (space == Space.Gold || space == Space.Imax) {
            assets.open("rooms/$name.json").bufferedReader().use { ProjectionRig(JSONObject(it.readText())) }
        } else {
            null
        }
    private val zones: List<Zone>
    private val vertexOffsets: IntArray
    private val normals: FloatArray
    private val spillIndices: IntArray
    private val positions: FloatArray
    private val uv: FloatArray
    private val indices: IntArray
    private val atlas = assets.open("rooms/$name.webp").use { requireNotNull(BitmapFactory.decodeStream(it)) }
    private val bounce = assets.open("rooms/$name-spill.webp").use { requireNotNull(BitmapFactory.decodeStream(it)) }
    private var lights: LightLayer? = null
    private var reflections: LightLayer? = null

    init {
        val data =
            ByteBuffer
                .wrap(
                    assets.open("rooms/$name.mesh").use { it.readBytes() },
                ).order(ByteOrder.LITTLE_ENDIAN)
        val vertices = data.int
        val count = data.int
        val groups = data.int
        require(vertices in 1..65535 && count in 3..300000 && count % 3 == 0 && groups in 1..Zone.entries.size)
        val offsets = IntArray(groups + 1)
        var end = 0
        zones =
            List(groups) { i ->
                val zone = Zone.entries[data.int]
                val length = data.int
                require(length in 3..count && length % 3 == 0)
                end += length
                offsets[i + 1] = end
                zone
            }
        require(end == count && data.remaining() == vertices * 20 + count * 4)
        // Split shared vertices at lighting boundaries so each zone can be tinted in one fill.
        val start = data.position()
        data.position(start + vertices * 20)
        val remap = IntArray(vertices) { -1 }
        val sources = IntArray(minOf(count, 65535))
        vertexOffsets = IntArray(groups + 1)
        indices = IntArray(count)
        var next = 0
        var spillCount = 0
        zones.forEachIndexed { group, zone ->
            for (i in offsets[group] until offsets[group + 1]) {
                val source = data.int
                require(source in remap.indices)
                if (remap[source] < vertexOffsets[group]) {
                    require(next < sources.size)
                    sources[next] = source
                    remap[source] = next++
                }
                indices[i] = remap[source]
            }
            vertexOffsets[group + 1] = next
            if (zone.spill > 0f) spillCount += offsets[group + 1] - offsets[group]
        }
        positions = FloatArray(next * 3)
        uv = FloatArray(next * 2)
        normals = FloatArray(positions.size) { if (it % 3 == 1) 1f else 0f }
        repeat(next) { i ->
            data.position(start + sources[i] * 20)
            repeat(3) { positions[i * 3 + it] = data.float }
            repeat(2) { uv[i * 2 + it] = data.float }
        }
        spillIndices = IntArray(spillCount)
        var cursor = 0
        zones.forEachIndexed { group, zone ->
            if (zone.spill > 0f) {
                indices.copyInto(spillIndices, cursor, offsets[group], offsets[group + 1])
                cursor += offsets[group + 1] - offsets[group]
            }
        }
    }

    fun create(reality: RealityRenderer): SceneMesh =
        LightLayer(reality.material(SceneTexture(atlas)), Color.WHITE, indices)
            .also {
                lights =
                    it
            }.mesh

    fun createSpill(reality: RealityRenderer): SceneMesh {
        val material =
            reality.material(SceneTexture(bounce), AlphaMode.ADDITIVE).apply {
                setDepthTest(DepthTest.EQUAL)
                setDepthWrite(DepthWrite.DISABLE)
            }
        return LightLayer(material, Color.BLACK, spillIndices).also { reflections = it }.mesh
    }

    private inner class LightLayer(
        material: SceneMaterial,
        initial: Int,
        surfaces: IntArray,
    ) {
        private val colors = IntArray(uv.size / 2) { initial }
        private val previous = IntArray(zones.size) { initial }
        private val triangles =
            TriangleMesh(colors.size, surfaces.size, intArrayOf(0, surfaces.size), arrayOf(material))
        private var changed = false
        val mesh: SceneMesh

        init {
            triangles.updateGeometry(0, positions, normals, uv, colors)
            triangles.updatePrimitives(0, surfaces)
            mesh = SceneMesh.fromTriangleMesh(triangles, false)
        }

        fun tint(
            index: Int,
            rgb: Vector3,
        ) {
            val value = Color.rgb(rgb.x.coerceIn(0f, 1f), rgb.y.coerceIn(0f, 1f), rgb.z.coerceIn(0f, 1f))
            if (previous[index] == value) return
            previous[index] = value
            colors.fill(value, vertexOffsets[index], vertexOffsets[index + 1])
            changed = true
        }

        fun upload() {
            if (!changed) return
            triangles.updateGeometry(0, positions, normals, uv, colors)
            mesh.updateWithTriangleMesh(triangles, false)
            changed = false
        }
    }

    fun illuminate(
        house: Float,
        aisle: Boolean,
        left: Vector3,
        right: Vector3,
        fire: Float,
    ) {
        zones.forEachIndexed { index, zone ->
            val ambient =
                when (zone) {
                    Zone.Aisle -> if (aisle) maxOf(house, 0.22f) else 0f
                    Zone.Skyline -> house * 0.7f
                    else -> house
                }
            val reflected = right.lerp(left, zone.left) * zone.spill
            val flame = Vector3(1f, 0.32f, 0.07f) * (zone.heat * fire)
            lights?.tint(index, Vector3(ambient))
            reflections?.tint(index, reflected + flame)
        }
        lights?.upload()
        reflections?.upload()
    }
}
