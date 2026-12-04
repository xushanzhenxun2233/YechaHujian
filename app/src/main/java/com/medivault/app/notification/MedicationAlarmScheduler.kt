package com.medivault.app.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.medivault.app.data.db.MedicationEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

object MedicationAlarmScheduler {

    /**
     * 根据每日服药次数生成默认合理的时间点。
     */
    fun defaultTimesForCount(timesPerDay: Int): List<String> = when (timesPerDay) {
        1 -> listOf("08:30")
        2 -> listOf("08:00", "20:00")
        3 -> listOf("08:00", "12:30", "19:00")
        4 -> listOf("08:00", "12:00", "17:00", "21:00")
        5 -> listOf("07:30", "11:00", "14:30", "18:00", "21:30")
        else -> listOf("07:00", "10:00", "13:00", "16:00", "19:00", "22:00").take(timesPerDay.coerceAtLeast(1))
    }

    fun requestCode(medId: Long, slotIndex: Int): Int {
        return ((medId % 10000L).toInt() * 10) + slotIndex
    }

    fun scheduleForMedication(context: Context, medication: MedicationEntity) {
        cancelForMedication(context, medication.id)
        if (!medication.isActive || !medication.reminderEnabled) return

        val times = medication.parsedReminderTimes().ifEmpty {
            defaultTimesForCount(medication.timesPerDay)
        }

        times.forEachIndexed { idx, timeStr ->
            scheduleSingleSlot(context, medication.id, idx, timeStr)
        }
    }

    fun scheduleSingleSlot(context: Context, medId: Long, slotIndex: Int, timeStr: String) {
        val parsedTime = runCatching { LocalTime.parse(timeStr) }.getOrNull() ?: return
        val now = LocalDateTime.now()
        var target = LocalDateTime.of(LocalDate.now(), parsedTime)
        if (!target.isAfter(now.plusSeconds(5))) {
            target = target.plusDays(1)
        }

        val triggerMillis = target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        val intent = Intent(context, MedicationReminderReceiver::class.java).apply {
            putExtra(MedicationNotificationHelper.EXTRA_MED_ID, medId)
            putExtra(MedicationNotificationHelper.EXTRA_SCHEDULE_TIME, timeStr)
            putExtra("extra_slot_index", slotIndex)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode(medId, slotIndex),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        runCatching {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pendingIntent)
            }
        }
    }

    fun cancelForMedication(context: Context, medId: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (slotIndex in 0 until 8) {
            val intent = Intent(context, MedicationReminderReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode(medId, slotIndex),
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pendingIntent != null) {
                alarmManager.cancel(pendingIntent)
                pendingIntent.cancel()
            }
        }
    }

    fun rescheduleAll(context: Context, medications: List<MedicationEntity>) {
        medications.forEach { scheduleForMedication(context, it) }
    }
}
