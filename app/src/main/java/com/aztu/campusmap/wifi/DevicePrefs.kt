package com.aztu.campusmap.wifi

import android.content.Context
import android.os.Build
import java.util.UUID

/**
 * Cihazın öz identifikatorunu, öz adını və digər cihazlara verilən
 * xüsusi adları (ləqəbləri) lokal yaddaşda saxlayır.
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

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_MY_NAME = "my_name"
        private const val KEY_ALIAS_PREFIX = "alias_"
        private const val KEY_RADAR_ENABLED = "radar_enabled"
    }
}
