package com.medivault.app.util

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import com.medivault.app.MainActivity
import com.medivault.app.data.db.MediVaultDatabase
import com.medivault.app.data.db.MedicationCheckInEntity
import com.medivault.app.data.db.MedicationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class MedicationSharePackage(
    val formatVersion: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val medications: List<MedicationEntity> = emptyList(),
    val checkIns: List<MedicationCheckInEntity> = emptyList()
)

/**
 * 药品与高清药盒照片跨设备直传管理器：
 * 1. 支持 Android 蓝牙 RFCOMM 点对点直传（含全部药品、打卡记录与高清原图，无需网络、无大小限制）
 * 2. 支持打包为 .zip 通过系统互传（OPPO/小米互传、附近分享、蓝牙、微信）发送并一键导入
 */
object MedicationTransferManager {

    private val SERVICE_UUID: UUID = UUID.fromString("8f9c2b10-5c7a-4b3e-9a1d-2e4f6a8b0c12")
    private const val SERVICE_NAME = "YechaHujianMedShare"
    private const val ACK_BYTE = 0x06

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var activeServerSocket: BluetoothServerSocket? = null

    fun requiredBluetoothPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            emptyArray()
        }
    }

    fun hasBluetoothPermissions(context: Context): Boolean {
        return requiredBluetoothPermissions().all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun getBluetoothAdapter(context: Context): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    @SuppressLint("MissingPermission")
    fun getPairedDevices(context: Context): List<BluetoothDevice> {
        if (!hasBluetoothPermissions(context)) return emptyList()
        val adapter = getBluetoothAdapter(context) ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return runCatching { adapter.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
    }

    /**
     * 将本机全部药品、服药打卡记录与高清药盒原图打包为内存 ZIP 字节数组。
     */
    suspend fun buildMedicationShareZipBytes(
        database: MediVaultDatabase,
        imageStorage: ImageStorageHelper
    ): ByteArray = withContext(Dispatchers.IO) {
        val medications = database.medicationDao().getAllSync()
        val checkIns = database.medicationCheckInDao().getAllSync()
        val pkg = MedicationSharePackage(
            medications = medications,
            checkIns = checkIns
        )

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("med_share.json"))
            zip.write(json.encodeToString(pkg).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            val addedFiles = mutableSetOf<String>()
            for (med in medications) {
                val fileName = med.imageFileName ?: continue
                val file = imageStorage.getMedicationImageFile(fileName)
                if (file.exists() && addedFiles.add(fileName)) {
                    zip.putNextEntry(ZipEntry("medications/$fileName"))
                    FileInputStream(file).use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        baos.toByteArray()
    }

    /**
     * 将收到的药品+原图 ZIP 流合并导入本机数据库（含全部高清药盒照片，同名药品自动更新照片并去重打卡）。
     * @return Pair(导入的药品种数, 新增打卡条数)
     */
    suspend fun importMedicationShareZip(
        context: Context,
        inputStream: InputStream,
        database: MediVaultDatabase,
        imageStorage: ImageStorageHelper
    ): Result<Triple<Int, Int, Int>> = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "med_import_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            var parsedPkg: MedicationSharePackage? = null
            var restoredPhotoCount = 0

            ZipInputStream(BufferedInputStream(inputStream)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        when {
                            entry.name == "med_share.json" -> {
                                val raw = zip.readBytes().toString(Charsets.UTF_8)
                                parsedPkg = json.decodeFromString<MedicationSharePackage>(raw)
                            }
                            entry.name.startsWith("medications/") -> {
                                val safeName = File(entry.name).name
                                if (safeName.isNotBlank()) {
                                    val dest = File(tempDir, safeName)
                                    FileOutputStream(dest).use { out -> zip.copyTo(out) }
                                }
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            val pkg = parsedPkg
                ?: return@withContext Result.failure(IllegalArgumentException("该文件不是有效的夜叉护笺药品数据包"))

            // 将解压出的高清药盒原图复制到本机应用私有目录
            tempDir.listFiles()?.forEach { file ->
                file.copyTo(File(imageStorage.medicationImagesDir, file.name), overwrite = true)
                restoredPhotoCount++
            }

            var addedCheckIns = 0
            database.withTransaction {
                val existingMeds = database.medicationDao().getAllSync()
                val medByName = existingMeds.associateBy { it.name.trim() }.toMutableMap()
                val oldToNewId = mutableMapOf<Long, Long>()

                for (med in pkg.medications) {
                    val cleanName = med.name.trim()
                    val existing = medByName[cleanName]
                    val targetId = if (existing != null) {
                        // 如果对方带了药盒照片，自动同步更新到本机同名药品
                        if (!med.imageFileName.isNullOrBlank()) {
                            val updated = existing.copy(imageFileName = med.imageFileName)
                            database.medicationDao().update(updated)
                            medByName[cleanName] = updated
                        }
                        existing.id
                    } else {
                        val insertedId = database.medicationDao().insert(med.copy(id = 0))
                        medByName[cleanName] = med.copy(id = insertedId)
                        insertedId
                    }
                    oldToNewId[med.id] = targetId
                }

                for (checkIn in pkg.checkIns) {
                    val mappedMedId = oldToNewId[checkIn.medicationId] ?: continue
                    val existingOnDate = database.medicationCheckInDao()
                        .getForMedicationOnDate(mappedMedId, checkIn.dateKey)
                        .map { it.doseIndex }
                        .toSet()
                    if (checkIn.doseIndex !in existingOnDate) {
                        database.medicationCheckInDao().insert(
                            checkIn.copy(id = 0, medicationId = mappedMedId)
                        )
                        addedCheckIns++
                    }
                }
            }

            Result.success(Triple(pkg.medications.size, addedCheckIns, restoredPhotoCount))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    suspend fun importFromUri(
        context: Context,
        uri: Uri,
        database: MediVaultDatabase,
        imageStorage: ImageStorageHelper
    ): Result<Triple<Int, Int, Int>> = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri)
            ?: return@withContext Result.failure(IllegalStateException("无法读取所选数据包"))
        stream.use { importMedicationShareZip(context, it, database, imageStorage) }
    }

    /**
     * 通过系统分享面板发送高清药品打卡包（支持 OPPO/小米互传、Nearby Share、蓝牙、微信）。
     */
    suspend fun shareZipViaSystem(
        context: Context,
        database: MediVaultDatabase,
        imageStorage: ImageStorageHelper
    ) {
        val zipBytes = buildMedicationShareZipBytes(database, imageStorage)
        val dir = File(context.cacheDir, "share").apply { if (!exists()) mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val file = File(dir, "夜叉护笺_药品照片包_$stamp.zip")
        withContext(Dispatchers.IO) {
            file.writeBytes(zipBytes)
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        MainActivity.suppressNextLockOnce()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "夜叉护笺 · 药品与高清药盒照片数据包")
            clipData = ClipData.newRawUri("夜叉护笺药品数据包", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "通过互传 / 蓝牙 / 微信发送药品照片包").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    /**
     * 蓝牙发送端：分片发送高清药品+照片数据包，并实时回调传输进度。
     */
    @SuppressLint("MissingPermission")
    suspend fun sendViaBluetooth(
        context: Context,
        device: BluetoothDevice,
        database: MediVaultDatabase,
        imageStorage: ImageStorageHelper,
        onProgress: (sentBytes: Int, totalBytes: Int, phase: String) -> Unit = { _, _, _ -> }
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (!hasBluetoothPermissions(context)) {
            return@withContext Result.failure(IllegalStateException("未授予蓝牙连接权限"))
        }
        val adapter = getBluetoothAdapter(context)
            ?: return@withContext Result.failure(IllegalStateException("当前设备不支持蓝牙"))
        if (!adapter.isEnabled) {
            return@withContext Result.failure(IllegalStateException("请先在系统设置中开启蓝牙"))
        }

        onProgress(0, 0, "正在打包药品与高清药盒原图…")
        val zipBytes = buildMedicationShareZipBytes(database, imageStorage)
        val total = zipBytes.size
        runCatching { adapter.cancelDiscovery() }

        onProgress(0, total, "正在建立蓝牙连接…")
        val socket = try {
            device.createRfcommSocketToServiceRecord(SERVICE_UUID)
        } catch (e: Exception) {
            return@withContext Result.failure(IllegalStateException("创建蓝牙连接失败：${e.message}"))
        }

        try {
            socket.connect()
            val out = DataOutputStream(socket.outputStream)
            out.writeInt(total)

            val chunkSize = 8192
            var offset = 0
            while (offset < total) {
                val len = minOf(chunkSize, total - offset)
                out.write(zipBytes, offset, len)
                offset += len
                onProgress(offset, total, "正在发送数据…")
            }
            out.flush()
            onProgress(total, total, "发送完毕，等待对方导入确认…")
            val ack = runCatching { socket.inputStream.read() }.getOrDefault(ACK_BYTE)
            if (ack != ACK_BYTE && ack != -1) {
                return@withContext Result.failure(IllegalStateException("对方接收异常"))
            }
            Result.success(total)
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException("蓝牙连接失败：请确认对方手机已打开「夜叉护笺 → 扫一扫/接收 → 蓝牙直传接收」，且两台手机已在系统蓝牙中配对。")
            )
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * 蓝牙接收端：开启 RFCOMM 监听，分片接收高清药品+照片数据包并实时回调进度，随后自动导入本机。
     */
    @SuppressLint("MissingPermission")
    suspend fun listenAndReceiveViaBluetooth(
        context: Context,
        database: MediVaultDatabase,
        imageStorage: ImageStorageHelper,
        onProgress: (receivedBytes: Int, totalBytes: Int, phase: String) -> Unit = { _, _, _ -> }
    ): Result<Triple<Int, Int, Int>> = withContext(Dispatchers.IO) {
        if (!hasBluetoothPermissions(context)) {
            return@withContext Result.failure(IllegalStateException("未授予蓝牙连接权限"))
        }
        val adapter = getBluetoothAdapter(context)
            ?: return@withContext Result.failure(IllegalStateException("当前设备不支持蓝牙"))
        if (!adapter.isEnabled) {
            return@withContext Result.failure(IllegalStateException("请先在系统设置中开启蓝牙"))
        }

        cancelBluetoothListening()
        val serverSocket = try {
            adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID)
        } catch (e: Exception) {
            return@withContext Result.failure(IllegalStateException("开启蓝牙接收服务失败：${e.message}"))
        }
        activeServerSocket = serverSocket
        onProgress(0, 0, "等待对方手机通过蓝牙发起连接…")

        try {
            val clientSocket = serverSocket.accept(90_000) // 最多等待 90 秒
            clientSocket.use { sock ->
                onProgress(0, 0, "已连接，准备接收数据…")
                val input = DataInputStream(sock.inputStream)
                val total = input.readInt()
                if (total <= 0 || total > 80 * 1024 * 1024) {
                    return@withContext Result.failure(IllegalStateException("收到无效数据包大小：$total"))
                }
                val bytes = ByteArray(total)
                var received = 0
                val chunkSize = 8192
                while (received < total) {
                    val toRead = minOf(chunkSize, total - received)
                    val n = input.read(bytes, received, toRead)
                    if (n < 0) {
                        return@withContext Result.failure(IllegalStateException("蓝牙传输意外中断"))
                    }
                    received += n
                    onProgress(received, total, "正在接收药品与高清原图…")
                }

                onProgress(total, total, "接收完毕，正在解压导入本机…")
                val result = importMedicationShareZip(context, ByteArrayInputStream(bytes), database, imageStorage)
                runCatching {
                    sock.outputStream.write(ACK_BYTE)
                    sock.outputStream.flush()
                }
                result
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("蓝牙等待已取消或超时"))
        } finally {
            cancelBluetoothListening()
        }
    }

    fun cancelBluetoothListening() {
        runCatching { activeServerSocket?.close() }
        activeServerSocket = null
    }
}
