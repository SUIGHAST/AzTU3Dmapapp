package com.aztu.campusmap.data

import android.graphics.Color
import com.aztu.campusmap.model.Building
import com.aztu.campusmap.model.GeoPoint

/**
 * AZTU kampus binaları məlumat bazası.
 *
 * Bütün 7 korpusun künc GPS koordinatları real kampus xəritəsindən götürülüb.
 * Bina daxilində GPS ±10m sürüşməsinə qarşı yaxınlıq toleransı dəstəklənir.
 */
object BuildingRepository {

    // ── AZTU kampus GPS hüdudları (~35m ehtiyat zonası ilə) ─────
    const val CAMPUS_NORTH_LAT = 40.37145
    const val CAMPUS_SOUTH_LAT = 40.36860
    const val CAMPUS_WEST_LNG  = 49.81405
    const val CAMPUS_EAST_LNG  = 49.81680

    // Bina daxilində GPS sürüşməsi üçün tolerans (metr)
    private const val INDOOR_TOLERANCE_METERS = 12.0

    // GPS -> 3D Blender dünyası çevirməsi üçün istinad nöqtəsi
    private const val REF_LAT = 40.370
    private const val REF_LNG = 49.815

    // ── 7 Korpusun dəqiq GPS poliqonları ─────────────────────
    private val buildings = listOf(

        // ═══ Korpus 1 ═══ Baş bina (Əsas giriş)
        Building(
            id = 1,
            name = "Korpus 1",
            description = "Baş korpus (Əsas giriş)",
            color = Color.parseColor("#1E88E5"),
            polygon = listOf(
                GeoPoint(40.3697516200735, 49.8159863057438),
                GeoPoint(40.369464648241674, 49.815438229002694),
                GeoPoint(40.37000594139416, 49.815088632727516),
                GeoPoint(40.370588471072686, 49.81526681405487),
                GeoPoint(40.370392576698485, 49.815900598269884)
            )
        ),

        // ═══ Korpus 2 ═══ Şimal-Şərq korpusu (L-forma)
        Building(
            id = 2,
            name = "Korpus 2",
            description = "Şimal-şərq korpusu",
            color = Color.parseColor("#00ACC1"),
            polygon = listOf(
                GeoPoint(40.370665536968204, 49.81617992267645),
                GeoPoint(40.370661325467864, 49.81599566114084),
                GeoPoint(40.37094209158145, 49.81594222529552),
                GeoPoint(40.3708957652533, 49.815387598073364),
                GeoPoint(40.371036147967935, 49.81536917191981),
                GeoPoint(40.3710908971474, 49.81610806067756)
            )
        ),

        // ═══ Korpus 3 ═══ Cənub-Şərq korpusu (U-forma)
        Building(
            id = 3,
            name = "Korpus 3",
            description = "Cənub-şərq korpusu",
            color = Color.parseColor("#43A047"),
            polygon = listOf(
                GeoPoint(40.36952853236976, 49.81633329474344),
                GeoPoint(40.36910103303941, 49.8163817834629),
                GeoPoint(40.36905049384467, 49.815655793012645),
                GeoPoint(40.36926949674813, 49.81562999639766),
                GeoPoint(40.36928774695794, 49.815858480701806),
                GeoPoint(40.369201775508955, 49.81586175694934),
                GeoPoint(40.3692303675225, 49.8161750683904)
            )
        ),

        // ═══ Korpus 4 ═══ Cənub-Qərb korpusu
        Building(
            id = 4,
            name = "Korpus 4",
            description = "Cənub-qərb korpusu",
            color = Color.parseColor("#FB8C00"),
            polygon = listOf(
                GeoPoint(40.36918997513528, 49.81562081264273),
                GeoPoint(40.3690345860957, 49.81564191119926),
                GeoPoint(40.36897181800771, 49.81483815666503),
                GeoPoint(40.36912720719199, 49.814803997097336)
            )
        ),

        // ═══ Korpus 5 ═══ Şimal-Qərb korpusu
        Building(
            id = 5,
            name = "Korpus 5",
            description = "Şimal-qərb korpusu",
            color = Color.parseColor("#8E24AA"),
            polygon = listOf(
                GeoPoint(40.37103495626415, 49.81536457898973),
                GeoPoint(40.37087942383463, 49.81539532394532),
                GeoPoint(40.3708082160965, 49.81457012933737),
                GeoPoint(40.370974055054376, 49.814554141960464)
            )
        ),

        // ═══ Korpus 6 ═══ Qərb binası (Şimal hissəsi)
        Building(
            id = 6,
            name = "Korpus 6",
            description = "Qərb korpusu (şimal)",
            color = Color.parseColor("#D81B60"),
            polygon = listOf(
                GeoPoint(40.37081502286007, 49.81466958325196),
                GeoPoint(40.37078176362153, 49.81446636250551),
                GeoPoint(40.37012804422226, 49.81455367215953),
                GeoPoint(40.37018882892503, 49.81480205307187)
            )
        ),

        // ═══ Korpus 7 ═══ Qərb binası (Mərkəz hissəsi)
        Building(
            id = 7,
            name = "Korpus 7",
            description = "Qərb korpusu (mərkəz)",
            color = Color.parseColor("#FFB300"),
            polygon = listOf(
                GeoPoint(40.370159153537635, 49.81495162677838),
                GeoPoint(40.37010480646924, 49.814557787056614),
                GeoPoint(40.3698009213496, 49.81459797478333),
                GeoPoint(40.36990272684458, 49.814984781652925)
            )
        )
    )

