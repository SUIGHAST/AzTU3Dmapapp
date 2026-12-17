package com.aztu.campusmap.schedule

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.aztu.campusmap.MainActivity
import com.aztu.campusmap.R
import com.aztu.campusmap.model.LessonSlot
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Həftənin 5 günü (Bazar ertəsi – Cümə) dərs saatlarına 3 dəqiqə qalmış
 * bildirişləri planlaşdırır və göstərir.
 */
object LessonAlarmScheduler {

    const val CHANNEL_ID = "aztu_lesson_channel"
    const val ACTION_LESSON_ALARM = "com.aztu.campusmap.ACTION_LESSON_ALARM"
    const val EXTRA_SLOT_ID = "extra_slot_id"
    const val EXTRA_TARGET_BUILDING_ID = "extra_target_building_id"
    private const val REQ_CODE_BASE = 2000

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Dərs Bildirişləri",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Dərsin başlamasına 3 dəqiqə qalmış xatırlatmalar (B.e – Cümə)"
                enableVibration(true)
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return am.canScheduleExactAlarms()
    }

    fun scheduleAll(context: Context) {
        createNotificationChannel(context)
        val prefs = SchedulePrefs(context)
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // Əvvəlcə bütün köhnə siqnalları təmizlə
        for (slot in prefs.getSlots()) {
            am.cancel(buildAlarmPendingIntent(context, slot.id))
        }

        if (!prefs.isMasterEnabled()) return

        for (slot in prefs.getSlots()) {
            if (!slot.enabled) continue
            scheduleSlot(context, am, prefs, slot)
        }
    }

    fun scheduleSlot(
        context: Context,
        am: AlarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager,
        prefs: SchedulePrefs = SchedulePrefs(context),
        slot: LessonSlot
    ) {
        val nextCal = prefs.nextOccurrenceFor(slot)
        val pi = buildAlarmPendingIntent(context, slot.id)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextCal.timeInMillis, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextCal.timeInMillis, pi)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextCal.timeInMillis, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, nextCal.timeInMillis, pi)
            }
        } catch (_: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextCal.timeInMillis, pi)
            } catch (_: Exception) {}
        }
    }

    fun showLessonNotification(context: Context, slot: LessonSlot, isTest: Boolean = false) {
        createNotificationChannel(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (slot.buildingId != null) {
                putExtra(EXTRA_TARGET_BUILDING_ID, slot.buildingId)
            }
        }
        val contentPi = PendingIntent.getActivity(
            context,
            3000 + slot.id,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prefix = if (isTest) "🔔 Test • " else "⏰ "
        val title = "${prefix}Dərsə 3 dəqiqə qaldı! (${slot.startTimeText})"
        val details = buildString {
            if (slot.subject.isNotBlank()) {
                append(slot.subject)
            } else {
                append("${slot.id + 1}-ci dərs başlayır")
            }
            if (slot.buildingId != null) {
                append(" • Korpus ${slot.buildingId} (Yol göstərmək üçün toxunun)")
            } else {
                append(" • AZTU Xəritəni açın")
            }
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(details)
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(4000 + slot.id, notif)
        } catch (_: SecurityException) {
            // Android 13+ bildiriş icazəsi yoxdursa
        }
    }

    private fun buildAlarmPendingIntent(context: Context, slotId: Int): PendingIntent {
        val intent = Intent(context, LessonAlarmReceiver::class.java).apply {
            action = ACTION_LESSON_ALARM
            putExtra(EXTRA_SLOT_ID, slotId)
        }
        return PendingIntent.getBroadcast(
            context,
            REQ_CODE_BASE + slotId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
