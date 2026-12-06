package com.aztu.campusmap.model

import kotlin.math.hypot

/** Coğrafi nöqtə (Enlik, Uzunluq). */
data class GeoPoint(
    val lat: Double,
    val lng: Double
)

/**
 * AZTU Kampus binası modeli (poliqon əsaslı GPS sərhədləri ilə).
 *
 * @param id          Korpus nömrəsi (1-7)
 * @param name        Qısa ad (məs. "Korpus 1")
 * @param description Təsvir (məs. "Baş korpus (Əsas giriş)")
 * @param color       3D xəritədə əsas rəng (ARGB int)
 * @param polygon     Binanın GPS künc nöqtələri (ardıcıl poliqon)
 */
data class Building(
    val id: Int,
    val name: String,
    val description: String,
    val color: Int,
    val polygon: List<GeoPoint>
) {
    companion object {
        // Bakı (~40.37° N) üçün dərəcə -> metr çevirmə əmsalları
        const val METERS_PER_LAT = 111_040.0
        const val METERS_PER_LNG = 84_812.0
    }

    /**
     * Ray-casting alqoritmi ilə verilmiş GPS nöqtəsinin
     * bina poliqonunun daxilində olub-olmadığını yoxlayır.
     */
    fun containsPoint(lat: Double, lng: Double): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val yi = polygon[i].lat
            val xi = polygon[i].lng
            val yj = polygon[j].lat
            val xj = polygon[j].lng

            val intersect = ((yi > lat) != (yj > lat)) &&
                (lng < (xj - xi) * (lat - yi) / (yj - yi + 1e-15) + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    /**
     * Nöqtədən binanın sərhədinə qədər olan minimum məsafəni (metrlə) hesablayır.
     * Nöqtə binanın daxilindədirsə 0.0 qaytarır.
     */
    fun distanceMetersTo(lat: Double, lng: Double): Double {
        if (containsPoint(lat, lng)) return 0.0
        if (polygon.isEmpty()) return Double.MAX_VALUE

        var minDist = Double.MAX_VALUE
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val d = pointToSegmentMeters(lat, lng, a, b)
            if (d < minDist) minDist = d
        }
        return minDist
    }

    private fun pointToSegmentMeters(
        pLat: Double,
        pLng: Double,
        a: GeoPoint,
        b: GeoPoint
    ): Double {
        val ax = a.lng * METERS_PER_LNG
        val ay = a.lat * METERS_PER_LAT
        val bx = b.lng * METERS_PER_LNG
        val by = b.lat * METERS_PER_LAT
        val px = pLng * METERS_PER_LNG
        val py = pLat * METERS_PER_LAT

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-9) return hypot(px - ax, py - ay)

        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = ax + t * dx
        val projY = ay + t * dy
        return hypot(px - projX, py - projY)
    }
}
