package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.HardwareProfileIds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.bassAiDataStore: DataStore<Preferences> by preferencesDataStore(name = "bassai_eq_prefs")

data class UserSettings(
    val dspEnabled: Boolean = true,
    val strictOfflineMode: Boolean = false,
    val globalFallbackMode: Boolean = true,
    val manualPresetId: Long? = null,
    val hasManualEqOverride: Boolean = false,
    val manualBandsCsv: String = "",
    val manualSubBassDb: Float = 0f,
    val manualPunchDb: Float = 0f,
    val selectedHardwareProfileId: String = HardwareProfileIds.AUTO,
    val extraBassDb: Float = 2.0f,
    val mbcEnabled: Boolean = true,
    val limiterEnabled: Boolean = true,
    val subsonicFilter25HzEnabled: Boolean = true,
    val dynamicLoudnessEnabled: Boolean = true,
    val smartStereoEnabled: Boolean = true,
    val stereoWidthPercent: Float = 50f,
    val autoVoiceClearModeEnabled: Boolean = true,
    val callVoiceClarityEnabled: Boolean = true,
    val spotifyGainOffsetDb: Float = 0.0f,
    val youtubeGainOffsetDb: Float = 0.0f,
    val onboardingCompleted: Boolean = false,
    val tileActionMode: String = TILE_MODE_TOGGLE_DSP,
    val bluetoothVolumeMemoryEnabled: Boolean = true,
    val bluetoothMaxSafetyVolumePercent: Int = DEFAULT_BT_MAX_SAFETY_VOLUME_PERCENT,
    val bluetoothDeviceVolumes: Map<String, Int> = emptyMap(),
    val autoBatterySaverBelow20Enabled: Boolean = true,
    val monitoredPackages: Set<String> = DEFAULT_MONITORED_PACKAGES,
    val githubUpdateRepo: String = DEFAULT_GITHUB_REPO
) {
    companion object {
        const val TILE_MODE_TOGGLE_DSP = "TOGGLE_DSP"
        const val TILE_MODE_CYCLE_PRESET = "CYCLE_PRESET"
        const val DEFAULT_BT_MAX_SAFETY_VOLUME_PERCENT = 80
        const val MIN_BT_SAFETY_VOLUME_PERCENT = 40
        const val MAX_BT_SAFETY_VOLUME_PERCENT = 100
        const val DEFAULT_GITHUB_REPO = "neka160925-code/EQU"
        val DEFAULT_MONITORED_PACKAGES = setOf(
            "com.spotify.music",
            "com.google.android.youtube"
        )
    }
}

class UserPreferencesRepository(private val context: Context) {
    private object Keys {
        val DSP_ENABLED = booleanPreferencesKey("dsp_enabled")
        val STRICT_OFFLINE_MODE = booleanPreferencesKey("strict_offline_mode")
        val GLOBAL_FALLBACK_MODE = booleanPreferencesKey("global_fallback_mode")
        val MANUAL_PRESET_ID = longPreferencesKey("manual_preset_id")
        val HAS_MANUAL_EQ_OVERRIDE = booleanPreferencesKey("has_manual_eq_override")
        val MANUAL_BANDS_CSV = stringPreferencesKey("manual_bands_csv")
        val MANUAL_SUB_BASS_DB = floatPreferencesKey("manual_sub_bass_db")
        val MANUAL_PUNCH_DB = floatPreferencesKey("manual_punch_db")
        val HARDWARE_PROFILE_ID = stringPreferencesKey("hardware_profile_id")
        val EXTRA_BASS_DB = floatPreferencesKey("extra_bass_db")
        val MBC_ENABLED = booleanPreferencesKey("mbc_enabled")
        val LIMITER_ENABLED = booleanPreferencesKey("limiter_enabled")
        val SUBSONIC_FILTER_25HZ_ENABLED = booleanPreferencesKey("subsonic_filter_25hz_enabled")
        val DYNAMIC_LOUDNESS_ENABLED = booleanPreferencesKey("dynamic_loudness_enabled")
        val SMART_STEREO_ENABLED = booleanPreferencesKey("smart_stereo_enabled")
        val STEREO_WIDTH_PERCENT = floatPreferencesKey("stereo_width_percent")
        val AUTO_VOICE_CLEAR_ENABLED = booleanPreferencesKey("auto_voice_clear_enabled")
        val CALL_VOICE_CLARITY_ENABLED = booleanPreferencesKey("call_voice_clarity_enabled")
        val SPOTIFY_GAIN_OFFSET_DB = floatPreferencesKey("spotify_gain_offset_db")
        val YOUTUBE_GAIN_OFFSET_DB = floatPreferencesKey("youtube_gain_offset_db")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val TILE_ACTION_MODE = stringPreferencesKey("tile_action_mode")
        val BT_VOLUME_MEMORY_ENABLED = booleanPreferencesKey("bt_volume_memory_enabled")
        val BT_MAX_SAFETY_VOLUME_PERCENT = intPreferencesKey("bt_max_safety_volume_percent")
        val BT_DEVICE_VOLUMES_JSON = stringPreferencesKey("bt_device_volumes_json")
        val AUTO_BATTERY_SAVER_BELOW_20 = booleanPreferencesKey("auto_battery_saver_below_20")
        val MONITORED_PACKAGES = stringSetPreferencesKey("monitored_packages")
        val GITHUB_UPDATE_REPO = stringPreferencesKey("github_update_repo")
    }

