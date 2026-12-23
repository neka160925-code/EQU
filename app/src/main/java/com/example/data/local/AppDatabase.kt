package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.HardwareProfileIds
import com.example.data.model.toBandsCsv

@Database(
    entities = [
        SongClassificationEntity::class,
        ArtistProfileEntity::class,
        EqPresetEntity::class,
        HardwareProfileEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun songClassificationDao(): SongClassificationDao
    abstract fun artistProfileDao(): ArtistProfileDao
    abstract fun eqPresetDao(): EqPresetDao
    abstract fun hardwareProfileDao(): HardwareProfileDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE hardware_profiles ADD COLUMN balanceDb REAL NOT NULL DEFAULT 0.0"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE song_classifications ADD COLUMN bandsCsv TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE song_classifications ADD COLUMN subBassDb REAL NOT NULL DEFAULT 0.0"
                )
                db.execSQL(
                    "ALTER TABLE song_classifications ADD COLUMN punchDb REAL NOT NULL DEFAULT 0.0"
                )
                db.execSQL(
                    "ALTER TABLE artist_profiles ADD COLUMN bandsCsv TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE artist_profiles ADD COLUMN subBassDb REAL NOT NULL DEFAULT 0.0"
                )
                db.execSQL(
                    "ALTER TABLE artist_profiles ADD COLUMN punchDb REAL NOT NULL DEFAULT 0.0"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "bassai_eq_offline.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        fun defaultHardwareProfiles(): List<HardwareProfileEntity> =
            com.example.dsp.AudioDspManager.FACTORY_HARDWARE_PROFILES.map { factory ->
                HardwareProfileEntity(
                    id = factory.id,
                    name = factory.name,
                    subtitle = factory.subtitle,
                    matchKeywordsCsv = factory.matchKeywordsCsv,
                    baseBandsCsv = factory.bandsDb.toList().toBandsCsv(),
                    basePreAmpDb = factory.inputGainDb,
                    mbcLowFreqActive = factory.mbcLowFreqActive,
                    mbcThresholdDb = factory.mbcThresholdDb,
                    mbcRatio = factory.mbcRatio,
                    highPassCut31Hz = factory.highPassCut31Hz
                )
            }

        fun defaultPresets(): List<EqPresetEntity> = listOf(
            EqPresetEntity(
                name = "Bajos Extremos",
                description = "Subgrave profundo de club con control dinámico MBC",
                bandsCsv = listOf(7.0f, 6.0f, 3.2f, 0.4f, -1.2f, -0.4f, 0.8f, 1.5f, 1.2f, 0.8f).toBandsCsv(),
                extraBassDb = 3.0f,
                preAmpOffsetDb = -1.5f,
                mbcEnabled = true,
                isSystemPreset = true,
                isFavoriteDefault = true
            ),
            EqPresetEntity(
                name = "Cine y Series",
                description = "Subgraves profundos en efectos con máxima claridad en diálogos de YouTube y streaming",
                bandsCsv = com.example.dsp.AudioDspManager.CINE_Y_SERIES_BANDS_DB.toList().toBandsCsv(),
                extraBassDb = 0.0f,
                preAmpOffsetDb = com.example.dsp.AudioDspManager.CINE_Y_SERIES_PREAMP_DB,
                mbcEnabled = true,
                isSystemPreset = true,
                isFavoriteDefault = false
            ),
            EqPresetEntity(
                name = "Reggaetón Nocturno",
                description = "Pegada cálida en 62–125 Hz y voces presentes sin fatiga",
                bandsCsv = listOf(4.2f, 5.5f, 4.5f, 1.0f, -0.8f, 0.6f, 1.8f, 1.2f, -0.5f, 0.2f).toBandsCsv(),
                extraBassDb = 2.5f,
                preAmpOffsetDb = -1.0f,
                mbcEnabled = true,
                isSystemPreset = true,
                isFavoriteDefault = false
            ),
            EqPresetEntity(
                name = "Bocina Exterior",
                description = "Protección sub-45 Hz y proyección de graves medios al aire libre",
                bandsCsv = listOf(-4.5f, 5.8f, 5.0f, 1.8f, 0.0f, 1.2f, 2.4f, 2.0f, 1.4f, 0.8f).toBandsCsv(),
                extraBassDb = 2.0f,
                preAmpOffsetDb = -2.0f,
                mbcEnabled = true,
                isSystemPreset = true,
                isFavoriteDefault = false
            ),
            EqPresetEntity(
                name = "Voz & Podcast",
                description = "Máxima claridad vocal para YouTube, entrevistas y podcasts",
                bandsCsv = listOf(-4.0f, -2.5f, -1.0f, 0.6f, 2.0f, 3.5f, 4.0f, 2.0f, 0.5f, -0.5f).toBandsCsv(),
                extraBassDb = 0.0f,
                preAmpOffsetDb = 0.0f,
                mbcEnabled = false,
                isSystemPreset = true,
                isFavoriteDefault = false
            ),
            EqPresetEntity(
                name = "Hi-Fi Estudio",
                description = "Balance audiófilo con sutil realce en extremos del espectro",
                bandsCsv = listOf(1.5f, 1.8f, 0.8f, 0.0f, -0.2f, 0.2f, 0.8f, 1.2f, 1.4f, 1.0f).toBandsCsv(),
                extraBassDb = 0.5f,
                preAmpOffsetDb = 0.0f,
                mbcEnabled = true,
                isSystemPreset = true,
                isFavoriteDefault = false
            )
        )
    }
}
