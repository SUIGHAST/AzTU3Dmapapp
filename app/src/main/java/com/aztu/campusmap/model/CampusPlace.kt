package com.aztu.campusmap.model

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Universitet ərazisində naviqasiya edilə bilən məkan (yer) modeli.
 */
data class CampusPlace(
    val id: String,
    val name: String,
    val locationLabel: String,
    val buildingId: Int?,
    val iconEmoji: String,
    val lat: Double,
    val lng: Double,
    val worldX: Float,
    val worldY: Float,
    val markerZ: Float
) {
    /** Verilmiş GPS nöqtəsindən bu məkana qədər olan məsafəni (metr) qaytarır. */
    fun distanceMetersFrom(myLat: Double, myLng: Double): Double {
        val dy = (lat - myLat) * Building.METERS_PER_LAT
        val dx = (lng - myLng) * Building.METERS_PER_LNG
        return hypot(dx, dy)
    }

    /** Verilmiş GPS nöqtəsindən bu məkana doğru coğrafi istiqaməti (Azərbaycanca) qaytarır. */
    fun directionHintFrom(myLat: Double, myLng: Double): String {
        val dy = (lat - myLat) * Building.METERS_PER_LAT
        val dx = (lng - myLng) * Building.METERS_PER_LNG
        // Bucaq: 0° = Şərq (+X), 90° = Şimal (+Y)
        val deg = Math.toDegrees(atan2(dy, dx))
        return when {
            deg >= -22.5 && deg < 22.5 -> "Şərqə doğru (Hüseyn Cavid pr. tərəfə)"
            deg >= 22.5 && deg < 67.5 -> "Şimal-şərqə doğru"
            deg >= 67.5 && deg < 112.5 -> "Şimala doğru"
            deg >= 112.5 && deg < 157.5 -> "Şimal-qərbə doğru"
            deg >= 157.5 || deg < -157.5 -> "Qərbə doğru"
            deg >= -157.5 && deg < -112.5 -> "Cənub-qərbə doğru"
            deg >= -112.5 && deg < -67.5 -> "Cənuba doğru"
            else -> "Cənub-şərqə doğru"
        }
    }
}
