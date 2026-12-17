package com.aztu.campusmap.model

import kotlin.math.hypot

/**
 * Wi-Fi şəbəkəsində tapılan digər cihazın məlumat modeli.
 */
data class PeerDevice(
    val deviceId: String,
    val broadcastName: String,
    val customAlias: String?,
    val lat: Double,
    val lng: Double,
    val buildingId: Int?,
    val buildingName: String?,
    val ipAddress: String,
    val lastSeenMs: Long
) {
    /** İstifadəçinin verdiyi ad varsa onu, yoxdursa cihazın öz adını qaytarır. */
    val displayName: String
        get() = customAlias?.takeIf { it.isNotBlank() } ?: broadcastName

    /** Verilmiş koordinatdan bu cihaza qədər olan məsafəni (metrlə) hesablayır. */
    fun distanceMetersFrom(myLat: Double, myLng: Double): Double {
        val dy = (lat - myLat) * Building.METERS_PER_LAT
        val dx = (lng - myLng) * Building.METERS_PER_LNG
        return hypot(dx, dy)
    }

    /** Hər cihaz ID-sinə sabit rəng verir. */
    fun markerColorRgb(): FloatArray {
        val palette = arrayOf(
            floatArrayOf(0.96f, 0.49f, 0.00f), // Narıncı
            floatArrayOf(0.56f, 0.14f, 0.67f), // Bənövşəyi
            floatArrayOf(0.00f, 0.67f, 0.76f), // Firuzəyi
            floatArrayOf(0.85f, 0.11f, 0.38f), // Moruğu
            floatArrayOf(0.26f, 0.63f, 0.28f)  // Yaşıl
        )
        val idx = (deviceId.hashCode() and 0x7FFFFFFF) % palette.size
        return palette[idx]
    }
}

/**
 * "Mən burdayam" bildirişi ilə və ya əl ilə xəritədə qeyd olunmuş cihaz mövqeyi.
 */
data class PinnedSpot(
    val deviceId: String,
    val label: String,
    val lat: Double,
    val lng: Double,
    val buildingId: Int?,
    val buildingName: String?,
    val message: String,
    val pinnedAtMs: Long
)
