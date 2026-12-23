package com.example.data.repository

import com.example.data.local.AppDatabase
import com.example.data.local.ArtistProfileEntity
import com.example.data.local.EqPresetEntity
import com.example.data.local.HardwareProfileEntity
import com.example.data.local.SongClassificationEntity
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.data.model.normalizeArtistKey
import com.example.data.model.normalizeSongKey
import com.example.data.model.parseBandsCsv
import com.example.data.model.toBandsCsv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class BackupImportSummary(
    val presetsImported: Int,
    val songsImported: Int,
    val artistsImported: Int,
    val hardwareProfilesImported: Int
)

class BassAiRepository(private val database: AppDatabase) {
    private val songDao = database.songClassificationDao()
    private val artistDao = database.artistProfileDao()
    private val presetDao = database.eqPresetDao()
    private val hardwareDao = database.hardwareProfileDao()

    val songsFlow: Flow<List<SongClassificationEntity>> = songDao.observeAll()
    val artistsFlow: Flow<List<ArtistProfileEntity>> = artistDao.observeAll()
    val presetsFlow: Flow<List<EqPresetEntity>> = presetDao.observeAll()
    val hardwareProfilesFlow: Flow<List<HardwareProfileEntity>> = hardwareDao.observeAll()

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        val defaultsHw = AppDatabase.defaultHardwareProfiles()
        if (hardwareDao.count() == 0) {
            hardwareDao.upsertAll(defaultsHw)
        } else {
            val existingHwIds = hardwareDao.getAllSnapshot().map { it.id }.toSet()
            val missingHw = defaultsHw.filter { it.id !in existingHwIds }
            if (missingHw.isNotEmpty()) {
                hardwareDao.upsertAll(missingHw)
            }
        }

