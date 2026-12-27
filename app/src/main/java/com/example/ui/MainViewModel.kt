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
import com.example.BuildConfig
import com.example.data.local.ArtistProfileEntity
import com.example.data.local.EqPresetEntity
import com.example.data.local.HardwareProfileEntity
import com.example.data.local.SongClassificationEntity
import com.example.data.local.UserSettings
import com.example.data.model.HardwareProfileIds
import com.example.data.model.toBandsCsv
import com.example.dsp.AudioDspManager
import com.example.dsp.AutoEqParser
import com.example.dsp.DspTelemetry
import com.example.dsp.PresetShareCodec
import com.example.dsp.SpectrumMeterState
import com.example.dsp.ToneCalibrationState
import com.example.service.BassAiEngineHub
import com.example.service.BassAiQuickTileService
import com.example.service.LiveEngineState
import com.example.updater.AppUpdateState
import com.example.updater.AppUpdater
import com.example.updater.InstallLaunchOutcome
import com.example.updater.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "MainViewModel"
private const val SLIDER_PERSIST_DEBOUNCE_MS = 350L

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

    private val _updateState = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val updateState: StateFlow<AppUpdateState> = _updateState.asStateFlow()

    private var extraBassPersistJob: Job? = null
    private var stereoWidthPersistJob: Job? = null
    private var balancePersistJob: Job? = null
    private var spotifyGainPersistJob: Job? = null
    private var youtubeGainPersistJob: Job? = null

    val spectrumState: StateFlow<SpectrumMeterState> = BassAiEngineHub.spectrumState
    val toneCalibrationState: StateFlow<ToneCalibrationState> = BassAiEngineHub.toneCalibrationState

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

    fun toggleSubsonicFilter25Hz(enabled: Boolean) {
        BassAiEngineHub.setSubsonicFilter25HzLive(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setSubsonicFilter25HzEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "🛡️ Filtro Subsónico (<25 Hz) activado · Bajos más limpios y sin vibración sucia"
            } else {
                "Filtro Subsónico (<25 Hz) desactivado"
            }
        }
    }

    fun selectCalibrationFrequency(frequencyHz: Int) {
        BassAiEngineHub.toneCalibrator.selectFrequency(frequencyHz)
    }

    fun playCalibrationTone(frequencyHz: Int) {
        BassAiEngineHub.toneCalibrator.playTone(frequencyHz = frequencyHz)
    }

    fun stopCalibrationTone() {
        BassAiEngineHub.toneCalibrator.stop()
    }

    fun toggleDynamicLoudness(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setDynamicLoudnessEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "Loudness Dinámico activado (+2.5 dB <45% · 0 dB 45–75% · atenuación suave >75%)"
            } else {
                "Loudness Dinámico (Fletcher-Munson) desactivado"
            }
        }
    }

    fun toggleSmartStereo(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setSmartStereoEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "Estéreo 3D Inteligente activado (<120 Hz centrado · 2–8 kHz abierto en audífonos)"
            } else {
                "Estéreo 3D Inteligente desactivado"
            }
        }
    }

    fun setStereoWidthPercent(percent: Float) {
        val clamped = percent.coerceIn(0f, 100f)
        BassAiEngineHub.updateStereoWidthLive(clamped)
        stereoWidthPersistJob?.cancel()
        stereoWidthPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(SLIDER_PERSIST_DEBOUNCE_MS)
            preferences.setStereoWidthPercent(clamped)
        }
    }

    fun commitStereoWidthPercent(percent: Float) {
        val clamped = percent.coerceIn(0f, 100f)
        stereoWidthPersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setStereoWidthPercent(clamped)
        }
    }

    private fun resolveActiveHardwareProfileIdForBalance(): String {
        val state = uiState.value
        return state.liveState.activeHardwareProfile?.id
            ?: if (state.settings.selectedHardwareProfileId != HardwareProfileIds.AUTO) {
                state.settings.selectedHardwareProfileId
            } else {
                state.liveState.connectedDevice.matchedHardwareProfileId
            }
    }

    fun setStereoBalanceDb(db: Float) {
        val snapped = AudioDspManager.snapBalanceDb(db)
        BassAiEngineHub.updateBalanceLive(snapped)
        val profileId = resolveActiveHardwareProfileIdForBalance()
        balancePersistJob?.cancel()
        balancePersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(SLIDER_PERSIST_DEBOUNCE_MS)
            repository.updateHardwareProfileBalance(profileId, snapped)
        }
    }

    fun commitStereoBalanceDb(db: Float) {
        val snapped = AudioDspManager.snapBalanceDb(db)
        BassAiEngineHub.updateBalanceLive(snapped)
        val profileId = resolveActiveHardwareProfileIdForBalance()
        balancePersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateHardwareProfileBalance(profileId, snapped)
        }
    }

    fun resetStereoBalance() {
        BassAiEngineHub.updateBalanceLive(0f)
        val profileId = resolveActiveHardwareProfileIdForBalance()
        val profileName = uiState.value.liveState.activeHardwareProfile?.name ?: "perfil activo"
        balancePersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateHardwareProfileBalance(profileId, 0f)
            _snackbarMessage.value = "Balance L/R centrado en 0.0 dB ($profileName)"
        }
    }

    fun toggleAutoVoiceClearMode(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setAutoVoiceClearModeEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "🎙️ Modo Voz Clara Automático activado (detecta podcasts y videos hablados)"
            } else {
                "Modo Voz Clara Automático desactivado · Perfil Bluetooth restaurado"
            }
        }
    }

    fun toggleCallVoiceClarity(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setCallVoiceClarityEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "📞 Claridad de Voz en Llamadas (Auto) activado · Atenúa <150 Hz y realza 1.5–3.5 kHz en llamadas"
            } else {
                "Claridad de Voz en Llamadas desactivado · Perfil musical conservado"
            }
        }
    }

    fun setSpotifyGainOffsetDb(db: Float) {
        val clamped = db.coerceIn(-6f, 6f)
        BassAiEngineHub.updatePerAppGainLive(isSpotify = true, db = clamped)
        spotifyGainPersistJob?.cancel()
        spotifyGainPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(SLIDER_PERSIST_DEBOUNCE_MS)
            preferences.setSpotifyGainOffsetDb(clamped)
        }
    }

    fun commitSpotifyGainOffsetDb(db: Float) {
        val clamped = db.coerceIn(-6f, 6f)
        spotifyGainPersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setSpotifyGainOffsetDb(clamped)
        }
    }

    fun setYoutubeGainOffsetDb(db: Float) {
        val clamped = db.coerceIn(-6f, 6f)
        BassAiEngineHub.updatePerAppGainLive(isSpotify = false, db = clamped)
        youtubeGainPersistJob?.cancel()
        youtubeGainPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(SLIDER_PERSIST_DEBOUNCE_MS)
            preferences.setYoutubeGainOffsetDb(clamped)
        }
    }

    fun commitYoutubeGainOffsetDb(db: Float) {
        val clamped = db.coerceIn(-6f, 6f)
        youtubeGainPersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setYoutubeGainOffsetDb(clamped)
        }
    }

    fun resetPerAppGainOffsets() {
        spotifyGainPersistJob?.cancel()
        youtubeGainPersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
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

    fun onAppResumed() {
        BassAiEngineHub.onAppResumed()
    }

    fun retryOnlineConnection() {
        val feedback = BassAiEngineHub.retryOnlineConnection()
        _snackbarMessage.value = feedback
    }

    fun completeOnboarding() {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setOnboardingCompleted(true)
        }
    }

    fun setTileActionMode(mode: String) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setTileActionMode(mode)
            _snackbarMessage.value = if (mode == UserSettings.TILE_MODE_CYCLE_PRESET) {
                "Mosaico rápido configurado para ciclar perfiles guardados con un toque"
            } else {
                "Mosaico rápido configurado para alternar Activo / Bypass"
            }
        }
    }

    fun requestPinQuickSettingsTile(context: Context) {
        BassAiQuickTileService.requestPinTile(context) { message ->
            _snackbarMessage.value = message
        }
    }

    fun toggleBluetoothVolumeMemory(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setBluetoothVolumeMemoryEnabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "Memoria automática de volumen Bluetooth activada (límite ${uiState.value.settings.bluetoothMaxSafetyVolumePercent}%)"
            } else {
                "Memoria automática de volumen Bluetooth desactivada"
            }
        }
    }

    fun setBluetoothMaxSafetyVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(
            UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT,
            UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT
        )
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setBluetoothMaxSafetyVolumePercent(clamped)
            BassAiEngineHub.enforceBluetoothSafetyCapNow(clamped)
        }
    }

    fun removeBluetoothDeviceVolume(deviceKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.removeBluetoothDeviceVolume(deviceKey)
            _snackbarMessage.value = "Volumen guardado de '$deviceKey' eliminado"
        }
    }

    fun clearBluetoothDeviceVolumes() {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.clearBluetoothDeviceVolumes()
            _snackbarMessage.value = "Memoria de volumen Bluetooth restablecida"
        }
    }

    fun toggleAutoBatterySaverBelow20(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setAutoBatterySaverBelow20Enabled(enabled)
            _snackbarMessage.value = if (enabled) {
                "🌿 Ahorro de Batería Automático (< 20%) activado · Pausa RTA y análisis bajo 20%"
            } else {
                "Ahorro de Batería Automático (< 20%) desactivado"
            }
        }
    }

    fun setExtraBassDb(db: Float) {
        val clamped = db.coerceIn(0f, 8f)
        BassAiEngineHub.updateExtraBassLive(clamped)
        extraBassPersistJob?.cancel()
        extraBassPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(SLIDER_PERSIST_DEBOUNCE_MS)
            preferences.setExtraBassDb(clamped)
        }
    }

    fun commitExtraBassDb(db: Float) {
        val clamped = db.coerceIn(0f, 8f)
        extraBassPersistJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setExtraBassDb(clamped)
        }
    }

    fun selectPreset(presetId: Long?) {
        BassAiEngineHub.applyManualPreset(presetId)
        if (presetId == null) {
            _snackbarMessage.value = "🤖 Auto Híbrido activado · Se adaptará automáticamente a cada canción"
        }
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

    fun commitInteractiveDspChanges() {
        BassAiEngineHub.commitInteractiveDspChanges()
    }

    fun setMomentaryBypass(bypassed: Boolean) {
        BassAiEngineHub.setMomentaryBypass(bypassed)
    }

    fun resetEqFlat() {
        BassAiEngineHub.resetFlatBands()
        _snackbarMessage.value = "🔄 Plano (0.0 dB) aplicado · Bandas, Sub-Bass y Punch en 0.0 dB"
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
                val (parsed, entity) = withContext(Dispatchers.IO) {
                    val displayName = queryDisplayName(context, uri)
                    val rawText = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: throw IllegalStateException("No se pudo leer el archivo .txt seleccionado")
                    val parsedCurve = AutoEqParser.parse(rawText, displayName)
                    val hwEntity = AutoEqParser.toHardwareProfileEntity(parsedCurve)
                    repository.updateHardwareProfile(hwEntity)
                    preferences.setHardwareProfileId(hwEntity.id)
                    parsedCurve to hwEntity
                }
                _snackbarMessage.value = String.format(
                    java.util.Locale.US,
                    "AutoEQ '%s' importado (%d pts · Pre-amp %.1f dB)",
                    parsed.profileName,
                    parsed.parsedPointCount,
                    entity.basePreAmpDb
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

                // Parse & persist strictly on Dispatchers.IO
                val resultMsg = withContext(Dispatchers.IO) {
                    val compactPreset = PresetShareCodec.tryDecode(clipText)
                    if (compactPreset != null) {
                        val newId = repository.savePreset(compactPreset)
                        BassAiEngineHub.applyManualPreset(newId)
                        return@withContext String.format(
                            java.util.Locale.US,
                            "Preset '%s' importado (Pre-amp %.1f dB) y guardado en Room",
                            compactPreset.name,
                            compactPreset.preAmpOffsetDb
                        )
                    }

                    val parsed = AutoEqParser.parse(clipText, fileNameHint = null)
                    val entity = AutoEqParser.toEqPresetEntity(parsed)
                    val newId = repository.savePreset(entity)
                    BassAiEngineHub.applyManualPreset(newId)
                    String.format(
                        java.util.Locale.US,
                        "Preset '%s' creado desde portapapeles (%d filtros · Pre-amp %.1f dB)",
                        entity.name,
                        parsed.parsedPointCount,
                        parsed.preAmpDb
                    )
                }
                _snackbarMessage.value = resultMsg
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
            BassAiEngineHub.clearManualOverrideForAiAnalysis()
            if (uiState.value.settings.hasManualEqOverride) {
                preferences.clearManualEqOverride()
            }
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

    fun saveGithubUpdateRepo(repoInput: String) {
        val normalized = AppUpdater.normalizeRepositorySlug(repoInput)
        if (normalized.isEmpty()) {
            _snackbarMessage.value = "Usa el formato usuario/repositorio (ej. neka160925-code/EQU)"
            return
        }
        viewModelScope.launch {
            preferences.setGithubUpdateRepo(normalized)
            _updateState.value = AppUpdateState.Idle
            _snackbarMessage.value = "Repositorio de actualizaciones guardado: $normalized"
        }
    }

    fun checkForAppUpdate(repoOverride: String? = null) {
        val repo = repoOverride?.takeIf { it.isNotBlank() } ?: uiState.value.settings.githubUpdateRepo
        viewModelScope.launch {
            _updateState.value = AppUpdateState.Checking
            val result = AppUpdater.fetchLatestRelease(repo)
            result.fold(
                onSuccess = { release ->
                    val current = BuildConfig.VERSION_NAME
                    if (AppUpdater.isRemoteVersionNewer(release.tagName, current)) {
                        _updateState.value = AppUpdateState.UpdateAvailable(
                            release = release,
                            currentVersion = current
                        )
                    } else {
                        _updateState.value = AppUpdateState.UpToDate(
                            currentVersion = current,
                            latestVersion = release.tagName
                        )
                    }
                },
                onFailure = { error ->
                    _updateState.value = AppUpdateState.Error(
                        error.localizedMessage ?: "No se pudo comprobar actualizaciones"
                    )
                }
            )
        }
    }

    fun downloadAndInstallUpdate(context: Context, release: ReleaseInfo) {
        viewModelScope.launch {
            _updateState.value = AppUpdateState.Downloading(
                release = release,
                progress = 0f,
                downloadedBytes = 0L,
                totalBytes = release.apkSizeBytes
            )
            val result = AppUpdater.downloadApkToCache(context, release) { progress, downloaded, total ->
                _updateState.value = AppUpdateState.Downloading(
                    release = release,
                    progress = progress,
                    downloadedBytes = downloaded,
                    totalBytes = total
                )
            }
            result.fold(
                onSuccess = { apkFile ->
                    launchDownloadedApk(context, release, apkFile)
                },
                onFailure = { error ->
                    _updateState.value = AppUpdateState.Error(
                        error.localizedMessage ?: "Error al descargar el APK"
                    )
                }
            )
        }
    }

    fun installDownloadedUpdate(context: Context) {
        val current = _updateState.value as? AppUpdateState.ReadyToInstall ?: return
        launchDownloadedApk(context, current.release, current.apkFile)
    }

    private fun launchDownloadedApk(context: Context, release: ReleaseInfo, apkFile: java.io.File) {
        when (AppUpdater.launchApkInstaller(context, apkFile)) {
            InstallLaunchOutcome.LAUNCHED_INSTALLER -> {
                _updateState.value = AppUpdateState.ReadyToInstall(
                    release = release,
                    apkFile = apkFile,
                    waitingForInstallPermission = false
                )
            }
            InstallLaunchOutcome.OPENED_UNKNOWN_SOURCES_SETTINGS -> {
                _updateState.value = AppUpdateState.ReadyToInstall(
                    release = release,
                    apkFile = apkFile,
                    waitingForInstallPermission = true
                )
                _snackbarMessage.value = "Activa 'Permitir de esta fuente' y vuelve para tocar Instalar APK"
            }
            InstallLaunchOutcome.FAILED -> {
                _updateState.value = AppUpdateState.Error(
                    "No se pudo abrir el instalador de Android para el APK descargado."
                )
            }
        }
    }

    fun clearAiError() {
        BassAiEngineHub.clearAiError()
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        BassAiEngineHub.toneCalibrator.stop()
        super.onCleared()
    }
}

private data class QuadData(
    val presets: List<EqPresetEntity>,
    val songs: List<SongClassificationEntity>,
    val artists: List<ArtistProfileEntity>,
    val hardware: List<HardwareProfileEntity>
)
