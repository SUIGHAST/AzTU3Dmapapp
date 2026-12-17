package com.aztu.campusmap.data

import com.aztu.campusmap.model.CampusPlace
import java.util.PriorityQueue
import kotlin.math.hypot

/**
 * AZTU-nun vacib yerləri və kampus daxili 3D piyada marşrutu hesablayıcısı.
 *
 * Məkanlar aztuyerlər.odt sənədinə əsasən təyin edilib.
 */
object PlaceRepository {

    private val places = listOf(
        CampusPlace(
            id = "face_id",
            name = "Face ID giriş nöqtəsi",
            locationLabel = "1-ci korpusun ön girişi",
            buildingId = 1,
            iconEmoji = "🛂",
            lat = 40.3700846,
            lng = 49.8159743,
            worldX = 0.60f,
            worldY = 0.35f,
            markerZ = 0.36f
        ),
        CampusPlace(
            id = "dekanliq",
            name = "Dekanlıq",
            locationLabel = "1-ci korpus",
            buildingId = 1,
            iconEmoji = "🏛️",
            lat = 40.3700302,
            lng = 49.8153774,
            worldX = -0.303f,
            worldY = 0.353f,
            markerZ = 0.38f
        ),
        CampusPlace(
            id = "akt_zali",
            name = "Akt zalı",
            locationLabel = "1-ci korpus",
            buildingId = 1,
            iconEmoji = "🎭",
            lat = 40.3700125,
            lng = 49.8152080,
            worldX = -0.56f,
            worldY = 0.35f,
            markerZ = 0.38f
        ),
        CampusPlace(
            id = "inkubasiya",
            name = "Inkubasiya mərkəzi",
            locationLabel = "2-ci korpus",
            buildingId = 2,
            iconEmoji = "💡",
            lat = 40.3708935,
            lng = 49.8158370,
            worldX = 0.564f,
            worldY = 2.011f,
            markerZ = 0.38f
        ),
        CampusPlace(
            id = "donerxana",
            name = "Dönərxana",
            locationLabel = "3-cü korpusun qabağı",
            buildingId = 3,
            iconEmoji = "🌯",
            lat = 40.3693305,
            lng = 49.8164280,
            worldX = 1.12f,
            worldY = -1.26f,
            markerZ = 0.12f
        ),
        CampusPlace(
            id = "esas_bufet",
            name = "Əsas bufet",
            locationLabel = "6-cı korpus",
            buildingId = 6,
            iconEmoji = "🍽️",
            lat = 40.3704778,
            lng = 49.8146602,
            worldX = -1.281f,
            worldY = 1.394f,
            markerZ = 0.62f
        ),
        CampusPlace(
            id = "peerstack",
            name = "Peerstack",
            locationLabel = "7-ci korpus",
            buildingId = 7,
            iconEmoji = "💻",
            lat = 40.3700338,
            lng = 49.8147499,
            worldX = -1.24f,
            worldY = 0.48f,
            markerZ = 0.64f
        ),
        CampusPlace(
            id = "azset",
            name = "Azset",
            locationLabel = "7-ci korpus",
            buildingId = 7,
            iconEmoji = "⚙️",
            lat = 40.3699655,
            lng = 49.8147594,
            worldX = -1.24f,
            worldY = 0.34f,
            markerZ = 0.64f
        ),
        CampusPlace(
            id = "kitabxana",
            name = "Kitabxana",
            locationLabel = "7-ci korpus",
            buildingId = 7,
            iconEmoji = "📚",
            lat = 40.3698971,
            lng = 49.8147690,
            worldX = -1.24f,
            worldY = 0.20f,
            markerZ = 0.64f
        ),
        CampusPlace(
            id = "kofe_shop",
            name = "Kofe shop",
            locationLabel = "7-ci korpus",
            buildingId = 7,
            iconEmoji = "☕",
            lat = 40.3700729,
            lng = 49.8147444,
            worldX = -1.24f,
            worldY = 0.56f,
            markerZ = 0.64f
        )
    )

    fun getPlaces(): List<CampusPlace> = places

    /** Verilmiş korpus nömrəsi (1-7) üçün naviqasiya hədəfi yaradır. */
    fun placeForBuilding(buildingId: Int): CampusPlace? {
        return when (buildingId) {
            1 -> places.firstOrNull { it.id == "face_id" }
            2 -> CampusPlace("b2", "Korpus 2", "2-ci korpus", 2, "🏫", 40.3708935, 49.8158370, 0.564f, 2.011f, 0.38f)
            3 -> CampusPlace("b3", "Korpus 3", "3-cü korpus", 3, "🏫", 40.3692728, 49.8159469, 0.389f, -1.285f, 0.38f)
            4 -> CampusPlace("b4", "Korpus 4", "4-cü korpus", 4, "🏫", 40.3690754, 49.8152158, -0.745f, -1.545f, 0.38f)
            5 -> CampusPlace("b5", "Korpus 5", "5-ci korpus", 5, "🏫", 40.3709276, 49.8149577, -0.742f, 2.247f, 0.38f)
            6 -> CampusPlace("b6", "Korpus 6", "6-cı korpus", 6, "🏫", 40.3704778, 49.8146602, -1.281f, 1.394f, 0.62f)
            7 -> CampusPlace("b7", "Korpus 7", "7-ci korpus", 7, "🏫", 40.3699681, 49.8147592, -1.240f, 0.345f, 0.64f)
            else -> null
        }
    }

