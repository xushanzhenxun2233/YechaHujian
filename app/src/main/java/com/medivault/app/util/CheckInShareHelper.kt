package com.medivault.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.medivault.app.data.db.MedicationCheckInEntity
import com.medivault.app.data.db.MedicationEntity
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

data class MedicationStatsSummary(
    val medication: MedicationEntity,
    val daysTaken: Int,
    val totalDoses: Int,
    val lastDateKey: String?
)

object CheckInShareHelper {

    fun computePerMedicationStats(
        medications: List<MedicationEntity>,
        allCheckIns: List<MedicationCheckInEntity>
    ): Map<Long, MedicationStatsSummary> {
        val grouped = allCheckIns.groupBy { it.medicationId }
        return medications.associate { med ->
            val records = grouped[med.id].orEmpty()
            val distinctDates = records.map { it.dateKey }.distinct().sorted()
            med.id to MedicationStatsSummary(
                medication = med,
                daysTaken = distinctDates.size,
                totalDoses = records.size,
                lastDateKey = distinctDates.lastOrNull()
            )
        }
    }

    /**
     * 生成适合微信直接发送或复制到剪贴板的服药打卡文字报告。
     */
    fun buildTextReport(
        medications: List<MedicationEntity>,
        allCheckIns: List<MedicationCheckInEntity>
    ): String {
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val statsMap = computePerMedicationStats(medications, allCheckIns)
        val today = LocalDate.now()
        val recent7Keys = (6 downTo 0).map { today.minusDays(it.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE) }

        return buildString {
            appendLine("【夜叉护笺 · 服药打卡报告】")
            appendLine("生成时间：$nowStr")
            appendLine("——————————————")
            if (medications.isEmpty()) {
                appendLine("暂无药品与打卡记录")
            } else {
                medications.forEachIndexed { idx, med ->
                    val st = statsMap[med.id]
                    val days = st?.daysTaken ?: 0
                    val total = st?.totalDoses ?: 0
                    val statusTag = if (med.isActive) "在服" else "已停药"
                    appendLine("${idx + 1}. ${med.name}（$statusTag）")
                    appendLine("   剂量：${med.dosageText} · 每日${med.timesPerDay}次")
                    appendLine("   统计：已服 ${days} 天，累计打卡 ${total} 次")
                    val medRecords = allCheckIns.filter { it.medicationId == med.id }
                    val byDate = medRecords.groupingBy { it.dateKey }.eachCount()
                    val recentLine = recent7Keys.joinToString(" ") { key ->
                        val shortDay = key.substring(5) // MM-dd
                        val cnt = byDate[key] ?: 0
                        if (cnt > 0) "$shortDay(${cnt}次)" else "$shortDay(-)"
                    }
                    appendLine("   近7天：$recentLine")
                }
            }
            appendLine("——————————————")
            append("由「夜叉护笺」本地生成")
        }
    }

    /**
     * 生成适合放进二维码的精简可读打卡摘要（微信/相机扫码即可直接阅读）。
     */
    fun buildCompactQrText(
        medications: List<MedicationEntity>,
        allCheckIns: List<MedicationCheckInEntity>
    ): String {
        val statsMap = computePerMedicationStats(medications, allCheckIns)
        val todayKey = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        return buildString {
            appendLine("夜叉护笺·服药打卡($todayKey)")
            medications.take(8).forEach { med ->
                val st = statsMap[med.id]
                val todayCnt = allCheckIns.count { it.medicationId == med.id && it.dateKey == todayKey }
                appendLine("• ${med.name}: 已吃${st?.daysTaken ?: 0}天/共${st?.totalDoses ?: 0}次 (今日$todayCnt/${med.timesPerDay})")
            }
            if (medications.size > 8) {
                appendLine("…共${medications.size}种药品")
            }
        }.trim()
    }

