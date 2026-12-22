package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SongClassificationDao {
    @Query("SELECT * FROM song_classifications ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<SongClassificationEntity>>

    @Query("SELECT * FROM song_classifications WHERE songKey = :songKey LIMIT 1")
    suspend fun findByKey(songKey: String): SongClassificationEntity?

    @Query("SELECT * FROM song_classifications ORDER BY updatedAt DESC")
    suspend fun getAllSnapshot(): List<SongClassificationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(song: SongClassificationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(songs: List<SongClassificationEntity>)

    @Query("DELETE FROM song_classifications WHERE songKey = :songKey")
    suspend fun deleteByKey(songKey: String)
}

@Dao
interface ArtistProfileDao {
    @Query("SELECT * FROM artist_profiles ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ArtistProfileEntity>>

    @Query("SELECT * FROM artist_profiles WHERE artistKey = :artistKey LIMIT 1")
    suspend fun findByKey(artistKey: String): ArtistProfileEntity?

    @Query("SELECT * FROM artist_profiles ORDER BY updatedAt DESC")
    suspend fun getAllSnapshot(): List<ArtistProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(artist: ArtistProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(artists: List<ArtistProfileEntity>)

    @Query("DELETE FROM artist_profiles WHERE artistKey = :artistKey")
    suspend fun deleteByKey(artistKey: String)
}

@Dao
interface EqPresetDao {
    @Query("SELECT * FROM eq_presets ORDER BY isFavoriteDefault DESC, isSystemPreset ASC, createdAt DESC")
    fun observeAll(): Flow<List<EqPresetEntity>>

    @Query("SELECT * FROM eq_presets WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): EqPresetEntity?

    @Query("SELECT * FROM eq_presets WHERE isFavoriteDefault = 1 LIMIT 1")
    suspend fun getFavoriteDefault(): EqPresetEntity?

    @Query("UPDATE eq_presets SET isFavoriteDefault = 0")
    suspend fun clearFavorites()

    @Query("UPDATE eq_presets SET isFavoriteDefault = 1 WHERE id = :id")
    suspend fun markFavorite(id: Long)

    @Query("SELECT * FROM eq_presets ORDER BY createdAt DESC")
    suspend fun getAllSnapshot(): List<EqPresetEntity>

    @Query("SELECT COUNT(*) FROM eq_presets")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(preset: EqPresetEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(presets: List<EqPresetEntity>)

    @Query("DELETE FROM eq_presets WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface HardwareProfileDao {
    @Query("SELECT * FROM hardware_profiles ORDER BY id ASC")
    fun observeAll(): Flow<List<HardwareProfileEntity>>

    @Query("SELECT * FROM hardware_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): HardwareProfileEntity?

    @Query("SELECT * FROM hardware_profiles")
    suspend fun getAllSnapshot(): List<HardwareProfileEntity>

    @Query("SELECT COUNT(*) FROM hardware_profiles")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: HardwareProfileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(profiles: List<HardwareProfileEntity>)

    @Query("UPDATE hardware_profiles SET balanceDb = :balanceDb WHERE id = :id")
    suspend fun updateBalanceDb(id: String, balanceDb: Float)

    @Query("DELETE FROM hardware_profiles WHERE id = :id")
    suspend fun deleteById(id: String)
}
