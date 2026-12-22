package com.example.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.ArtistProfileEntity
import com.example.data.local.EqPresetEntity
import com.example.data.local.HardwareProfileEntity
import com.example.data.local.SongClassificationEntity
import com.example.data.local.UserSettings
import com.example.data.model.HardwareProfileIds
import com.example.data.model.toBandsCsv
import com.example.dsp.AutoEqParser
import com.example.dsp.DspTelemetry
import com.example.dsp.PresetShareCodec
import com.example.dsp.SpectrumMeterState
import com.example.service.BassAiEngineHub
import com.example.service.LiveEngineState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "MainViewModel"

data class BassAiUiState(
    val liveState: LiveEngineState = LiveEngineState(),
    val dspTelemetry: DspTelemetry = DspTelemetry(),
    val settings: UserSettings = UserSettings(),
    val presets: List<EqPresetEntity> = emptyList(),
    val songs: List<SongClassificationEntity> = emptyList(),
    val artists: List<ArtistProfileEntity> = emptyList(),
    val hardwareProfiles: List<HardwareProfileEntity> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    init {
        BassAiEngineHub.ensureInitialized(application.applicationContext)
    }

    private val repository = BassAiEngineHub.repository
    private val preferences = BassAiEngineHub.preferencesRepository

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    val spectrumState: StateFlow<SpectrumMeterState> = BassAiEngineHub.spectrumState

    val uiState: StateFlow<BassAiUiState> = combine(
        combine(
            BassAiEngineHub.liveState,
            BassAiEngineHub.dspTelemetry,
            preferences.settingsFlow
        ) { live, telemetry, settings ->
            Triple(live, telemetry, settings)
        },
        combine(
            repository.presetsFlow,
            repository.songsFlow,
            repository.artistsFlow,
            repository.hardwareProfilesFlow
        ) { presets, songs, artists, hardware ->
            QuadData(presets, songs, artists, hardware)
        }
    ) { (live, telemetry, settings), data ->
        BassAiUiState(
            liveState = live,
            dspTelemetry = telemetry,
            settings = settings,
            presets = data.presets,
            songs = data.songs,
            artists = data.artists,
            hardwareProfiles = data.hardware
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BassAiUiState()
    )

    fun toggleDsp(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setDspEnabled(enabled)
        }
    }

    fun toggleStrictOfflineMode(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setStrictOfflineMode(enabled)
            _snackbarMessage.value = if (enabled) {
                "Modo Offline Estricto activado (0 uso de datos móviles)"
            } else {
                "Modo Híbrido activo (IA online solo para pistas nuevas)"
            }
        }
    }

    fun toggleGlobalFallbackMode(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setGlobalFallbackMode(enabled)
        }
    }

    fun toggleMbc(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setMbcEnabled(enabled)
        }
    }

    fun toggleLimiter(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setLimiterEnabled(enabled)
        }
    }

    fun toggleDynamicLoudness(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setDynamicLoudnessEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "Loudness Adaptativo (Fletcher-Munson) activado (+4 dB <35% · protege >75%)"
            } else {
                "Loudness Adaptativo (Fletcher-Munson) desactivado"
            }
        }
    }

    fun toggleSmartStereo(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setSmartStereoEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "Estéreo Inteligente activado (<120 Hz centrado · 2–8 kHz abierto en audífonos)"
            } else {
                "Estéreo Inteligente desactivado"
            }
        }
    }

    fun setSpotifyGainOffsetDb(db: Float) {
        viewModelScope.launch {
            preferences.setSpotifyGainOffsetDb(db)
        }
    }

    fun setYoutubeGainOffsetDb(db: Float) {
        viewModelScope.launch {
            preferences.setYoutubeGainOffsetDb(db)
        }
    }

    fun resetPerAppGainOffsets() {
        viewModelScope.launch {
            preferences.setSpotifyGainOffsetDb(0f)
            preferences.setYoutubeGainOffsetDb(0f)
            _snackbarMessage.value = "Ganancia de Spotify y YouTube restablecida a 0.0 dB"
        }
    }

    fun setVisualizerUiActive(active: Boolean) {
        BassAiEngineHub.setVisualizerUiActive(active)
    }

    fun onAudioPermissionChanged() {
        BassAiEngineHub.onAudioPermissionChanged()
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            preferences.setOnboardingCompleted(true)
        }
    }

    fun setTileActionMode(mode: String) {
        viewModelScope.launch {
            preferences.setTileActionMode(mode)
            _snackbarMessage.value = if (mode == UserSettings.TILE_MODE_CYCLE_PRESET) {
                "Mosaico rápido configurado para cambiar de perfil con un toque"
            } else {
                "Mosaico rápido configurado para activar/desactivar el DSP"
            }
        }
    }

    fun setExtraBassDb(db: Float) {
        viewModelScope.launch {
            preferences.setExtraBassDb(db)
        }
    }

    fun selectPreset(presetId: Long?) {
        BassAiEngineHub.applyManualPreset(presetId)
    }

    fun updateEqBand(bandIndex: Int, gainDb: Float) {
        BassAiEngineHub.updateLiveBand(bandIndex, gainDb)
    }

    fun updateSubBassKnob(gainDb: Float) {
        BassAiEngineHub.updateSubBassKnob(gainDb)
    }

    fun updatePunchKnob(gainDb: Float) {
        BassAiEngineHub.updatePunchKnob(gainDb)
    }

    fun setMomentaryBypass(bypassed: Boolean) {
        BassAiEngineHub.setMomentaryBypass(bypassed)
    }

    fun resetEqFlat() {
        BassAiEngineHub.resetFlatBands()
        _snackbarMessage.value = "Ecualizador restablecido a plano (0 dB)"
    }

    fun saveCurrentAsPreset(name: String, description: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val current = uiState.value
        viewModelScope.launch {
            val newId = repository.savePreset(
                EqPresetEntity(
                    name = cleanName,
                    description = description.trim().ifBlank { "Perfil personalizado de 10 bandas" },
                    bandsCsv = current.liveState.currentUserBandsDb.toBandsCsv(),
                    extraBassDb = current.settings.extraBassDb,
                    preAmpOffsetDb = current.liveState.currentPreAmpOffsetDb,
                    mbcEnabled = current.settings.mbcEnabled,
                    isSystemPreset = false,
                    isFavoriteDefault = false
                )
            )
            BassAiEngineHub.applyManualPreset(newId)
            _snackbarMessage.value = "Perfil '$cleanName' guardado en Room"
        }
    }

    fun deletePreset(id: Long) {
        viewModelScope.launch {
            if (uiState.value.settings.manualPresetId == id) {
                preferences.setManualPresetId(null)
            }
            repository.deletePreset(id)
            _snackbarMessage.value = "Perfil eliminado"
        }
    }

    fun setFavoritePreset(id: Long) {
        viewModelScope.launch {
            repository.setFavoritePreset(id)
            _snackbarMessage.value = "Perfil favorito offline actualizado"
        }
    }

    fun selectHardwareProfile(profileId: String) {
        viewModelScope.launch {
            preferences.setHardwareProfileId(profileId)
        }
    }

    fun updateHardwareProfile(profile: HardwareProfileEntity) {
        viewModelScope.launch {
            repository.updateHardwareProfile(profile)
            _snackbarMessage.value = "Perfil de hardware '${profile.name}' actualizado"
        }
    }

    fun deleteHardwareProfile(profileId: String) {
        if (!profileId.startsWith("AUTOEQ_")) return
        viewModelScope.launch {
            if (uiState.value.settings.selectedHardwareProfileId == profileId) {
                preferences.setHardwareProfileId(HardwareProfileIds.AUTO)
            }
            repository.deleteHardwareProfile(profileId)
            _snackbarMessage.value = "Perfil AutoEQ eliminado"
        }
    }

    fun importAutoEqFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val displayName = withContext(Dispatchers.IO) {
                    queryDisplayName(context, uri)
                }
                val rawText = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: throw IllegalStateException("No se pudo leer el archivo .txt seleccionado")
                }
                val parsed = AutoEqParser.parse(rawText, displayName)
                val entity = AutoEqParser.toHardwareProfileEntity(parsed)
                repository.updateHardwareProfile(entity)
                preferences.setHardwareProfileId(entity.id)
                _snackbarMessage.value = String.format(
                    java.util.Locale.US,
                    "AutoEQ '%s' importado (%d pts · Pre-amp %.1f dB)",
                    parsed.profileName,
                    parsed.parsedPointCount,
                    parsed.preAmpDb
                )
            } catch (e: Exception) {
                Log.e(TAG, "AutoEQ import failed", e)
                _snackbarMessage.value = "Error al importar AutoEQ: ${e.localizedMessage ?: "formato no reconocido"}"
            }
        }
    }

    fun importPresetFromClipboard(context: Context) {
        viewModelScope.launch {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clipText = clipboard?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
                    ?.trim()
                    .orEmpty()

                if (clipText.isBlank()) {
                    _snackbarMessage.value = "El portapapeles está vacío. Copia una curva AutoEQ o un código BASSAI_V1."
                    return@launch
                }

                // 1. Check compact BASSAI_V1 share string first
                val compactPreset = PresetShareCodec.tryDecode(clipText)
                if (compactPreset != null) {
                    val newId = repository.savePreset(compactPreset)
                    BassAiEngineHub.applyManualPreset(newId)
                    _snackbarMessage.value = String.format(
                        java.util.Locale.US,
                        "Preset '%s' importado (Pre-amp %.1f dB) y guardado en Room",
                        compactPreset.name,
                        compactPreset.preAmpOffsetDb
                    )
                    return@launch
                }

                // 2. Parse standard AutoEQ text (Preamp: + Filter N: ON PK Fc ... Gain ... Q ... or GraphicEQ:)
                val parsed = AutoEqParser.parse(clipText, fileNameHint = null)
                val entity = AutoEqParser.toEqPresetEntity(parsed)
                val newId = repository.savePreset(entity)
                BassAiEngineHub.applyManualPreset(newId)
                _snackbarMessage.value = String.format(
                    java.util.Locale.US,
                    "Preset '%s' creado desde portapapeles (%d filtros · Pre-amp %.1f dB)",
                    entity.name,
                    parsed.parsedPointCount,
                    parsed.preAmpDb
                )
            } catch (e: Exception) {
                Log.w(TAG, "Clipboard preset import failed", e)
                _snackbarMessage.value = e.localizedMessage
                    ?: "No se detectó una curva AutoEQ ni un código BASSAI_V1 válido en el portapapeles"
            }
        }
    }

    fun sharePresetToClipboard(context: Context, preset: EqPresetEntity) {
        try {
            val encoded = PresetShareCodec.encode(preset)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("BassAI EQ Preset", encoded))
            _snackbarMessage.value = "Preset '${preset.name}' copiado al portapapeles (BASSAI_V1)"
        } catch (e: Exception) {
            Log.w(TAG, "Failed copying preset to clipboard", e)
            _snackbarMessage.value = "No se pudo copiar el preset al portapapeles"
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            } ?: uri.lastPathSegment
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    fun analyzeTrack(title: String, artist: String, sourceAppName: String? = null) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            _snackbarMessage.value = "Escribe al menos el título de la canción o video"
            return
        }
        viewModelScope.launch {
            // Switch to Auto Hybrid if currently pinned to manual so the user immediately sees the analysis result
            if (uiState.value.settings.manualPresetId != null) {
                preferences.setManualPresetId(null)
            }
            BassAiEngineHub.analyzeAndApplyTrack(
                title = cleanTitle,
                artist = artist.trim(),
                sourceAppName = sourceAppName
            )
        }
    }

    fun handleSharedText(sharedText: String) {
        val cleaned = sharedText
            .replace(Regex("https?://\\S+"), "")
            .replace("Escucha ", "", ignoreCase = true)
            .replace("en Spotify", "", ignoreCase = true)
            .replace("on Spotify", "", ignoreCase = true)
            .trim()
        if (cleaned.isEmpty()) return

        val sourceApp = when {
            sharedText.contains("spotify", ignoreCase = true) -> "Spotify"
            sharedText.contains("youtu", ignoreCase = true) -> "YouTube"
            else -> "Compartido"
        }

        val separators = listOf(" - ", " – ", " — ", " de ", " by ")
        var parsedTitle = cleaned
        var parsedArtist = ""
        for (sep in separators) {
            if (cleaned.contains(sep)) {
                val parts = cleaned.split(sep, limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    if (sep == " de " || sep == " by ") {
                        parsedTitle = parts[0].trim()
                        parsedArtist = parts[1].trim()
                    } else {
                        parsedArtist = parts[0].trim()
                        parsedTitle = parts[1].trim()
                    }
                    break
                }
            }
        }
        analyzeTrack(title = parsedTitle, artist = parsedArtist, sourceAppName = sourceApp)
    }

    fun deleteSong(songKey: String) {
        viewModelScope.launch {
            repository.deleteSong(songKey)
            _snackbarMessage.value = "Canción eliminada de la memoria offline"
        }
    }

    fun deleteArtist(artistKey: String) {
        viewModelScope.launch {
            repository.deleteArtist(artistKey)
            _snackbarMessage.value = "Artista eliminado del historial local"
        }
    }

    fun addMonitoredPackage(packageName: String) {
        val clean = packageName.trim()
        if (!clean.contains(".")) {
            _snackbarMessage.value = "Ingresa un paquete válido (ej. com.aspiro.tidal)"
            return
        }
        viewModelScope.launch {
            preferences.addMonitoredPackage(clean)
            _snackbarMessage.value = "App agregada al filtro: $clean"
        }
    }

    fun removeMonitoredPackage(packageName: String) {
        viewModelScope.launch {
            preferences.removeMonitoredPackage(packageName)
        }
    }

    fun refreshBluetooth() {
        BassAiEngineHub.refreshBluetoothDevices()
        _snackbarMessage.value = "Salidas de audio y Bluetooth actualizadas"
    }

    fun exportBackupToUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val json = withContext(Dispatchers.IO) { repository.exportBackupJson() }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("No se pudo abrir el archivo de destino")
                }
                _snackbarMessage.value = "Respaldo JSON exportado correctamente"
            } catch (e: Exception) {
                Log.e(TAG, "Backup export failed", e)
                _snackbarMessage.value = "Error al exportar JSON: ${e.localizedMessage}"
            }
        }
    }

    fun importBackupFromUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: throw IllegalStateException("No se pudo leer el archivo seleccionado")
                }
                val summary = withContext(Dispatchers.IO) {
                    repository.importBackupJson(json)
                }
                _snackbarMessage.value =
                    "Importado: ${summary.presetsImported} perfiles, ${summary.songsImported} canciones y ${summary.artistsImported} artistas"
            } catch (e: Exception) {
                Log.e(TAG, "Backup import failed", e)
                _snackbarMessage.value = "Error al importar JSON: ${e.localizedMessage}"
            }
        }
    }

    fun clearAiError() {
        BassAiEngineHub.clearAiError()
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }
}

private data class QuadData(
    val presets: List<EqPresetEntity>,
    val songs: List<SongClassificationEntity>,
    val artists: List<ArtistProfileEntity>,
    val hardware: List<HardwareProfileEntity>
)