        val defaultsPresets = AppDatabase.defaultPresets()
        if (presetDao.count() == 0) {
            presetDao.upsertAll(defaultsPresets)
        } else {
            val existingNames = presetDao.getAllSnapshot().map { it.name.lowercase() }.toSet()
            val missingSystemPresets = defaultsPresets.filter {
                it.isSystemPreset && it.name.lowercase() !in existingNames
            }
            if (missingSystemPresets.isNotEmpty()) {
                presetDao.upsertAll(missingSystemPresets)
            }
        }
    }

    suspend fun findSong(artist: String, title: String): SongClassificationEntity? =
        withContext(Dispatchers.IO) { songDao.findByKey(normalizeSongKey(artist, title)) }

    suspend fun findArtist(artist: String): ArtistProfileEntity? =
        withContext(Dispatchers.IO) { artistDao.findByKey(normalizeArtistKey(artist)) }

    suspend fun saveSongAndArtistClassification(
        title: String,
        artist: String,
        category: EqCategory,
        source: DecisionSource,
        reason: String,
        confidence: Float = 0.92f,
        bandsDb: List<Float> = category.curveDb,
        subBassDb: Float = bandsDb.getOrElse(0) { 0f },
        punchDb: Float = bandsDb.getOrElse(2) { 0f }
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val songKey = normalizeSongKey(artist, title)
        val normalizedBands = if (bandsDb.size == 10) bandsDb else category.curveDb
        val bandsCsv = normalizedBands.toBandsCsv()

        songDao.upsert(
            SongClassificationEntity(
                songKey = songKey,
                title = title.trim(),
                artist = artist.trim(),
                category = category.name,
                source = source.name,
                reason = reason,
                confidence = confidence,
                bandsCsv = bandsCsv,
                subBassDb = subBassDb,
                punchDb = punchDb,
                updatedAt = now
            )
        )

        if (artist.isNotBlank()) {
            val artistKey = normalizeArtistKey(artist)
            val existing = artistDao.findByKey(artistKey)
            val subbass = (existing?.subbassVotes ?: 0) + if (category == EqCategory.SUBBASS_HEAVY) 1 else 0
            val punchy = (existing?.punchyVotes ?: 0) + if (category == EqCategory.PUNCHY_BASS) 1 else 0
            val vocal = (existing?.vocalVotes ?: 0) + if (category == EqCategory.VOCAL_CLEAR) 1 else 0
            val balanced = (existing?.balancedVotes ?: 0) + if (category == EqCategory.BALANCED) 1 else 0

            val dominant = listOf(
                EqCategory.SUBBASS_HEAVY to subbass,
                EqCategory.PUNCHY_BASS to punchy,
                EqCategory.VOCAL_CLEAR to vocal,
                EqCategory.BALANCED to balanced
            ).maxByOrNull { it.second }?.first ?: category

            val blendedBands = if (existing != null && existing.bandsCsv.isNotBlank()) {
                val prevBands = existing.bandsCsv.parseBandsCsv()
                List(10) { idx ->
                    ((prevBands.getOrElse(idx) { 0f } * 0.65f) + (normalizedBands.getOrElse(idx) { 0f } * 0.35f))
                        .coerceIn(-6.0f, 8.5f)
                }
            } else {
                normalizedBands
            }
            val blendedSubBass = if (existing != null && existing.bandsCsv.isNotBlank()) {
                ((existing.subBassDb * 0.65f) + (subBassDb * 0.35f)).coerceIn(-6.0f, 8.5f)
            } else {
                subBassDb
            }
            val blendedPunch = if (existing != null && existing.bandsCsv.isNotBlank()) {
                ((existing.punchDb * 0.65f) + (punchDb * 0.35f)).coerceIn(-6.0f, 8.5f)
            } else {
                punchDb
            }

            artistDao.upsert(
                ArtistProfileEntity(
                    artistKey = artistKey,
                    displayName = artist.trim(),
                    dominantCategory = dominant.name,
                    songCount = (existing?.songCount ?: 0) + 1,
                    subbassVotes = subbass,
                    punchyVotes = punchy,
                    vocalVotes = vocal,
                    balancedVotes = balanced,
                    bandsCsv = blendedBands.toBandsCsv(),
                    subBassDb = blendedSubBass,
                    punchDb = blendedPunch,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun deleteSong(songKey: String) = withContext(Dispatchers.IO) { songDao.deleteByKey(songKey) }

    suspend fun deleteArtist(artistKey: String) = withContext(Dispatchers.IO) { artistDao.deleteByKey(artistKey) }

    suspend fun getPresetById(id: Long): EqPresetEntity? = withContext(Dispatchers.IO) { presetDao.getById(id) }

    suspend fun getFavoriteDefaultPreset(): EqPresetEntity? = withContext(Dispatchers.IO) { presetDao.getFavoriteDefault() }

    suspend fun savePreset(preset: EqPresetEntity): Long = withContext(Dispatchers.IO) { presetDao.insert(preset) }

    suspend fun deletePreset(id: Long) = withContext(Dispatchers.IO) { presetDao.deleteById(id) }

    suspend fun setFavoritePreset(id: Long) = withContext(Dispatchers.IO) {
        presetDao.clearFavorites()
        presetDao.markFavorite(id)
    }

    suspend fun getAllPresetsSnapshot(): List<EqPresetEntity> = withContext(Dispatchers.IO) { presetDao.getAllSnapshot() }

    suspend fun getRecentSongsSnapshot(limit: Int = 3): List<SongClassificationEntity> =
        withContext(Dispatchers.IO) { songDao.getAllSnapshot().take(limit) }

    suspend fun getHardwareProfileById(id: String): HardwareProfileEntity? = withContext(Dispatchers.IO) { hardwareDao.getById(id) }

    suspend fun getAllHardwareProfiles(): List<HardwareProfileEntity> = withContext(Dispatchers.IO) { hardwareDao.getAllSnapshot() }

    suspend fun updateHardwareProfile(profile: HardwareProfileEntity) = withContext(Dispatchers.IO) { hardwareDao.upsert(profile) }

    suspend fun updateHardwareProfileBalance(id: String, balanceDb: Float) = withContext(Dispatchers.IO) {
        hardwareDao.updateBalanceDb(id, balanceDb.coerceIn(-3.0f, 3.0f))
    }

    suspend fun deleteHardwareProfile(id: String) = withContext(Dispatchers.IO) { hardwareDao.deleteById(id) }

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        val root = JSONObject()
        root.put("schemaVersion", 1)
        root.put("app", "BassAI EQ")
        root.put("exportedAt", System.currentTimeMillis())

        val presetsArray = JSONArray()
        presetDao.getAllSnapshot().forEach { preset ->
            presetsArray.put(
                JSONObject().apply {
                    put("name", preset.name)
                    put("description", preset.description)
                    put("bandsCsv", preset.bandsCsv)
                    put("extraBassDb", preset.extraBassDb.toDouble())
                    put("preAmpOffsetDb", preset.preAmpOffsetDb.toDouble())
                    put("mbcEnabled", preset.mbcEnabled)
                    put("isSystemPreset", preset.isSystemPreset)
                    put("isFavoriteDefault", preset.isFavoriteDefault)
                    put("createdAt", preset.createdAt)
                }
            )
        }
        root.put("presets", presetsArray)

        val songsArray = JSONArray()
        songDao.getAllSnapshot().forEach { song ->
            songsArray.put(
                JSONObject().apply {
                    put("songKey", song.songKey)
                    put("title", song.title)
                    put("artist", song.artist)
                    put("category", song.category)
                    put("source", song.source)
                    put("reason", song.reason)
                    put("confidence", song.confidence.toDouble())
                    put("bandsCsv", song.bandsCsv)
                    put("subBassDb", song.subBassDb.toDouble())
                    put("punchDb", song.punchDb.toDouble())
                    put("updatedAt", song.updatedAt)
                }
            )
        }
        root.put("songs", songsArray)

        val artistsArray = JSONArray()
        artistDao.getAllSnapshot().forEach { artist ->
            artistsArray.put(
                JSONObject().apply {
                    put("artistKey", artist.artistKey)
                    put("displayName", artist.displayName)
                    put("dominantCategory", artist.dominantCategory)
                    put("songCount", artist.songCount)
                    put("subbassVotes", artist.subbassVotes)
                    put("punchyVotes", artist.punchyVotes)
                    put("vocalVotes", artist.vocalVotes)
                    put("balancedVotes", artist.balancedVotes)
                    put("bandsCsv", artist.bandsCsv)
                    put("subBassDb", artist.subBassDb.toDouble())
                    put("punchDb", artist.punchDb.toDouble())
                    put("updatedAt", artist.updatedAt)
                }
            )
        }
        root.put("artists", artistsArray)

        val hwArray = JSONArray()
        hardwareDao.getAllSnapshot().forEach { hw ->
            hwArray.put(
                JSONObject().apply {
                    put("id", hw.id)
                    put("name", hw.name)
                    put("subtitle", hw.subtitle)
                    put("matchKeywordsCsv", hw.matchKeywordsCsv)
                    put("baseBandsCsv", hw.baseBandsCsv)
                    put("basePreAmpDb", hw.basePreAmpDb.toDouble())
                    put("mbcLowFreqActive", hw.mbcLowFreqActive)
                    put("mbcThresholdDb", hw.mbcThresholdDb.toDouble())
                    put("mbcRatio", hw.mbcRatio.toDouble())
                    put("highPassCut31Hz", hw.highPassCut31Hz)
                    put("balanceDb", hw.balanceDb.toDouble())
                }
            )
        }
        root.put("hardwareProfiles", hwArray)

        root.toString(2)
    }

    suspend fun importBackupJson(jsonString: String): BackupImportSummary = withContext(Dispatchers.IO) {
        val root = JSONObject(jsonString)

        val existingPresets = presetDao.getAllSnapshot().associateBy { it.name.lowercase() }
        val presetsToInsert = mutableListOf<EqPresetEntity>()
        val presetsArray = root.optJSONArray("presets")
        if (presetsArray != null) {
            for (i in 0 until presetsArray.length()) {
                val obj = presetsArray.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                if (name.isEmpty()) continue
                val existingId = existingPresets[name.lowercase()]?.id ?: 0L
                presetsToInsert.add(
                    EqPresetEntity(
                        id = existingId,
                        name = name,
                        description = obj.optString("description", ""),
                        bandsCsv = obj.optString("bandsCsv", "0,0,0,0,0,0,0,0,0,0"),
                        extraBassDb = obj.optDouble("extraBassDb", 0.0).toFloat(),
                        preAmpOffsetDb = obj.optDouble("preAmpOffsetDb", 0.0).toFloat(),
                        mbcEnabled = obj.optBoolean("mbcEnabled", true),
                        isSystemPreset = obj.optBoolean("isSystemPreset", false),
                        isFavoriteDefault = obj.optBoolean("isFavoriteDefault", false),
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
        }
        if (presetsToInsert.isNotEmpty()) {
            presetDao.upsertAll(presetsToInsert)
        }

        val songsToInsert = mutableListOf<SongClassificationEntity>()
        val songsArray = root.optJSONArray("songs")
        if (songsArray != null) {
            for (i in 0 until songsArray.length()) {
                val obj = songsArray.optJSONObject(i) ?: continue
                val key = obj.optString("songKey").trim()
                if (key.isEmpty()) continue
                songsToInsert.add(
                    SongClassificationEntity(
                        songKey = key,
                        title = obj.optString("title", "Sin título"),
                        artist = obj.optString("artist", "Desconocido"),
                        category = EqCategory.fromNameOrDefault(obj.optString("category")).name,
                        source = DecisionSource.fromNameOrDefault(obj.optString("source")).name,
                        reason = obj.optString("reason", "Importado desde respaldo JSON"),
                        confidence = obj.optDouble("confidence", 0.9).toFloat(),
                        bandsCsv = obj.optString("bandsCsv", ""),
                        subBassDb = obj.optDouble("subBassDb", 0.0).toFloat(),
                        punchDb = obj.optDouble("punchDb", 0.0).toFloat(),
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }
        }
        if (songsToInsert.isNotEmpty()) {
            songDao.upsertAll(songsToInsert)
        }

        val artistsToInsert = mutableListOf<ArtistProfileEntity>()
        val artistsArray = root.optJSONArray("artists")
        if (artistsArray != null) {
            for (i in 0 until artistsArray.length()) {
                val obj = artistsArray.optJSONObject(i) ?: continue
                val key = obj.optString("artistKey").trim()
                if (key.isEmpty()) continue
                artistsToInsert.add(
                    ArtistProfileEntity(
                        artistKey = key,
                        displayName = obj.optString("displayName", key),
                        dominantCategory = EqCategory.fromNameOrDefault(obj.optString("dominantCategory")).name,
                        songCount = obj.optInt("songCount", 1),
                        subbassVotes = obj.optInt("subbassVotes", 0),
                        punchyVotes = obj.optInt("punchyVotes", 0),
                        vocalVotes = obj.optInt("vocalVotes", 0),
                        balancedVotes = obj.optInt("balancedVotes", 0),
                        bandsCsv = obj.optString("bandsCsv", ""),
                        subBassDb = obj.optDouble("subBassDb", 0.0).toFloat(),
                        punchDb = obj.optDouble("punchDb", 0.0).toFloat(),
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }
        }
        if (artistsToInsert.isNotEmpty()) {
            artistDao.upsertAll(artistsToInsert)
        }

        val hwToInsert = mutableListOf<HardwareProfileEntity>()
        val hwArray = root.optJSONArray("hardwareProfiles")
        if (hwArray != null) {
            for (i in 0 until hwArray.length()) {
                val obj = hwArray.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isEmpty()) continue
                hwToInsert.add(
                    HardwareProfileEntity(
                        id = id,
                        name = obj.optString("name", id),
                        subtitle = obj.optString("subtitle", ""),
                        matchKeywordsCsv = obj.optString("matchKeywordsCsv", ""),
                        baseBandsCsv = obj.optString("baseBandsCsv", "0,0,0,0,0,0,0,0,0,0"),
                        basePreAmpDb = obj.optDouble("basePreAmpDb", 0.0).toFloat(),
                        mbcLowFreqActive = obj.optBoolean("mbcLowFreqActive", true),
                        mbcThresholdDb = obj.optDouble("mbcThresholdDb", -16.0).toFloat(),
                        mbcRatio = obj.optDouble("mbcRatio", 3.0).toFloat(),
                        highPassCut31Hz = obj.optBoolean("highPassCut31Hz", false),
                        balanceDb = obj.optDouble("balanceDb", 0.0).toFloat().coerceIn(-3.0f, 3.0f)
                    )
                )
            }
        }
        if (hwToInsert.isNotEmpty()) {
            hardwareDao.upsertAll(hwToInsert)
        }

        BackupImportSummary(
            presetsImported = presetsToInsert.size,
            songsImported = songsToInsert.size,
            artistsImported = artistsToInsert.size,
            hardwareProfilesImported = hwToInsert.size
        )
    }
}
