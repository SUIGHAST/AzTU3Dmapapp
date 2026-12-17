package com.aztu.campusmap.schedule

import android.content.Context
import com.aztu.campusmap.model.LessonSlot
import java.util.Calendar

/**
 * Dərs saatlarını, fənn/korpus məlumatlarını və bildiriş seçimlərini saxlayır.
 */
class SchedulePrefs(context: Context) {

    private val prefs = context.getSharedPreferences("aztu_schedule_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_MASTER_ENABLED = "master_enabled"
        private const val KEY_SLOT_ENABLED = "slot_enabled_"
        private const val KEY_SLOT_SUBJECT = "slot_subject_"
        private const val KEY_SLOT_BUILDING = "slot_building_"

        val DEFAULT_TIMES = listOf(
            9 to 0,
            10 to 30,
            12 to 0,
            13 to 35,
            15 to 5,
            16 to 35
        )
    }

    fun isMasterEnabled(): Boolean = prefs.getBoolean(KEY_MASTER_ENABLED, true)

    fun setMasterEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun getSlots(): List<LessonSlot> {
        return DEFAULT_TIMES.mapIndexed { idx, (h, m) ->
            val enabled = prefs.getBoolean("$KEY_SLOT_ENABLED$idx", true)
            val subject = prefs.getString("$KEY_SLOT_SUBJECT$idx", "") ?: ""
            val bid = prefs.getInt("$KEY_SLOT_BUILDING$idx", -1)
            LessonSlot(
                id = idx,
                hour = h,
                minute = m,
                enabled = enabled,
                subject = subject,
                buildingId = if (bid in 1..7) bid else null
            )
        }
    }

    fun getSlot(id: Int): LessonSlot? = getSlots().firstOrNull { it.id == id }

    fun setSlotEnabled(id: Int, enabled: Boolean) {
        prefs.edit().putBoolean("$KEY_SLOT_ENABLED$id", enabled).apply()
    }

    fun updateSlotDetails(id: Int, subject: String, buildingId: Int?) {
        prefs.edit()
            .putString("$KEY_SLOT_SUBJECT$id", subject.trim().take(32))
            .putInt("$KEY_SLOT_BUILDING$id", buildingId ?: -1)
            .apply()
    }

    /** Növbəti aktiv dərsin bildiriş vaxtını qaytarır. */
    fun getNextNotification(): Pair<LessonSlot, Calendar>? {
        if (!isMasterEnabled()) return null
        val now = Calendar.getInstance()
        var bestSlot: LessonSlot? = null
        var bestCal: Calendar? = null

        for (slot in getSlots()) {
            if (!slot.enabled) continue
            val cal = nextOccurrenceFor(slot, now)
            if (bestCal == null || cal.before(bestCal)) {
                bestCal = cal
                bestSlot = slot
            }
        }
        return if (bestSlot != null && bestCal != null) bestSlot to bestCal else null
    }

    fun nextOccurrenceFor(slot: LessonSlot, from: Calendar = Calendar.getInstance()): Calendar {
        return (from.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, slot.notifyHour)
            set(Calendar.MINUTE, slot.notifyMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(from)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
            // Dərslər yalnız həftənin 5 günü olur (Bazar ertəsi – Cümə)
            while (get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY ||
                get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY
            ) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
    }
}
