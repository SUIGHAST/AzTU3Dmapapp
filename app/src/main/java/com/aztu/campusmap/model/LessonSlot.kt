package com.aztu.campusmap.model

/**
 * AZTU dərs cədvəli saatı modeli.
 * Bildiriş dərsin başlamasına 3 dəqiqə qalmış göndərilir.
 */
data class LessonSlot(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
    val subject: String,
    val buildingId: Int?
) {
    val startTimeText: String
        get() = String.format("%02d:%02d", hour, minute)

    val notifyTotalMinutes: Int
        get() = (hour * 60 + minute - 3).coerceAtLeast(0)

    val notifyHour: Int
        get() = notifyTotalMinutes / 60

    val notifyMinute: Int
        get() = notifyTotalMinutes % 60

    val notifyTimeText: String
        get() = String.format("%02d:%02d", notifyHour, notifyMinute)
}