    // ── Kampus piyada yol qovşaqları (3D dünya koordinatları) ──────────
    private data class WayNode(val x: Float, val y: Float)

    private val wayNodes = listOf(
        WayNode(0.78f, 0.35f),    // 0: Əsas giriş önü (Face ID qarşısı)
        WayNode(0.95f, 1.15f),    // 1: Şimal-Şərq həyəti
        WayNode(0.95f, -0.50f),   // 2: Cənub-Şərq həyəti
        WayNode(1.12f, -1.26f),   // 3: Dönərxana (3-cü korpus qabağı)
        WayNode(0.15f, 1.78f),    // 4: Şimal keçidi (Korpus 2/5 arası)
        WayNode(-0.85f, 1.65f),   // 5: Qərb-Şimal həyəti (Korpus 6 qarşısı)
        WayNode(-0.85f, 0.35f),   // 6: Qərb-Mərkəz həyəti (Korpus 7 qarşısı)
        WayNode(-0.75f, -0.95f),  // 7: Qərb-Cənub parkı
        WayNode(0.20f, -1.08f)    // 8: Cənub keçidi (Korpus 3/4 arası)
    )

    private val wayEdges = arrayOf(
        intArrayOf(1, 2, 6),    // 0 <-> Şimal-Şərq, Cənub-Şərq, və Korpus 1 keçidi ilə Qərb-Mərkəz
        intArrayOf(0, 4),       // 1
        intArrayOf(0, 3, 8),    // 2
        intArrayOf(2),          // 3
        intArrayOf(1, 5),       // 4
        intArrayOf(4, 6),       // 5
        intArrayOf(0, 5, 7),    // 6
        intArrayOf(6, 8),       // 7
        intArrayOf(2, 7)        // 8
    )

    /**
     * İstifadəçinin mövqeyindən seçilmiş məkana 3D bələdçi marşrutu qaytarır.
     * Hər nöqtə (worldX, worldY) cütlüyüdür.
     */
    fun buildRoute3D(startX: Float, startY: Float, target: CampusPlace): List<Pair<Float, Float>> {
        val directDist = hypot(target.worldX - startX, target.worldY - startY)
        // Çox yaxındırsa birbaşa düz xətt
        if (directDist < 0.45f) {
            return listOf(startX to startY, target.worldX to target.worldY)
        }

        val startNode = nearestNodeIndex(startX, startY)
        val endNode = nearestNodeIndex(target.worldX, target.worldY)

        if (startNode == endNode) {
            return listOf(startX to startY, target.worldX to target.worldY)
        }

        val nodePath = shortestNodePath(startNode, endNode)
        val result = ArrayList<Pair<Float, Float>>(nodePath.size + 2)
        result.add(startX to startY)
        for (idx in nodePath) {
            val n = wayNodes[idx]
            result.add(n.x to n.y)
        }
        result.add(target.worldX to target.worldY)
        return result
    }

    /** Kampus yol şəbəkəsi üzrə təxmini piyada məsafəsini (metr) qaytarır. */
    fun routeDistanceMeters(startLat: Double, startLng: Double, target: CampusPlace): Double {
        val (sx, sy) = BuildingRepository.gpsToWorld3D(startLat, startLng)
        // Kampusdan çox uzaqdırsa birbaşa məsafə
        if (!BuildingRepository.isInsideCampus(startLat, startLng)) {
            return target.distanceMetersFrom(startLat, startLng)
        }
        val pts = buildRoute3D(sx, sy, target)
        var units = 0.0
        for (i in 0 until pts.size - 1) {
            units += hypot(
                (pts[i + 1].first - pts[i].first).toDouble(),
                (pts[i + 1].second - pts[i].second).toDouble()
            )
        }
        // 1 Blender vahidi ~ 55 metr
        return units * 55.3
    }

    private fun nearestNodeIndex(x: Float, y: Float): Int {
        var bestIdx = 0
        var bestDist = Float.MAX_VALUE
        for (i in wayNodes.indices) {
            val d = hypot(wayNodes[i].x - x, wayNodes[i].y - y)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun shortestNodePath(start: Int, goal: Int): List<Int> {
        val n = wayNodes.size
        val dist = FloatArray(n) { Float.MAX_VALUE }
        val prev = IntArray(n) { -1 }
        dist[start] = 0f

        val pq = PriorityQueue<Pair<Int, Float>>(compareBy { it.second })
        pq.add(start to 0f)

        while (pq.isNotEmpty()) {
            val (u, d) = pq.poll() ?: break
            if (d > dist[u]) continue
            if (u == goal) break

            for (v in wayEdges[u]) {
                val w = hypot(wayNodes[v].x - wayNodes[u].x, wayNodes[v].y - wayNodes[u].y)
                val nd = d + w
                if (nd < dist[v]) {
                    dist[v] = nd
                    prev[v] = u
                    pq.add(v to nd)
                }
            }
        }

        val path = ArrayList<Int>()
        var cur = goal
        while (cur != -1) {
            path.add(cur)
            cur = prev[cur]
        }
        path.reverse()
        return path
    }
}
