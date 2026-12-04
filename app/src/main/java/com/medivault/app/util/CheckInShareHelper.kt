package com.medivault.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.medivault.app.MainActivity
import com.medivault.app.data.db.MedicationCheckInEntity
import com.medivault.app.data.db.MedicationEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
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

@Serializable
data class QrMedItem(
    val n: String,                       // 药品名称
    val d: String,                       // 每次剂量
    val t: Int,                          // 每日次数
    val p: Double = 0.0,                 // 单价
    val q: Int = 1,                      // 数量
    val h: String = "",                  // 服药提示
    val a: Boolean = true,               // 是否在服
    val c: Map<String, Int> = emptyMap(), // 最近打卡 dateKey -> 当日打卡次数
    val img: String? = null              // 压缩后的药品 WebP 缩略图 Base64
)

@Serializable
data class QrCheckInPayload(
    val v: Int = 1,
    val dt: String,
    val m: List<QrMedItem>
)

object CheckInShareHelper {

    private const val QR_PREFIX = "YCHJ1:"
    private val qrJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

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
     * 将药品照片中心裁剪并极限压缩为极小 WebP 缩略图（Base64），用于直接内嵌到打卡二维码中跨手机传输。
     */
    private fun encodeMedicationThumbnailForQr(
        imageFile: File,
        targetSizePx: Int,
        maxBytes: Int
    ): String? {
        if (!imageFile.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
            val minDim = minOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (minDim / (sample * 2) >= targetSizePx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeFile(imageFile.absolutePath, opts) ?: return null

            // 中心裁剪正方形
            val cropSize = minOf(decoded.width, decoded.height)
            val startX = (decoded.width - cropSize) / 2
            val startY = (decoded.height - cropSize) / 2
            val square = Bitmap.createBitmap(decoded, startX, startY, cropSize, cropSize)
            if (square != decoded) decoded.recycle()

            val scaled = Bitmap.createScaledBitmap(square, targetSizePx, targetSizePx, true)
            if (scaled != square) square.recycle()

            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }

            var bestBytes: ByteArray? = null
            for (quality in listOf(45, 32, 22, 14, 8)) {
                val out = ByteArrayOutputStream()
                scaled.compress(format, quality, out)
                val bytes = out.toByteArray()
                bestBytes = bytes
                if (bytes.size <= maxBytes) break
            }
            scaled.recycle()

            val finalBytes = bestBytes ?: return null
            if (finalBytes.size > maxBytes * 2) return null
            Base64.encodeToString(finalBytes, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 生成结构化可导入的夜叉护笺打卡二维码内容（自动按药品数量自适应压缩并内嵌药品照片缩略图）。
     */
    fun buildCompactQrText(
        medications: List<MedicationEntity>,
        allCheckIns: List<MedicationCheckInEntity>,
        imageStorage: ImageStorageHelper? = null
    ): String {
        val todayKey = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val grouped = allCheckIns.groupBy { it.medicationId }
        val selectedMeds = medications.take(8)

        // 根据带图药品数量动态分配每张图的像素与字节预算，确保单张二维码清晰好扫
        val photoMedCount = if (imageStorage != null) {
            selectedMeds.count { med ->
                val f = med.imageFileName?.let { imageStorage.getMedicationImageFile(it) }
                f != null && f.exists()
            }
        } else 0

        val (thumbPx, maxBytesPerImg) = when {
            photoMedCount <= 1 -> 96 to 1100
            photoMedCount == 2 -> 72 to 600
            photoMedCount <= 4 -> 56 to 340
            else -> 44 to 210
        }

        val items = selectedMeds.map { med ->
            val byDate = grouped[med.id].orEmpty()
                .groupingBy { it.dateKey }
                .eachCount()
                .toList()
                .sortedByDescending { it.first }
                .take(10)
                .toMap()

            val encodedImg = if (imageStorage != null && !med.imageFileName.isNullOrBlank()) {
                val file = imageStorage.getMedicationImageFile(med.imageFileName)
                encodeMedicationThumbnailForQr(file, thumbPx, maxBytesPerImg)
            } else null

            QrMedItem(
                n = med.name,
                d = med.dosageText,
                t = med.timesPerDay,
                p = med.unitPrice,
                q = med.quantity,
                h = med.scheduleHint,
                a = med.isActive,
                c = byDate,
                img = encodedImg
            )
        }
        val payload = QrCheckInPayload(v = 1, dt = todayKey, m = items)
        val encoded = QR_PREFIX + qrJson.encodeToString(payload)
        // 如果极端情况下超过 QR 容量上限，自动降级为不带图以防编码崩溃
        if (encoded.toByteArray(Charsets.UTF_8).size > 2600) {
            val fallbackPayload = payload.copy(m = items.map { it.copy(img = null) })
            return QR_PREFIX + qrJson.encodeToString(fallbackPayload)
        }
        return encoded
    }

    /**
     * 解析夜叉护笺结构化打卡二维码；若为其他普通二维码则返回 null。
     */
    fun parseQrPayload(raw: String): QrCheckInPayload? {
        if (!raw.startsWith(QR_PREFIX)) return null
        return runCatching {
            qrJson.decodeFromString<QrCheckInPayload>(raw.removePrefix(QR_PREFIX))
        }.getOrNull()
    }

    /**
     * 将解析出的结构化打卡码格式化为易读展示文本。
     */
    fun formatQrPayloadForDisplay(payload: QrCheckInPayload): String {
        return buildString {
            appendLine("夜叉护笺 · 共享服药打卡记录（${payload.dt}）")
            appendLine("共 ${payload.m.size} 种药品：")
            appendLine()
            payload.m.forEachIndexed { idx, item ->
                val days = item.c.keys.size
                val totalDoses = item.c.values.sum()
                val status = if (item.a) "在服" else "已停药"
                val imgTag = if (!item.img.isNullOrBlank()) " · 含药盒照片" else ""
                appendLine("${idx + 1}. ${item.n}（$status$imgTag）")
                appendLine("   剂量：${item.d} · 每日 ${item.t} 次")
                appendLine("   记录：已服 ${days} 天 · 累计 ${totalDoses} 次")
                if (item.c.isNotEmpty()) {
                    val recent = item.c.entries
                        .sortedByDescending { it.key }
                        .take(7)
                        .joinToString("，") { (k, v) -> "${k.takeLast(5)}(${v}次)" }
                    appendLine("   近期：$recent")
                }
            }
        }.trim()
    }

    /**
     * 使用 ZXing 生成高清二维码 Bitmap（内容较长时自动使用低纠错等级 L 以保持大码点清晰易扫）。
     */
    fun generateQrBitmap(content: String, sizePx: Int = 720): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2,
            EncodeHintType.ERROR_CORRECTION to if (content.length > 700) ErrorCorrectionLevel.L else ErrorCorrectionLevel.M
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
        MainActivity.suppressNextLockOnce()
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
        MainActivity.suppressNextLockOnce()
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

    /**
     * 从相册图片 URI 离线解码二维码内容（用于识别微信保存下来的夜叉护笺打卡码）。
     */
    fun decodeQrFromUri(context: Context, uri: Uri): Result<String> {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight).coerceAtLeast(1)
            var sampleSize = 1
            while (maxDim / sampleSize > 1200) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return Result.failure(IllegalArgumentException("无法读取图片"))

            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            bitmap.recycle()

            val source = RGBLuminanceSource(width, height, pixels)
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.CHARACTER_SET to "UTF-8",
                DecodeHintType.TRY_HARDER to true
            )
            val result = MultiFormatReader().decode(binaryBitmap, hints)
            Result.success(result.text)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("未在图片中识别到有效二维码，请确保二维码清晰完整"))
        }
    }
}
