package com.aztu.campusmap.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar

/**
 * Planlaşdırılmış dərs bildirişlərini və telefon yenidən başladıqda
 * cədvəli bərpa edən BroadcastReceiver.
 */
class LessonAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return

        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            LessonAlarmScheduler.scheduleAll(context)
            return
        }

        if (action == LessonAlarmScheduler.ACTION_LESSON_ALARM) {
            val prefs = SchedulePrefs(context)
            val slotId = intent.getIntExtra(LessonAlarmScheduler.EXTRA_SLOT_ID, -1)
            val slot = prefs.getSlot(slotId)

            val day = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
            val isWeekday = day != Calendar.SATURDAY && day != Calendar.SUNDAY

            if (prefs.isMasterEnabled() && slot != null && slot.enabled && isWeekday) {
                LessonAlarmScheduler.showLessonNotification(context, slot, isTest = false)
            }

            // Növbəti iş günü üçün yenidən planlaşdır
            LessonAlarmScheduler.scheduleAll(context)
        }
    }
}
