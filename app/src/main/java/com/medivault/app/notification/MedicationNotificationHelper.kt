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

        // 列出所有尚未打卡完的在服药品
        val pendingMeds = activeMeds.filter { med ->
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

        // 点击实时活动卡片直接展开「今日全部药品快捷打卡选项卡」
        val quickPanelIntent = Intent(context, QuickCheckInPopupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val quickPanelPending = PendingIntent.getActivity(
            context,
            LIVE_NOTIFICATION_ID,
            quickPanelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (completed >= totalTarget) {
            "今日服药已全部完成 ($completed/$totalTarget)"
        } else {
            "今日服药进度 $completed/$totalTarget 次（共 ${activeMeds.size} 种药）"
        }

        val contentText = when {
            completed >= totalTarget -> "夜叉护笺 · 今日全部 ${activeMeds.size} 种药品均已按时打卡"
            pendingMeds.size > 1 -> {
                val names = pendingMeds.take(3).joinToString("、") { it.name }
                val suffix = if (pendingMeds.size > 3) " 等${pendingMeds.size}种" else ""
                "待服：$names$suffix（点击或下拉展开全部）"
            }
            nextReminderHint != null -> "下次提醒：$nextReminderHint（点击展开打卡卡）"
            pendingMeds.isNotEmpty() -> "待服：${pendingMeds.first().name}（${pendingMeds.first().dosageText}）"
            else -> "点击展开今日服药打卡选项卡"
        }

        // 使用 InboxStyle 在通知栏下拉展开时逐行显示全部在服药品及各自进度
        val inboxStyle = Notification.InboxStyle()
            .setBigContentTitle("今日服药清单 · $completed/$totalTarget 次")
            .setSummaryText("点击展开选项卡可为任意药品打卡")

        activeMeds.forEach { med ->
            val taken = todayCheckIns.count { it.medicationId == med.id }
            val icon = when {
                taken >= med.timesPerDay -> "✓"
                taken > 0 -> "●"
                else -> "○"
            }
            val nextTime = if (med.reminderEnabled) {
                med.parsedReminderTimes()
                    .mapNotNull { t -> runCatching { LocalTime.parse(t) to t }.getOrNull() }
                    .firstOrNull { (lt, _) -> !lt.isBefore(now) }
                    ?.second
            } else null
            val timePart = if (nextTime != null && taken < med.timesPerDay) " · 下次$nextTime" else ""
            inboxStyle.addLine("$icon ${med.name}（$taken/${med.timesPerDay}次 · ${med.dosageText}$timePart）")
        }

        val builder = Notification.Builder(context, CHANNEL_LIVE_ACTIVITY)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSubText("$completed/$totalTarget")
            .setStyle(inboxStyle)
            .setOngoing(completed < totalTarget)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setProgress(totalTarget.coerceAtLeast(1), completed, false)
            .setContentIntent(quickPanelPending)

        // 通知栏展开后最多放 3 个按钮：
        // - 待服药品 <= 2 种：每种一个直接打卡按钮 + 「展开全部」选项卡按钮
        // - 待服药品 >= 3 种：前 2 种直接打卡按钮 + 「展开全部(N种)」选项卡按钮
        val directActionMeds = pendingMeds.take(2)
        directActionMeds.forEachIndexed { idx, med ->
            val quickCheckInIntent = Intent(context, MedicationCheckInActionReceiver::class.java).apply {
                putExtra(EXTRA_MED_ID, med.id)
                putExtra(EXTRA_MED_NAME, med.name)
                putExtra(EXTRA_NOTIFICATION_ID, -1)
            }
            val quickPending = PendingIntent.getBroadcast(
                context,
                LIVE_NOTIFICATION_ID + 10 + idx,
                quickCheckInIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val shortName = if (med.name.length > 5) med.name.take(5) + "…" else med.name
            builder.addAction(
                Notification.Action.Builder(null, "打卡:$shortName", quickPending).build()
            )
        }

        // 始终提供「展开选项卡」按钮，一键弹出全部药品打卡面板
        val expandLabel = if (pendingMeds.size > 2) "展开全部(${pendingMeds.size}种)" else "展开选项卡"
        builder.addAction(
            Notification.Action.Builder(null, expandLabel, quickPanelPending).build()
        )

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