    val settingsFlow: Flow<UserSettings> = context.bassAiDataStore.data.map { prefs ->
        val rawPresetId = prefs[Keys.MANUAL_PRESET_ID] ?: -1L
        UserSettings(
            dspEnabled = prefs[Keys.DSP_ENABLED] ?: true,
            strictOfflineMode = prefs[Keys.STRICT_OFFLINE_MODE] ?: false,
            globalFallbackMode = prefs[Keys.GLOBAL_FALLBACK_MODE] ?: true,
            manualPresetId = rawPresetId.takeIf { it >= 0L },
            hasManualEqOverride = prefs[Keys.HAS_MANUAL_EQ_OVERRIDE] ?: false,
            manualBandsCsv = prefs[Keys.MANUAL_BANDS_CSV] ?: "",
            manualSubBassDb = (prefs[Keys.MANUAL_SUB_BASS_DB] ?: 0f).coerceIn(-12f, 12f),
            manualPunchDb = (prefs[Keys.MANUAL_PUNCH_DB] ?: 0f).coerceIn(-12f, 12f),
            selectedHardwareProfileId = prefs[Keys.HARDWARE_PROFILE_ID] ?: HardwareProfileIds.AUTO,
            extraBassDb = prefs[Keys.EXTRA_BASS_DB] ?: 2.0f,
            mbcEnabled = prefs[Keys.MBC_ENABLED] ?: true,
            limiterEnabled = prefs[Keys.LIMITER_ENABLED] ?: true,
            subsonicFilter25HzEnabled = prefs[Keys.SUBSONIC_FILTER_25HZ_ENABLED] ?: true,
            dynamicLoudnessEnabled = prefs[Keys.DYNAMIC_LOUDNESS_ENABLED] ?: true,
            smartStereoEnabled = prefs[Keys.SMART_STEREO_ENABLED] ?: true,
            stereoWidthPercent = (prefs[Keys.STEREO_WIDTH_PERCENT] ?: 50f).coerceIn(0f, 100f),
            autoVoiceClearModeEnabled = prefs[Keys.AUTO_VOICE_CLEAR_ENABLED] ?: true,
            callVoiceClarityEnabled = prefs[Keys.CALL_VOICE_CLARITY_ENABLED] ?: true,
            spotifyGainOffsetDb = prefs[Keys.SPOTIFY_GAIN_OFFSET_DB] ?: 0.0f,
            youtubeGainOffsetDb = prefs[Keys.YOUTUBE_GAIN_OFFSET_DB] ?: 0.0f,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            tileActionMode = prefs[Keys.TILE_ACTION_MODE] ?: UserSettings.TILE_MODE_TOGGLE_DSP,
            bluetoothVolumeMemoryEnabled = prefs[Keys.BT_VOLUME_MEMORY_ENABLED] ?: true,
            bluetoothMaxSafetyVolumePercent = (
                prefs[Keys.BT_MAX_SAFETY_VOLUME_PERCENT]
                    ?: UserSettings.DEFAULT_BT_MAX_SAFETY_VOLUME_PERCENT
                ).coerceIn(
                UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT,
                UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT
            ),
            bluetoothDeviceVolumes = decodeBluetoothVolumesMap(prefs[Keys.BT_DEVICE_VOLUMES_JSON]),
            autoBatterySaverBelow20Enabled = prefs[Keys.AUTO_BATTERY_SAVER_BELOW_20] ?: true,
            monitoredPackages = prefs[Keys.MONITORED_PACKAGES] ?: UserSettings.DEFAULT_MONITORED_PACKAGES,
            githubUpdateRepo = prefs[Keys.GITHUB_UPDATE_REPO] ?: UserSettings.DEFAULT_GITHUB_REPO
        )
    }

