package com.medivault.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MedicalPhotoEntity::class,
        MedicationEntity::class,
        MedicationCheckInEntity::class,
        InsuranceConfigEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class MediVaultDatabase : RoomDatabase() {
    abstract fun medicalPhotoDao(): MedicalPhotoDao
    abstract fun medicationDao(): MedicationDao
    abstract fun medicationCheckInDao(): MedicationCheckInDao
    abstract fun insuranceConfigDao(): InsuranceConfigDao

    companion object {
        @Volatile
        private var INSTANCE: MediVaultDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE medications ADD COLUMN reminderEnabled INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE medications ADD COLUMN reminderTimes TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): MediVaultDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MediVaultDatabase::class.java,
                    "medivault.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
