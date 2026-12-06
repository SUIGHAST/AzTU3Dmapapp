package com.aztu.campusmap

import android.content.Context
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Blender-dən ixrac edilmiş tək bir 3D bina və ya keçid meşi.
 */
data class Mesh3D(
    val id: Int,
    val name: String,
    val centerX: Float,
    val centerY: Float,
    val topZ: Float,
    val vertexBuffer: FloatBuffer,
    val normalBuffer: FloatBuffer,
    val vertexCount: Int,
    val edgeBuffer: FloatBuffer,
    val edgeVertexCount: Int
)

/**
 * `assets/campus_3d.json` faylından AZTU-nun 3D kampus modelini yükləyir.
 */
object Campus3DModelLoader {

    fun load(context: Context): List<Mesh3D> {
        val jsonText = context.assets.open("campus_3d.json")
            .bufferedReader()
            .use { it.readText() }

        val root = JSONObject(jsonText)
        val arr = root.getJSONArray("meshes")
        val result = ArrayList<Mesh3D>(arr.length())

        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val id = obj.getInt("id")
            val name = obj.getString("name")

            val centerArr = obj.getJSONArray("center")
            val cx = centerArr.getDouble(0).toFloat()
            val cy = centerArr.getDouble(1).toFloat()
            val topZ = centerArr.getDouble(2).toFloat()

            val verts = jsonToFloatArray(obj.getJSONArray("vertices"))
            val norms = jsonToFloatArray(obj.getJSONArray("normals"))
            val edges = jsonToFloatArray(obj.getJSONArray("edges"))

            result.add(
                Mesh3D(
                    id = id,
                    name = name,
                    centerX = cx,
                    centerY = cy,
                    topZ = topZ,
                    vertexBuffer = toFloatBuffer(verts),
                    normalBuffer = toFloatBuffer(norms),
                    vertexCount = verts.size / 3,
                    edgeBuffer = toFloatBuffer(edges),
                    edgeVertexCount = edges.size / 3
                )
            )
        }
        return result
    }

    private fun jsonToFloatArray(arr: org.json.JSONArray): FloatArray {
        val out = FloatArray(arr.length())
        for (i in 0 until arr.length()) {
            out[i] = arr.getDouble(i).toFloat()
        }
        return out
    }

    fun toFloatBuffer(data: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
    }
}
