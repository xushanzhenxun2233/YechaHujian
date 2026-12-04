package com.medivault.app.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.medivault.app.MainActivity
import com.medivault.app.R
import com.medivault.app.data.db.MediVaultDatabase
import com.medivault.app.data.db.MedicationEntity
import com.medivault.app.util.AppPreferences
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object MedicationNotificationHelper {

    const val CHANNEL_REMINDER = "medication_reminder_channel"
    const val CHANNEL_LIVE_ACTIVITY = "medication_live_activity_channel"
    const val LIVE_NOTIFICATION_ID = 90001

    const val EXTRA_MED_ID = "extra_med_id"
    const val EXTRA_MED_NAME = "extra_med_name"
    const val EXTRA_MED_DOSAGE = "extra_med_dosage"
    const val EXTRA_SCHEDULE_TIME = "extra_schedule_time"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val reminderChannel = NotificationChannel(
            CHANNEL_REMINDER,
            "到点服药提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "到达设定服药时间时弹出提醒，可直接一键打卡"
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val liveChannel = NotificationChannel(
            CHANNEL_LIVE_ACTIVITY,
            "今日服药实时进度（实时活动）",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "在通知栏与锁屏常驻显示今日服药打卡进度（支持 Android 实时活动/实况胶囊）"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        manager.createNotificationChannel(reminderChannel)
        manager.createNotificationChannel(liveChannel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * 发送到点吃药高优先级通知（支持锁屏/横幅弹窗 + 通知栏一键打卡按钮）。
     */
    fun showDoseReminderNotification(
        context: Context,
        medication: MedicationEntity,
        scheduleTime: String
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val notificationId = 20000 + (medication.id.toInt() * 10) + scheduleTime.hashCode().and(0x7)

        val popupIntent = Intent(context, ReminderPopupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_MED_ID, medication.id)
            putExtra(EXTRA_MED_NAME, medication.name)
            putExtra(EXTRA_MED_DOSAGE, medication.dosageText)
            putExtra(EXTRA_SCHEDULE_TIME, scheduleTime)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val popupPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            popupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val checkInIntent = Intent(context, MedicationCheckInActionReceiver::class.java).apply {
            putExtra(EXTRA_MED_ID, medication.id)
            putExtra(EXTRA_MED_NAME, medication.name)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val checkInPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 1000,
            checkInIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("该吃药啦：${medication.name}")
            .setContentText("计划时间 $scheduleTime · 剂量：${medication.dosageText}")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "计划时间 $scheduleTime · 每次 ${medication.dosageText}" +
                        if (medication.scheduleHint.isNotBlank()) "（${medication.scheduleHint}）" else ""
                )
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(popupPendingIntent)
            .setFullScreenIntent(popupPendingIntent, true)
            .addAction(
                android.R.drawable.ic_input_add,
                "立即打卡 (+1次)",
                checkInPendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_view,
                "弹窗提醒",
                popupPendingIntent
            )
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    /**
     * 更新「安卓实时活动 / 锁屏常驻进度通知」，实时展示今日服药进度与下一次待服药品，
     * 并在支持的 Android 16+ 系统上自动申请 Promoted Ongoing (Live Updates) 胶囊展示。
     */
    suspend fun updateLiveMedicationActivity(context: Context) {
        val prefs = AppPreferences(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (!prefs.liveActivityEnabled.value || !hasNotificationPermission(context)) {
            manager.cancel(LIVE_NOTIFICATION_ID)
            return
        }

        val db = MediVaultDatabase.getInstance(context)
        val activeMeds = db.medicationDao().getAllSync().filter { it.isActive }
        if (activeMeds.isEmpty()) {
            manager.cancel(LIVE_NOTIFICATION_ID)
            return
        }

        ensureChannels(context)

        val todayKey = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val todayCheckIns = db.medicationCheckInDao().getAllSync().filter { it.dateKey == todayKey }
        val activeIds = activeMeds.map { it.id }.toSet()
        val totalTarget = activeMeds.sumOf { it.timesPerDay }
        val completed = todayCheckIns.count { it.medicationId in activeIds }.coerceAtMost(totalTarget)

        // 找出当前尚未打卡完的下一个药品，供实时通知栏一键打卡
        val nextPendingMed = activeMeds.firstOrNull { med ->
            val taken = todayCheckIns.count { it.medicationId == med.id }
            taken < med.timesPerDay
        }

        val now = LocalTime.now()
        val nextReminderHint = activeMeds
            .filter { it.reminderEnabled }
            .flatMap { med -> med.parsedReminderTimes().map { t -> med.name to t } }
            .mapNotNull { (name, t) ->
                runCatching { LocalTime.parse(t) to "$name $t" }.getOrNull()
            }
            .filter { (time, _) -> !time.isBefore(now) }
            .minByOrNull { it.first }
            ?.second

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            LIVE_NOTIFICATION_ID,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (completed >= totalTarget) {
            "今日服药已全部完成 ($completed/$totalTarget)"
        } else {
            "今日服药进度 $completed/$totalTarget 次"
        }

        val contentText = when {
            completed >= totalTarget -> "夜叉护笺 · 今日所有在服药品均已按时打卡"
            nextReminderHint != null -> "下次提醒：$nextReminderHint"
            nextPendingMed != null -> "待服：${nextPendingMed.name}（${nextPendingMed.dosageText}）"
            else -> "点击进入夜叉护笺查看服药清单"
        }

        val builder = Notification.Builder(context, CHANNEL_LIVE_ACTIVITY)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSubText("$completed/$totalTarget")
            .setOngoing(completed < totalTarget)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setProgress(totalTarget.coerceAtLeast(1), completed, false)
            .setContentIntent(openPending)

        if (nextPendingMed != null) {
            val quickCheckInIntent = Intent(context, MedicationCheckInActionReceiver::class.java).apply {
                putExtra(EXTRA_MED_ID, nextPendingMed.id)
                putExtra(EXTRA_MED_NAME, nextPendingMed.name)
                putExtra(EXTRA_NOTIFICATION_ID, -1)
            }
            val quickPending = PendingIntent.getBroadcast(
                context,
                LIVE_NOTIFICATION_ID + 1,
                quickCheckInIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val action = Notification.Action.Builder(
                null,
                "打卡：${nextPendingMed.name}",
                quickPending
            ).build()
            builder.addAction(action)
        }

        // 在 Android 16 (API 36+) 上通过反射启用官方 Live Updates (Promoted Ongoing) 实时胶囊展示
        runCatching {
            val promoteMethod = builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
            promoteMethod.invoke(builder, true)
        }
        runCatching {
            val shortTextMethod = builder.javaClass.getMethod("setShortCriticalText", String::class.java)
            shortTextMethod.invoke(builder, "服药 $completed/$totalTarget")
        }

        runCatching {
            manager.notify(LIVE_NOTIFICATION_ID, builder.build())
        }
    }
}
