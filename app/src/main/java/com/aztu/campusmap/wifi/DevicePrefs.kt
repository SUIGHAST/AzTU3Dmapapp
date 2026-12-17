package com.aztu.campusmap.wifi

import android.content.Context
import android.os.Build
import com.aztu.campusmap.model.PinnedSpot
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Cihazın öz identifikatorunu, öz adını, xüsusi ləqəbləri, arxa plan rejimini
 * və xəritədə qeyd edilmiş cihaz yerlərini yadda saxlayır.
 */
class DevicePrefs(context: Context) {

    private val prefs = context.getSharedPreferences("aztu_wifi_prefs", Context.MODE_PRIVATE)

    fun getDeviceId(): String {
        var id = prefs.getString(KEY_DEVICE_ID, null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().take(12)
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        }
        return id
    }

    fun getMyName(): String {
        val saved = prefs.getString(KEY_MY_NAME, null)
        if (!saved.isNullOrBlank()) return saved
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        return model.take(22).ifBlank { "AZTU Cihaz" }
    }

    fun setMyName(name: String) {
        val clean = name.trim().take(24)
        if (clean.isNotEmpty()) {
            prefs.edit().putString(KEY_MY_NAME, clean).apply()
        }
    }

    fun getAlias(deviceId: String): String? {
        return prefs.getString("$KEY_ALIAS_PREFIX$deviceId", null)
    }

    fun setAlias(deviceId: String, alias: String?) {
        val clean = alias?.trim()?.take(24)
        if (clean.isNullOrEmpty()) {
            prefs.edit().remove("$KEY_ALIAS_PREFIX$deviceId").apply()
        } else {
            prefs.edit().putString("$KEY_ALIAS_PREFIX$deviceId", clean).apply()
        }
    }

    fun isRadarEnabled(): Boolean = prefs.getBoolean(KEY_RADAR_ENABLED, true)

    fun setRadarEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RADAR_ENABLED, enabled).apply()
    }

    fun isBackgroundEnabled(): Boolean = prefs.getBoolean(KEY_BACKGROUND_ENABLED, false)

    fun setBackgroundEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BACKGROUND_ENABLED, enabled).apply()
    }

    fun getPinnedSpots(): List<PinnedSpot> {
        val raw = prefs.getString(KEY_PINNED_SPOTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<PinnedSpot>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    PinnedSpot(
                        deviceId = o.getString("deviceId"),
                        label = o.getString("label"),
                        lat = o.getDouble("lat"),
                        lng = o.getDouble("lng"),
                        buildingId = if (o.has("buildingId")) o.getInt("buildingId") else null,
                        buildingName = o.optString("buildingName", "").ifBlank { null },
                        message = o.optString("message", "Mən burdayam!"),
                        pinnedAtMs = o.optLong("pinnedAtMs", System.currentTimeMillis())
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun savePinnedSpot(spot: PinnedSpot) {
        val list = getPinnedSpots().filterNot { it.deviceId == spot.deviceId }.toMutableList()
        list.add(0, spot)
        writePinnedSpots(list.take(20))
    }

    fun removePinnedSpot(deviceId: String) {
        val list = getPinnedSpots().filterNot { it.deviceId == deviceId }
        writePinnedSpots(list)
    }

    fun clearPinnedSpots() {
        prefs.edit().remove(KEY_PINNED_SPOTS).apply()
    }

    private fun writePinnedSpots(list: List<PinnedSpot>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject().apply {
                    put("deviceId", s.deviceId)
                    put("label", s.label)
                    put("lat", s.lat)
                    put("lng", s.lng)
                    if (s.buildingId != null) put("buildingId", s.buildingId)
                    if (s.buildingName != null) put("buildingName", s.buildingName)
                    put("message", s.message)
                    put("pinnedAtMs", s.pinnedAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_PINNED_SPOTS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_MY_NAME = "my_name"
        private const val KEY_ALIAS_PREFIX = "alias_"
        private const val KEY_RADAR_ENABLED = "radar_enabled"
        private const val KEY_BACKGROUND_ENABLED = "background_enabled"
        private const val KEY_PINNED_SPOTS = "pinned_spots"
    }
}