    suspend fun setDspEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.DSP_ENABLED] = enabled }
    }

    suspend fun setStrictOfflineMode(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.STRICT_OFFLINE_MODE] = enabled }
    }

    suspend fun setGlobalFallbackMode(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.GLOBAL_FALLBACK_MODE] = enabled }
    }

    suspend fun setManualPresetId(presetId: Long?) {
        context.bassAiDataStore.edit { it[Keys.MANUAL_PRESET_ID] = presetId ?: -1L }
    }

    suspend fun saveManualEqOverride(
        bandsCsv: String,
        subBassDb: Float,
        punchDb: Float
    ) {
        context.bassAiDataStore.edit {
            it[Keys.HAS_MANUAL_EQ_OVERRIDE] = true
            it[Keys.MANUAL_BANDS_CSV] = bandsCsv
            it[Keys.MANUAL_SUB_BASS_DB] = subBassDb.coerceIn(-12f, 12f)
            it[Keys.MANUAL_PUNCH_DB] = punchDb.coerceIn(-12f, 12f)
        }
    }

    suspend fun clearManualEqOverride() {
        context.bassAiDataStore.edit {
            it[Keys.HAS_MANUAL_EQ_OVERRIDE] = false
        }
    }

    suspend fun setHardwareProfileId(profileId: String) {
        context.bassAiDataStore.edit { it[Keys.HARDWARE_PROFILE_ID] = profileId }
    }

    suspend fun setExtraBassDb(db: Float) {
        context.bassAiDataStore.edit { it[Keys.EXTRA_BASS_DB] = db.coerceIn(0f, 8f) }
    }

    suspend fun setMbcEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.MBC_ENABLED] = enabled }
    }

    suspend fun setLimiterEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.LIMITER_ENABLED] = enabled }
    }

    suspend fun setSubsonicFilter25HzEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.SUBSONIC_FILTER_25HZ_ENABLED] = enabled }
    }

    suspend fun setDynamicLoudnessEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.DYNAMIC_LOUDNESS_ENABLED] = enabled }
    }

    suspend fun setSmartStereoEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.SMART_STEREO_ENABLED] = enabled }
    }

    suspend fun setStereoWidthPercent(percent: Float) {
        context.bassAiDataStore.edit { it[Keys.STEREO_WIDTH_PERCENT] = percent.coerceIn(0f, 100f) }
    }

    suspend fun setAutoVoiceClearModeEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.AUTO_VOICE_CLEAR_ENABLED] = enabled }
    }

    suspend fun setCallVoiceClarityEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.CALL_VOICE_CLARITY_ENABLED] = enabled }
    }

    suspend fun setSpotifyGainOffsetDb(db: Float) {
        context.bassAiDataStore.edit { it[Keys.SPOTIFY_GAIN_OFFSET_DB] = db.coerceIn(-6f, 6f) }
    }

    suspend fun setYoutubeGainOffsetDb(db: Float) {
        context.bassAiDataStore.edit { it[Keys.YOUTUBE_GAIN_OFFSET_DB] = db.coerceIn(-6f, 6f) }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.bassAiDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setTileActionMode(mode: String) {
        context.bassAiDataStore.edit { it[Keys.TILE_ACTION_MODE] = mode }
    }

    suspend fun setBluetoothVolumeMemoryEnabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.BT_VOLUME_MEMORY_ENABLED] = enabled }
    }

    suspend fun setBluetoothMaxSafetyVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(
            UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT,
            UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT
        )
        context.bassAiDataStore.edit { it[Keys.BT_MAX_SAFETY_VOLUME_PERCENT] = clamped }
    }

    suspend fun saveBluetoothDeviceVolume(deviceName: String, volumePercent: Int) {
        val key = normalizeBluetoothDeviceKey(deviceName) ?: return
        val clamped = volumePercent.coerceIn(0, 100)
        context.bassAiDataStore.edit { prefs ->
            val current = decodeBluetoothVolumesMap(prefs[Keys.BT_DEVICE_VOLUMES_JSON]).toMutableMap()
            if (current[key] == clamped) return@edit
            current[key] = clamped
            prefs[Keys.BT_DEVICE_VOLUMES_JSON] = encodeBluetoothVolumesMap(current)
        }
    }

    suspend fun removeBluetoothDeviceVolume(deviceKey: String) {
        context.bassAiDataStore.edit { prefs ->
            val current = decodeBluetoothVolumesMap(prefs[Keys.BT_DEVICE_VOLUMES_JSON]).toMutableMap()
            if (current.remove(deviceKey) != null) {
                prefs[Keys.BT_DEVICE_VOLUMES_JSON] = encodeBluetoothVolumesMap(current)
            }
        }
    }

    suspend fun clearBluetoothDeviceVolumes() {
        context.bassAiDataStore.edit { prefs ->
            prefs.remove(Keys.BT_DEVICE_VOLUMES_JSON)
        }
    }

    suspend fun setAutoBatterySaverBelow20Enabled(enabled: Boolean) {
        context.bassAiDataStore.edit { it[Keys.AUTO_BATTERY_SAVER_BELOW_20] = enabled }
    }

    suspend fun addMonitoredPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        context.bassAiDataStore.edit { prefs ->
            val current = prefs[Keys.MONITORED_PACKAGES] ?: UserSettings.DEFAULT_MONITORED_PACKAGES
            prefs[Keys.MONITORED_PACKAGES] = current + clean
        }
    }

    suspend fun removeMonitoredPackage(packageName: String) {
        context.bassAiDataStore.edit { prefs ->
            val current = prefs[Keys.MONITORED_PACKAGES] ?: UserSettings.DEFAULT_MONITORED_PACKAGES
            val updated = current - packageName
            prefs[Keys.MONITORED_PACKAGES] = updated.ifEmpty { UserSettings.DEFAULT_MONITORED_PACKAGES }
        }
    }

    suspend fun setGithubUpdateRepo(repo: String) {
        val clean = repo.trim().ifBlank { UserSettings.DEFAULT_GITHUB_REPO }
        context.bassAiDataStore.edit { it[Keys.GITHUB_UPDATE_REPO] = clean }
    }

    companion object {
        fun normalizeBluetoothDeviceKey(rawName: String?): String? {
            val clean = rawName?.trim().orEmpty()
            if (clean.isEmpty()) return null
            val lower = clean.lowercase()
            if (lower.contains("concede permiso") ||
                lower == "altavoz interno" ||
                lower == "altavoz del teléfono"
            ) {
                return null
            }
            return clean
        }

        private fun decodeBluetoothVolumesMap(rawJson: String?): Map<String, Int> {
            if (rawJson.isNullOrBlank()) return emptyMap()
            return try {
                val obj = JSONObject(rawJson)
                val result = LinkedHashMap<String, Int>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val vol = obj.optInt(key, -1)
                    if (key.isNotBlank() && vol in 0..100) {
                        result[key] = vol
                    }
                }
                result
            } catch (_: Exception) {
                emptyMap()
            }
        }

        private fun encodeBluetoothVolumesMap(map: Map<String, Int>): String {
            val obj = JSONObject()
            map.forEach { (k, v) ->
                if (k.isNotBlank()) {
                    obj.put(k, v.coerceIn(0, 100))
                }
            }
            return obj.toString()
        }
    }
}
