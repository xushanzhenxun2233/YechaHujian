package com.medivault.app.notification

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.medivault.app.data.db.MediVaultDatabase
import com.medivault.app.data.db.MedicationCheckInEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 定时服药闹钟到达时的接收器：弹出通知/全屏提醒弹窗，并预约次日同一时间闹钟。
 */
class MedicationReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val medId = intent.getLongExtra(MedicationNotificationHelper.EXTRA_MED_ID, -1L)
        val scheduleTime = intent.getStringExtra(MedicationNotificationHelper.EXTRA_SCHEDULE_TIME) ?: "现在"
        val slotIndex = intent.getIntExtra("extra_slot_index", 0)
        if (medId <= 0L) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = MediVaultDatabase.getInstance(context)
                val med = db.medicationDao().getByIdSync(medId)
                if (med != null && med.isActive && med.reminderEnabled) {
                    MedicationNotificationHelper.showDoseReminderNotification(context, med, scheduleTime)
                    MedicationNotificationHelper.updateLiveMedicationActivity(context)
                    // 自动预约明天的同一时间点
                    MedicationAlarmScheduler.scheduleSingleSlot(context, med.id, slotIndex, scheduleTime)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

/**
 * 通知栏或实时进度卡片上的「立即打卡」按钮接收器：后台直接记录一次服药打卡。
 */
class MedicationCheckInActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val medId = intent.getLongExtra(MedicationNotificationHelper.EXTRA_MED_ID, -1L)
        val medName = intent.getStringExtra(MedicationNotificationHelper.EXTRA_MED_NAME) ?: "药品"
        val notificationId = intent.getIntExtra(MedicationNotificationHelper.EXTRA_NOTIFICATION_ID, -1)
        if (medId <= 0L) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = MediVaultDatabase.getInstance(context)
                val med = db.medicationDao().getByIdSync(medId)
                val todayKey = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

                var toastMessage = "「$medName」今日剂量已全部完成"
                if (med != null) {
                    val existing = db.medicationCheckInDao().getForMedicationOnDate(med.id, todayKey)
                    val taken = existing.map { it.doseIndex }.toSet()
                    val nextDose = (1..med.timesPerDay).firstOrNull { it !in taken }
                    if (nextDose != null) {
                        db.medicationCheckInDao().insert(
                            MedicationCheckInEntity(
                                medicationId = med.id,
                                dateKey = todayKey,
                                doseIndex = nextDose
                            )
                        )
                        toastMessage = "已打卡：${med.name}（今日第 $nextDose/${med.timesPerDay} 次）"
                    }
                }

                if (notificationId > 0) {
                    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.cancel(notificationId)
                }
                MedicationNotificationHelper.updateLiveMedicationActivity(context)

                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context.applicationContext, toastMessage, Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

/**
 * 手机重启或应用更新后自动恢复所有药品定时提醒与实时进度通知。
 */
class BootRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = MediVaultDatabase.getInstance(context)
                val allMeds = db.medicationDao().getAllSync()
                MedicationAlarmScheduler.rescheduleAll(context, allMeds)
                MedicationNotificationHelper.updateLiveMedicationActivity(context)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