    /**
     * 使用 ZXing 生成高清二维码 Bitmap。
     */
    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2
        )
        val bitMatrix = QRCodeWriter().encode(
            content.ifBlank { "夜叉护笺 · 暂无打卡记录" },
            BarcodeFormat.QR_CODE,
            sizePx,
            sizePx,
            hints
        )
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (bitMatrix[x, y]) Color.parseColor("#0F172A") else Color.WHITE)
            }
        }
        return bitmap
    }

    /**
     * 绘制高清「服药打卡记录长图海报」，可直接微信发送给医生或家人查看。
     */
    fun generateReportCardBitmap(
        medications: List<MedicationEntity>,
        allCheckIns: List<MedicationCheckInEntity>
    ): Bitmap {
        val width = 1080
        val padding = 56f
        val statsMap = computePerMedicationStats(medications, allCheckIns)
        val today = LocalDate.now()
        val recent7Dates = (6 downTo 0).map { today.minusDays(it.toLong()) }
        val cardHeight = 250f
        val headerHeight = 260f
        val footerHeight = 120f
        val totalHeight = (headerHeight + (medications.size.coerceAtLeast(1) * (cardHeight + 28f)) + footerHeight).toInt()

        val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.parseColor("#F4F7F6"))

        // 顶部青色渐变感标题区
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F766E") }
        canvas.drawRect(0f, 0f, width.toFloat(), headerHeight, headerPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CCFBF1")
            textSize = 30f
        }
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val totalDays = allCheckIns.map { it.dateKey }.distinct().size
        canvas.drawText("夜叉护笺 · 服药打卡记录单", padding, 108f, titlePaint)
        canvas.drawText("生成时间：$nowStr", padding, 162f, subTitlePaint)
        canvas.drawText(
            "药品总数：${medications.size} 种   ·   累计打卡天数：${totalDays} 天   ·   总次数：${allCheckIns.size} 次",
            padding,
            214f,
            subTitlePaint
        )

        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D5E3E0")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        val medNamePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val medMetaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 27f
        }
        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CCFBF1") }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F766E")
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val dotDonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F766E") }
        val dotPartialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#14B8A6") }
        val dotEmptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
        val dayLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 22f
            textAlign = Paint.Align.CENTER
        }
        val dayCountPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        var topY = headerHeight + 30f
        if (medications.isEmpty()) {
            val rect = RectF(padding, topY, width - padding, topY + 180f)
            canvas.drawRoundRect(rect, 24f, 24f, cardBgPaint)
            canvas.drawText("暂无药品与打卡记录", padding + 36f, topY + 100f, medMetaPaint)
        } else {
            medications.forEach { med ->
                val st = statsMap[med.id]
                val days = st?.daysTaken ?: 0
                val total = st?.totalDoses ?: 0
                val rect = RectF(padding, topY, width - padding, topY + cardHeight)
                canvas.drawRoundRect(rect, 24f, 24f, cardBgPaint)
                canvas.drawRoundRect(rect, 24f, 24f, cardBorderPaint)

                val statusStr = if (med.isActive) "在服" else "已停药"
                canvas.drawText("${med.name}（$statusStr）", padding + 32f, topY + 56f, medNamePaint)

                // 右上角「已吃 X 天」高亮徽章
                val badgeText = "已吃 ${days} 天 · 共 ${total} 次"
                val badgeW = badgeTextPaint.measureText(badgeText) + 36f
                val badgeRect = RectF(width - padding - 32f - badgeW, topY + 20f, width - padding - 32f, topY + 68f)
                canvas.drawRoundRect(badgeRect, 14f, 14f, badgeBgPaint)
                canvas.drawText(badgeText, badgeRect.left + 18f, topY + 54f, badgeTextPaint)

                canvas.drawText(
                    "剂量：${med.dosageText}  ·  每日 ${med.timesPerDay} 次（${med.scheduleHint}）",
                    padding + 32f,
                    topY + 104f,
                    medMetaPaint
                )

                // 近7天可视化打卡圆点条
                val medByDate = allCheckIns
                    .filter { it.medicationId == med.id }
                    .groupingBy { it.dateKey }
                    .eachCount()
                val slotStartX = padding + 78f
                val slotStep = (width - 2 * padding - 156f) / 6f
                val circleY = topY + 168f

                recent7Dates.forEachIndexed { i, date ->
                    val key = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                    val cnt = medByDate[key] ?: 0
                    val cx = slotStartX + i * slotStep
                    val paint = when {
                        cnt >= med.timesPerDay && cnt > 0 -> dotDonePaint
                        cnt > 0 -> dotPartialPaint
                        else -> dotEmptyPaint
                    }
                    canvas.drawCircle(cx, circleY, 22f, paint)
                    if (cnt > 0) {
                        canvas.drawText("$cnt", cx, circleY + 8f, dayCountPaint)
                    }
                    val label = if (date == today) "今天" else "${date.monthValue}/${date.dayOfMonth}"
                    canvas.drawText(label, cx, circleY + 50f, dayLabelPaint)
                }

                topY += cardHeight + 28f
            }
        }

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 26f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("由「夜叉护笺」本地隐私记录生成 · 扫码或微信直接查看", width / 2f, totalHeight - 44f, footerPaint)

        return bitmap
    }

    /**
     * 将 Bitmap 保存至 cache/share/ 目录，返回 File 以便 FileProvider 分享或存入相册。
     */
    fun saveBitmapToShareCache(context: Context, bitmap: Bitmap, prefix: String): File {
        val dir = File(context.cacheDir, "share").apply { if (!exists()) mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "${prefix}_$stamp.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        return file
    }

    /**
     * 调用系统分享面板直接分享图片（支持直接选微信好友/群发送）。
     */
    fun shareBitmap(context: Context, bitmap: Bitmap, prefix: String, chooserTitle: String = "发送给微信好友或保存") {
        val file = saveBitmapToShareCache(context, bitmap, prefix)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("服药打卡记录", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    /**
     * 调用系统分享面板直接分享纯文字打卡报告（可直接发微信）。
     */
    fun shareTextReport(context: Context, reportText: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "夜叉护笺 · 服药打卡记录")
            putExtra(Intent.EXTRA_TEXT, reportText)
        }
        val chooser = Intent.createChooser(intent, "分享服药打卡文字报告").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun copyTextToClipboard(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("服药打卡记录", text))
    }
}
