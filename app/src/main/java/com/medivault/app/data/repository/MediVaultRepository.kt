package com.medivault.app.data.repository

import android.net.Uri
import android.util.Base64
import com.medivault.app.data.backup.BackupManager
import com.medivault.app.data.db.InsuranceConfigEntity
import com.medivault.app.data.db.MediVaultDatabase
import com.medivault.app.data.db.MedicalPhotoEntity
import com.medivault.app.data.db.MedicationCheckInEntity
import com.medivault.app.data.db.MedicationEntity
import com.medivault.app.data.model.BackupManifest
import com.medivault.app.data.model.InsuranceRegionPresets
import com.medivault.app.util.ImageStorageHelper
import com.medivault.app.util.QrCheckInPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.UUID

class MediVaultRepository(
    val database: MediVaultDatabase,
    val imageStorage: ImageStorageHelper,
    private val backupManager: BackupManager
) {
    private val photoDao = database.medicalPhotoDao()
    private val medicationDao = database.medicationDao()
    private val checkInDao = database.medicationCheckInDao()
    private val insuranceDao = database.insuranceConfigDao()

    // --- 病例照片 ---
    val medicalPhotos: Flow<List<MedicalPhotoEntity>> = photoDao.observeAll()

    suspend fun addMedicalPhoto(fileName: String, note: String, category: String): Long {
        val nextOrder = photoDao.getMaxSortOrder() + 1
        return photoDao.insert(
            MedicalPhotoEntity(
                imageFileName = fileName,
                note = note.trim(),
                category = category,
                sortOrder = nextOrder,
                isBound = true
            )
        )
    }

    suspend fun updateMedicalPhoto(photo: MedicalPhotoEntity) {
        photoDao.update(photo.copy(updatedAt = System.currentTimeMillis()))
    }

    /**
     * 调换或重新排列病例照片顺序：因为照片与文字备注在同一实体中强绑定，
     * 更新 sortOrder 时图文始终绑定同步移动。
     */
    suspend fun persistPhotoOrder(orderedPhotos: List<MedicalPhotoEntity>) {
        val updated = orderedPhotos.mapIndexed { index, item ->
            item.copy(sortOrder = index, updatedAt = System.currentTimeMillis())
        }
        photoDao.updateAll(updated)
    }

    suspend fun deleteMedicalPhoto(photo: MedicalPhotoEntity) {
        photoDao.delete(photo)
        imageStorage.deleteRecordImage(photo.imageFileName)
    }

    // --- 药品管理与服药打卡 ---
    val medications: Flow<List<MedicationEntity>> = medicationDao.observeAll()

    val allCheckIns: Flow<List<MedicationCheckInEntity>> = checkInDao.observeAll()

    fun observeCheckInsForDate(dateKey: String): Flow<List<MedicationCheckInEntity>> =
        checkInDao.observeByDate(dateKey)

    suspend fun saveMedication(medication: MedicationEntity): Long {
        return if (medication.id == 0L) {
            medicationDao.insert(medication)
        } else {
            medicationDao.update(medication)
            medication.id
        }
    }

    suspend fun deleteMedication(medication: MedicationEntity) {
        medicationDao.delete(medication)
        imageStorage.deleteMedicationImage(medication.imageFileName)
    }

    /**
     * 切换某药品今日第 doseIndex 次服药的打卡状态。
     */
    suspend fun toggleDoseCheckIn(medicationId: Long, dateKey: String, doseIndex: Int) {
        val existing = checkInDao.getForMedicationOnDate(medicationId, dateKey)
            .firstOrNull { it.doseIndex == doseIndex }
        if (existing != null) {
            checkInDao.delete(existing)
        } else {
            checkInDao.insert(
                MedicationCheckInEntity(
                    medicationId = medicationId,
                    dateKey = dateKey,
                    doseIndex = doseIndex
                )
            )
        }
    }

    /**
     * 一键记录下一次服药打卡（如今日已打卡 1/3，点击直接打第 2 次）。
     */
    suspend fun quickCheckInNextDose(medication: MedicationEntity, dateKey: String): Boolean {
        val existing = checkInDao.getForMedicationOnDate(medication.id, dateKey)
        val takenIndices = existing.map { it.doseIndex }.toSet()
        val nextIndex = (1..medication.timesPerDay).firstOrNull { it !in takenIndices } ?: return false
        checkInDao.insert(
            MedicationCheckInEntity(
                medicationId = medication.id,
                dateKey = dateKey,
                doseIndex = nextIndex
            )
        )
        return true
    }

    /**
     * 将扫码解析出的「夜叉护笺」打卡二维码导入本机数据库（同步还原药品照片缩略图、同名药品自动合并、已存在打卡自动去重）。
     * @return Pair(新增或合并的药品数, 新增的打卡记录数)
     */
    suspend fun importQrCheckInPayload(payload: QrCheckInPayload): Pair<Int, Int> {
        val existingMeds = medicationDao.getAllSync()
        val medByName = existingMeds.associateBy { it.name.trim() }.toMutableMap()
        var addedCheckIns = 0

        for (item in payload.m) {
            val cleanName = item.n.trim()
            if (cleanName.isBlank()) continue

            // 若二维码内嵌了药盒照片，解码并保存到本机私有药品图片目录
            val savedImageName = if (!item.img.isNullOrBlank()) {
                runCatching {
                    val bytes = Base64.decode(item.img, Base64.DEFAULT)
                    val fileName = "med_qr_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.webp"
                    val outFile = File(imageStorage.medicationImagesDir, fileName)
                    outFile.writeBytes(bytes)
                    if (outFile.exists() && outFile.length() > 0L) fileName else null
                }.getOrNull()
            } else null

            val existing = medByName[cleanName]
            val medId = if (existing != null) {
                // 如果本机同名药品还没有照片，则自动补全二维码里的照片
                if (existing.imageFileName.isNullOrBlank() && savedImageName != null) {
                    val updated = existing.copy(imageFileName = savedImageName)
                    medicationDao.update(updated)
                    medByName[cleanName] = updated
                }
                existing.id
            } else {
                val newEntity = MedicationEntity(
                    name = cleanName,
                    imageFileName = savedImageName,
                    unitPrice = item.p,
                    quantity = item.q.coerceAtLeast(1),
                    dosageText = item.d.ifBlank { "1片/次" },
                    timesPerDay = item.t.coerceIn(1, 6),
                    scheduleHint = item.h.ifBlank { "按医嘱服用" },
                    isActive = item.a
                )
                val newId = medicationDao.insert(newEntity)
                medByName[cleanName] = newEntity.copy(id = newId)
                newId
            }

            for ((dateKey, count) in item.c) {
                val existingOnDate = checkInDao.getForMedicationOnDate(medId, dateKey)
                    .map { it.doseIndex }
                    .toSet()
                for (doseIdx in 1..count.coerceIn(0, 6)) {
                    if (doseIdx !in existingOnDate) {
                        checkInDao.insert(
                            MedicationCheckInEntity(
                                medicationId = medId,
                                dateKey = dateKey,
                                doseIndex = doseIdx
                            )
                        )
                        addedCheckIns++
                    }
                }
            }
        }
        return payload.m.size to addedCheckIns
    }

    // --- 医保报销配置 ---
    val insuranceConfig: Flow<InsuranceConfigEntity> = insuranceDao.observeConfig().map { existing ->
        existing ?: InsuranceRegionPresets.buildConfig(
            preset = InsuranceRegionPresets.allRegions.last(),
            insuranceType = "EMPLOYEE",
            visitType = "OUTPATIENT",
            hospitalLevel = "LEVEL_3"
        )
    }

    suspend fun saveInsuranceConfig(config: InsuranceConfigEntity) {
        insuranceDao.upsert(config.copy(id = 1, updatedAt = System.currentTimeMillis()))
    }

    // --- 备份与迁移 ---
    suspend fun exportBackup(uri: Uri): Result<BackupManifest> = backupManager.exportToZip(uri)

    suspend fun inspectBackup(uri: Uri): Result<BackupManifest> = backupManager.inspectBackupZip(uri)

    suspend fun importBackup(uri: Uri, replaceExisting: Boolean): Result<BackupManifest> =
        backupManager.importFromZip(uri, replaceExisting)

    fun getStorageBytes(): Long = imageStorage.calculateStorageBytes()
}
