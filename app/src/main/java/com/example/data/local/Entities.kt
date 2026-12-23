package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "song_classifications")
data class SongClassificationEntity(
    @PrimaryKey val songKey: String,
    val title: String,
    val artist: String,
    val category: String,
    val source: String,
    val reason: String,
    val confidence: Float = 0.9f,
    val bandsCsv: String = "",
    val subBassDb: Float = 0f,
    val punchDb: Float = 0f,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "artist_profiles")
data class ArtistProfileEntity(
    @PrimaryKey val artistKey: String,
    val displayName: String,
    val dominantCategory: String,
    val songCount: Int = 1,
    val subbassVotes: Int = 0,
    val punchyVotes: Int = 0,
    val vocalVotes: Int = 0,
    val balancedVotes: Int = 0,
    val bandsCsv: String = "",
    val subBassDb: Float = 0f,
    val punchDb: Float = 0f,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "eq_presets")
data class EqPresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String,
    val bandsCsv: String,
    val extraBassDb: Float = 0f,
    val preAmpOffsetDb: Float = 0f,
    val mbcEnabled: Boolean = true,
    val isSystemPreset: Boolean = false,
    val isFavoriteDefault: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "hardware_profiles")
data class HardwareProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val subtitle: String,
    val matchKeywordsCsv: String,
    val baseBandsCsv: String,
    val basePreAmpDb: Float,
    val mbcLowFreqActive: Boolean,
    val mbcThresholdDb: Float,
    val mbcRatio: Float,
    val highPassCut31Hz: Boolean,
    val balanceDb: Float = 0f
)