    /** Bütün binaların siyahısını qaytarır. */
    fun getBuildings(): List<Building> = buildings

    /**
     * Verilmiş GPS koordinatına uyğun binanı tapır.
     * Əvvəlcə dəqiq poliqon daxilini yoxlayır, tapılmasa bina içi GPS
     * sürüşməsi üçün 12 metr radiusdakı ən yaxın binanı qaytarır.
     */
    fun findBuildingAtLocation(lat: Double, lng: Double): Building? {
        buildings.firstOrNull { it.containsPoint(lat, lng) }?.let { return it }

        val nearest = findNearestBuilding(lat, lng) ?: return null
        return if (nearest.second <= INDOOR_TOLERANCE_METERS) nearest.first else null
    }

    /** Ən yaxın binanı və ona olan məsafəni (metr) qaytarır. */
    fun findNearestBuilding(lat: Double, lng: Double): Pair<Building, Double>? {
        var best: Building? = null
        var bestDist = Double.MAX_VALUE
        for (b in buildings) {
            val d = b.distanceMetersTo(lat, lng)
            if (d < bestDist) {
                bestDist = d
                best = b
            }
        }
        return best?.let { it to bestDist }
    }

    /** İstifadəçinin kampus ərazisində olub-olmadığını yoxlayır. */
    fun isInsideCampus(lat: Double, lng: Double): Boolean {
        if (lat in CAMPUS_SOUTH_LAT..CAMPUS_NORTH_LAT &&
            lng in CAMPUS_WEST_LNG..CAMPUS_EAST_LNG
        ) {
            return true
        }
        val nearest = findNearestBuilding(lat, lng)
        return nearest != null && nearest.second <= 40.0
    }

    /**
     * GPS (lat, lng) koordinatını Blender 3D dünyasının (X, Y) koordinatlarına çevirir.
     * +X = Şərq (Hüseyn Cavid pr.), +Y = Şimal.
     */
    fun gpsToWorld3D(lat: Double, lng: Double): Pair<Float, Float> {
        val dLat = lat - REF_LAT
        val dLng = lng - REF_LNG
        val x = (209.364882 * dLat + 1494.054045 * dLng - 0.873351).toFloat()
        val y = (2020.902423 * dLat - 189.888008 * dLng + 0.364130).toFloat()
        return x to y
    }
}
