package com.example.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.audiofx.AudioEffect
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.ai.GeminiTrackClassifier
import com.example.data.local.AppDatabase
import com.example.data.local.HardwareProfileEntity
import com.example.data.local.UserPreferencesRepository
import com.example.data.local.UserSettings
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.data.model.HardwareProfileIds
import com.example.data.model.normalizeSongKey
import com.example.data.model.parseBandsCsv
import com.example.data.model.toBandsCsv
import com.example.data.repository.BassAiRepository
import com.example.dsp.AudioDspManager
import com.example.dsp.AudioSessionReceiver
import com.example.dsp.AudioTransportType
import com.example.dsp.AudioVisualizerEngine
import com.example.dsp.BassToneCalibrator
import com.example.dsp.BatteryPowerState
import com.example.dsp.BatterySaverMonitor
import com.example.dsp.BluetoothAudioDetector
import com.example.dsp.CallAudioModeState
import com.example.dsp.CallVoiceModeMonitor
import com.example.dsp.ConnectedAudioDevice
import com.example.dsp.DspTargetProfile
import com.example.dsp.DspTelemetry
import com.example.dsp.LoudnessState
import com.example.dsp.SpectrumMeterState
import com.example.dsp.SystemAudioEffectDetector
import com.example.dsp.ToneCalibrationState
import com.example.dsp.VolumeLoudnessMonitor
import com.example.widget.BassAiAppWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val TAG = "MediaMonitorService"

data class LiveEngineState(
    val detectedAppPackage: String? = null,
    val detectedAppLabel: String = "Sin sesión activa",
    val activeAudioSessionId: Int = -1,
    val isGlobalFallbackActive: Boolean = false,
    val connectedDevice: ConnectedAudioDevice = ConnectedAudioDevice(),
    val activeHardwareProfile: HardwareProfileEntity? = null,
    val currentTrackTitle: String = "",
    val currentTrackArtist: String = "",
    val albumArtBitmap: Bitmap? = null,
    val decisionSource: DecisionSource = DecisionSource.MANUAL_PRESET,
    val activeProfileLabel: String = "Bajos Extremos",
    val activeCategory: EqCategory? = null,
    val decisionReason: String = "Activa el acceso a notificaciones para detectar Spotify y YouTube automáticamente.",
    val currentUserBandsDb: List<Float> = listOf(7.0f, 6.0f, 3.2f, 0.4f, -1.2f, -0.4f, 0.8f, 1.5f, 1.2f, 0.8f),
    val currentPreAmpOffsetDb: Float = 0f,
    val isAutoVoiceClearActive: Boolean = false,
    val isCallVoiceClarityActive: Boolean = false,
    val isMessagingVoiceNoteActive: Boolean = false,
    val activeVoiceNoteAppName: String = "",
    val isAnalyzingAi: Boolean = false,
    val analyzingTrackTitle: String = "",
    val aiErrorMessage: String? = null,
    val isOnline: Boolean = false,
    val networkTransportLabel: String = "Comprobando red...",
    val networkValidationNote: String = "Esperando lectura de red",
    val lastNetworkDiagnostic: AiNetworkDiagnostic = AiNetworkDiagnostic(),
    val isRetryingConnection: Boolean = false,
    val isNotificationAccessGranted: Boolean = false,
    val isServiceRunning: Boolean = false,
    val detectedSystemAudioEffects: List<String> = emptyList(),
    val batteryPercent: Int = 100,
    val isBatteryCharging: Boolean = false,
    val isSmartBatteryEcoActive: Boolean = false,
    val lastRestoredBtVolumeNote: String? = null,
    val recentHybridAnalyses: List<RecentHybridTrackAnalysis> = emptyList(),
    val preGainTrimDb: Float = 0f,
    val autoHeadroomTrimEnabled: Boolean = true,
    val showLimiterDebugDiagnostics: Boolean = false
)

data class RecentHybridTrackAnalysis(
    val songKey: String,
    val title: String,
    val artist: String,
    val appliedLabel: String,
    val source: DecisionSource,
    val category: EqCategory?,
    val bandsDb: List<Float>,
    val subBassDb: Float,
    val punchDb: Float,
    val reasonEs: String,
    val analyzedAtMs: Long = System.currentTimeMillis()
)

private data class MusicProfileSnapshot(
    val userBandsDb: List<Float>,
    val preAmpOffsetDb: Float,
    val activeProfileLabel: String,
    val decisionSource: DecisionSource,
    val activeCategory: EqCategory?,
    val decisionReason: String
)

private data class TrackMetadataContext(
    val title: String,
    val artist: String,
    val album: String = "",
    val genre: String = "",
    val packageName: String? = null,
    val durationMs: Long = 0L
)

/**
 * Process-wide hub coordinating AudioDspManager, BluetoothAudioDetector,
 * AudioSessionReceiver, MediaMonitorService (NotificationListenerService + MediaSessionManager),
 * Room cache, and Firebase AI Logic.
 */
object BassAiEngineHub {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var initialized = false

    private lateinit var appContext: Context
    lateinit var repository: BassAiRepository
        private set
    lateinit var preferencesRepository: UserPreferencesRepository
        private set
    lateinit var dspManager: AudioDspManager
        private set
    lateinit var visualizerEngine: AudioVisualizerEngine
        private set
    lateinit var bluetoothDetector: BluetoothAudioDetector
        private set
    lateinit var loudnessMonitor: VolumeLoudnessMonitor
        private set
    lateinit var callModeMonitor: CallVoiceModeMonitor
        private set
    lateinit var batterySaverMonitor: BatterySaverMonitor
        private set
    lateinit var networkMonitor: NetworkConnectivityMonitor
        private set
    lateinit var decisionEngine: HybridDecisionEngine
        private set

    val toneCalibrator: BassToneCalibrator = BassToneCalibrator()

    private val _liveState = MutableStateFlow(LiveEngineState())
    val liveState: StateFlow<LiveEngineState> = _liveState.asStateFlow()

    val dspTelemetry: StateFlow<DspTelemetry>
        get() = dspManager.telemetry

    val spectrumState: StateFlow<SpectrumMeterState>
        get() = visualizerEngine.state

    val toneCalibrationState: StateFlow<ToneCalibrationState>
        get() = toneCalibrator.state

    @Volatile
    var latestSettings: UserSettings = UserSettings()
        private set

    @Volatile
    private var latestLoudness: LoudnessState = LoudnessState()

    @Volatile
    private var latestCallState: CallAudioModeState = CallAudioModeState()

    @Volatile
    private var latestBatteryState: BatteryPowerState = BatteryPowerState()

    @Volatile
    private var suppressBtVolumeSaveUntilMs: Long = 0L

    private var btVolumeSaveJob: Job? = null
    private var btVolumeRestoreJob: Job? = null

    @Volatile
    private var liveExtraBassOverrideDb: Float? = null
    @Volatile
    private var liveStereoWidthOverridePercent: Float? = null
    @Volatile
    private var liveBalanceOverrideDb: Float? = null
    @Volatile
    private var liveSpotifyGainOverrideDb: Float? = null
    @Volatile
    private var liveYoutubeGainOverrideDb: Float? = null
    @Volatile
    private var manualEqOverrideLock: Boolean = false
    private var manualEqPersistJob: Job? = null
    private var debouncedSyncJob: Job? = null

    @Volatile
    private var savedMusicSnapshot: MusicProfileSnapshot? = null
    @Volatile
    private var savedCallMusicSnapshot: MusicProfileSnapshot? = null
    @Volatile
    private var lastTrackContext: TrackMetadataContext? = null

    val MESSAGING_VOICE_NOTE_PACKAGES: Set<String> = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.facebook.orca"
    )

    private val VOICE_CLEAR_CURVE_DB: List<Float> =
        listOf(-4.5f, -3.0f, -1.5f, 0.5f, 2.2f, 3.8f, 4.5f, 3.0f, 0.5f, -1.5f)

    // Vocal intelligibility curve for calls & voice notes: attenuates <150 Hz rumble and gently lifts 1.5 kHz - 3.5 kHz
    private val CALL_VOICE_CLARITY_CURVE_DB: List<Float> =
        listOf(-8.0f, -6.5f, -4.5f, -1.5f, 0.5f, 2.2f, 4.2f, 3.2f, -1.0f, -3.0f)

    private var hardwareProfilesCache: List<HardwareProfileEntity> = emptyList()
    private val openAppSessions = LinkedHashMap<Int, String>() // sessionId -> packageName
    private val openMessagingSessions = LinkedHashMap<Int, String>() // sessionId -> messaging packageName
    private val activeMessagingVoiceApps = LinkedHashSet<String>()
    private var previousConnectedDevice: ConnectedAudioDevice? = null
    @Volatile
    private var lastAutoProcessedTrackKey: String? = null
    @Volatile
    private var pendingDebouncedTrackKey: String? = null
    private var trackMetadataDebounceJob: Job? = null
    private var trackAnalysisJob: Job? = null
    const val TRACK_METADATA_DEBOUNCE_MS: Long = 1_500L
    private val processSessionReceiver = AudioSessionReceiver()
    private var processReceiverRegistered = false
    private var playbackCallbackRegistered = false

    private val audioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            if (initialized) {
                callModeMonitor.checkCurrentModeNow()
            }
            val mediaActive = configs.orEmpty().any { cfg ->
                cfg.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
            }
            if (mediaActive) {
                scope.launch {
                    ensureSessionContinuityOnPlaybackChange()
                }
            }
        }
    }

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            val db = AppDatabase.getInstance(appContext)
            repository = BassAiRepository(db)
            preferencesRepository = UserPreferencesRepository(appContext)
            dspManager = AudioDspManager()
            visualizerEngine = AudioVisualizerEngine(appContext)
            bluetoothDetector = BluetoothAudioDetector(appContext)
            loudnessMonitor = VolumeLoudnessMonitor(appContext)
            callModeMonitor = CallVoiceModeMonitor(appContext)
            batterySaverMonitor = BatterySaverMonitor(appContext)
            networkMonitor = NetworkConnectivityMonitor(appContext)
            decisionEngine = HybridDecisionEngine(
                context = appContext,
                repository = repository,
                geminiClassifier = GeminiTrackClassifier(),
                networkMonitor = networkMonitor
            )
            registerProcessAudioReceiver()
            registerAudioPlaybackCallback()
            initialized = true
            startObservers()
        }
    }

    private fun registerAudioPlaybackCallback() {
        if (playbackCallbackRegistered) return
        try {
            val am = appContext.getSystemService(AudioManager::class.java)
            am?.registerAudioPlaybackCallback(audioPlaybackCallback, Handler(Looper.getMainLooper()))
            playbackCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering AudioPlaybackCallback", e)
        }
    }

    private fun registerProcessAudioReceiver() {
        if (processReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
                addAction("com.spotify.music.metadatachanged")
                addAction("com.android.music.metadatachanged")
            }
            ContextCompat.registerReceiver(
                appContext,
                processSessionReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            processReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Error registering process AudioSessionReceiver", e)
        }
    }

    private fun startObservers() {
        scope.launch {
            repository.ensureSeeded()
            hardwareProfilesCache = repository.getAllHardwareProfiles()
            bluetoothDetector.updateHardwareProfiles(hardwareProfilesCache)
            bluetoothDetector.start()
            loudnessMonitor.start()
            callModeMonitor.start()
            batterySaverMonitor.start()
            networkMonitor.start()

            val initialSettings = preferencesRepository.settingsFlow.first()
            latestSettings = initialSettings
            manualEqOverrideLock = initialSettings.hasManualEqOverride

            val favorite = repository.getFavoriteDefaultPreset()
            val selectedPreset = initialSettings.manualPresetId?.let { repository.getPresetById(it) }
            val restoredManualBands = if (initialSettings.hasManualEqOverride && initialSettings.manualBandsCsv.isNotBlank()) {
                initialSettings.manualBandsCsv.parseBandsCsv().takeIf { it.size == 10 }?.toMutableList()?.apply {
                    this[0] = initialSettings.manualSubBassDb.coerceIn(-12f, 12f)
                    this[2] = initialSettings.manualPunchDb.coerceIn(-12f, 12f)
                }
            } else {
                null
            }
            val initialBands = restoredManualBands
                ?: selectedPreset?.bandsCsv?.parseBandsCsv()
                ?: favorite?.bandsCsv?.parseBandsCsv()
                ?: _liveState.value.currentUserBandsDb
            val initialLabel = when {
                restoredManualBands != null -> "Ajuste Personalizado"
                selectedPreset != null -> selectedPreset.name
                else -> favorite?.name ?: _liveState.value.activeProfileLabel
            }
            val initialPreAmpOffset = when {
                restoredManualBands != null -> 0f
                selectedPreset != null -> selectedPreset.preAmpOffsetDb
                else -> favorite?.preAmpOffsetDb ?: 0f
            }

            val hasNotifAccess = MediaMonitorService.isNotificationListenerEnabled(appContext)
            val duplicateEffects = SystemAudioEffectDetector.detectPotentialDuplicateEffects()
            val seededRecentAnalyses = repository.getRecentSongsSnapshot(3).map { song ->
                val cat = EqCategory.fromNameOrDefault(song.category)
                val parsedBands = if (song.bandsCsv.isNotBlank()) {
                    song.bandsCsv.parseBandsCsv()
                } else {
                    cat.curveDb
                }
                RecentHybridTrackAnalysis(
                    songKey = song.songKey,
                    title = song.title,
                    artist = song.artist,
                    appliedLabel = cat.displayName,
                    source = DecisionSource.fromNameOrDefault(song.source),
                    category = cat,
                    bandsDb = parsedBands,
                    subBassDb = if (song.bandsCsv.isNotBlank()) song.subBassDb else parsedBands.getOrElse(0) { 0f },
                    punchDb = if (song.bandsCsv.isNotBlank()) song.punchDb else parsedBands.getOrElse(2) { 0f },
                    reasonEs = song.reason,
                    analyzedAtMs = song.updatedAt
                )
            }
            val initialNetSnap = networkMonitor.refreshNow()
            _liveState.value = _liveState.value.copy(
                activeProfileLabel = initialLabel,
                currentUserBandsDb = initialBands,
                currentPreAmpOffsetDb = initialPreAmpOffset,
                decisionSource = if (restoredManualBands != null || selectedPreset != null) {
                    DecisionSource.MANUAL_PRESET
                } else {
                    _liveState.value.decisionSource
                },
                isOnline = initialNetSnap.isOnline,
                networkTransportLabel = initialNetSnap.transport.labelEs,
                networkValidationNote = initialNetSnap.statusDetailEs,
                lastNetworkDiagnostic = buildIdleDiagnosticForNetwork(initialNetSnap, initialSettings.strictOfflineMode),
                isNotificationAccessGranted = hasNotifAccess,
                detectedSystemAudioEffects = duplicateEffects,
                recentHybridAnalyses = if (_liveState.value.recentHybridAnalyses.isNotEmpty()) {
                    _liveState.value.recentHybridAnalyses
                } else {
                    seededRecentAnalyses
                },
                decisionReason = if (restoredManualBands != null) {
                    "Ajuste manual restaurado (Sub-Bass y Punch protegidos)."
                } else if (hasNotifAccess) {
                    "Escuchando sesiones de Spotify y YouTube en tiempo real."
                } else {
                    "Activa el acceso a notificaciones para detectar canciones automáticamente."
                }
            )
            recomputeHardwareAndDsp(smooth = false)
        }

        // Reactive OS network observer: tracks Wi-Fi <-> 4G/VoLTE transitions in real time
        scope.launch {
            networkMonitor.connectivityState.collect { netSnap ->
                applyNetworkSnapshotToState(netSnap)
            }
        }

        scope.launch {
            preferencesRepository.settingsFlow.collect { settings ->
                val prev = latestSettings
                latestSettings = settings
                liveExtraBassOverrideDb = null
                liveStereoWidthOverridePercent = null
                if (prev.selectedHardwareProfileId != settings.selectedHardwareProfileId) {
                    liveBalanceOverrideDb = null
                }
                if (prev.strictOfflineMode != settings.strictOfflineMode) {
                    applyNetworkSnapshotToState(
                        netSnap = networkMonitor.refreshNow(),
                        forceClearError = !settings.strictOfflineMode
                    )
                }
                liveSpotifyGainOverrideDb = null
                liveYoutubeGainOverrideDb = null
                dspManager.setEnabled(settings.dspEnabled)
                refreshSessionAttachment()

                val voiceOrCallEnabled = settings.autoVoiceClearModeEnabled || settings.callVoiceClarityEnabled

                // Handle live toggling of vocal clarity during calls
                if (prev.callVoiceClarityEnabled != settings.callVoiceClarityEnabled ||
                    prev.autoVoiceClearModeEnabled != settings.autoVoiceClearModeEnabled
                ) {
                    if (!voiceOrCallEnabled && _liveState.value.isCallVoiceClarityActive) {
                        restorePreCallMusicProfileIfNeeded(smooth = true)
                        return@collect
                    } else if (voiceOrCallEnabled && latestCallState.isInCall && !_liveState.value.isCallVoiceClarityActive) {
                        activateCallVoiceClarityMode(latestCallState)
                        return@collect
                    }
                    if (!voiceOrCallEnabled && _liveState.value.isMessagingVoiceNoteActive) {
                        restoreFromMessagingVoiceNoteIfNeeded(smooth = false, reasonEs = "Claridad Vocal desactivada · Restaurado perfil musical y Bluetooth.")
                        return@collect
                    }
                }

                // Handle live toggling of "🎙️ Claridad de Voz Automática" for podcasts/spoken videos
                if (prev.autoVoiceClearModeEnabled != settings.autoVoiceClearModeEnabled) {
                    if (!settings.autoVoiceClearModeEnabled &&
                        _liveState.value.isAutoVoiceClearActive &&
                        !_liveState.value.isMessagingVoiceNoteActive
                    ) {
                        restoreSavedMusicProfileIfNeeded(smooth = true)
                        return@collect
                    } else if (settings.autoVoiceClearModeEnabled &&
                        !_liveState.value.isAutoVoiceClearActive &&
                        !_liveState.value.isCallVoiceClarityActive
                    ) {
                        val activeMessagingPkg = synchronized(activeMessagingVoiceApps) { activeMessagingVoiceApps.lastOrNull() }
                        if (activeMessagingPkg != null) {
                            activateMessagingVoiceNoteMode(activeMessagingPkg)
                            return@collect
                        }
                        val ctx = lastTrackContext
                        if (ctx != null && isSpokenVoiceContent(ctx)) {
                            activateTemporaryVoiceClearMode(ctx)
                            return@collect
                        }
                    }
                }

                // Update Smart Battery Saver (<20%) state whenever toggle changes
                if (prev.autoBatterySaverBelow20Enabled != settings.autoBatterySaverBelow20Enabled) {
                    applyBatteryEcoModeState()
                }

                // Refresh Quick Settings tile whenever tile action mode changes
                if (prev.tileActionMode != settings.tileActionMode) {
                    BassAiQuickTileService.requestTileUpdate(appContext)
                }

                // Fast zero-glitch update when toggling <25 Hz subsonic filter
                if (prev.subsonicFilter25HzEnabled != settings.subsonicFilter25HzEnabled) {
                    dspManager.updateSubsonicFilter25HzFast(settings.subsonicFilter25HzEnabled)
                }

                // Avoid redundant 1-second smooth ramp when only slider-persisted gains or non-DSP prefs just landed in DataStore
                val onlyNonDspOrGainChanged = prev.dspEnabled == settings.dspEnabled &&
                    prev.selectedHardwareProfileId == settings.selectedHardwareProfileId &&
                    prev.mbcEnabled == settings.mbcEnabled &&
                    prev.limiterEnabled == settings.limiterEnabled &&
                    prev.subsonicFilter25HzEnabled == settings.subsonicFilter25HzEnabled &&
                    prev.smartStereoEnabled == settings.smartStereoEnabled &&
                    prev.dynamicLoudnessEnabled == settings.dynamicLoudnessEnabled &&
                    prev.manualPresetId == settings.manualPresetId &&
                    prev.autoVoiceClearModeEnabled == settings.autoVoiceClearModeEnabled &&
                    prev.callVoiceClarityEnabled == settings.callVoiceClarityEnabled
                val onlyMetadataPrefsChanged = onlyNonDspOrGainChanged &&
                    prev.extraBassDb == settings.extraBassDb &&
                    prev.stereoWidthPercent == settings.stereoWidthPercent &&
                    prev.spotifyGainOffsetDb == settings.spotifyGainOffsetDb &&
                    prev.youtubeGainOffsetDb == settings.youtubeGainOffsetDb &&
                    prev.hasManualEqOverride == settings.hasManualEqOverride &&
                    prev.manualBandsCsv == settings.manualBandsCsv &&
                    prev.manualSubBassDb == settings.manualSubBassDb &&
                    prev.manualPunchDb == settings.manualPunchDb
                if (!onlyMetadataPrefsChanged) {
                    recomputeHardwareAndDsp(smooth = !onlyNonDspOrGainChanged)
                }
            }
        }

        scope.launch {
            batterySaverMonitor.state.collect { batteryState ->
                latestBatteryState = batteryState
                applyBatteryEcoModeState()
            }
        }

        scope.launch {
            callModeMonitor.state.collect { callState ->
                latestCallState = callState
                val voiceOrCallEnabled = latestSettings.callVoiceClarityEnabled || latestSettings.autoVoiceClearModeEnabled
                if (callState.isInCall) {
                    if (voiceOrCallEnabled && !_liveState.value.isCallVoiceClarityActive) {
                        activateCallVoiceClarityMode(callState)
                    }
                } else {
                    if (_liveState.value.isCallVoiceClarityActive) {
                        restorePreCallMusicProfileIfNeeded(smooth = true)
                    }
                }
            }
        }

        scope.launch {
            dspManager.telemetry.collect { telemetry ->
                visualizerEngine.updateDspContext(
                    appliedBandsDb = telemetry.appliedBandsDb,
                    inputGainDb = telemetry.inputGainDb,
                    limiterEnabled = latestSettings.limiterEnabled,
                    dspEffectiveOn = telemetry.isEnabled && !telemetry.isMomentaryBypassed,
                    mbcLowPostGainDb = telemetry.mbcLowPostGainDb,
                    limiterThresholdDb = telemetry.limiterCeilingDb,
                    limiterRatio = telemetry.limiterRatio,
                    isMomentaryBypassed = telemetry.isMomentaryBypassed
                )
            }
        }

        scope.launch {
            loudnessMonitor.state.collect { loudness ->
                latestLoudness = loudness
                // Zero-glitch real-time Fletcher-Munson update on 31 Hz & 62 Hz when physical volume changes
                applyLiveBandsFastPath(intArrayOf(0, 1))

                // Persist per-device Bluetooth STREAM_MUSIC volume in DataStore (debounced, outside restore grace window)
                val device = _liveState.value.connectedDevice
                if (device.isBluetooth &&
                    latestSettings.bluetoothVolumeMemoryEnabled &&
                    System.currentTimeMillis() >= suppressBtVolumeSaveUntilMs
                ) {
                    scheduleSaveBluetoothDeviceVolume(device.deviceName, loudness.volumePercent)
                }
            }
        }

        scope.launch {
            repository.hardwareProfilesFlow.collect { profiles ->
                val prevActive = _liveState.value.activeHardwareProfile
                hardwareProfilesCache = profiles
                bluetoothDetector.updateHardwareProfiles(profiles)
                val nextActive = resolveActiveHardwareProfile(_liveState.value)
                val onlyBalanceUpdated = prevActive != null &&
                    nextActive != null &&
                    prevActive.id == nextActive.id &&
                    prevActive.baseBandsCsv == nextActive.baseBandsCsv &&
                    prevActive.basePreAmpDb == nextActive.basePreAmpDb &&
                    prevActive.mbcLowFreqActive == nextActive.mbcLowFreqActive &&
                    prevActive.mbcThresholdDb == nextActive.mbcThresholdDb &&
                    prevActive.mbcRatio == nextActive.mbcRatio &&
                    prevActive.highPassCut31Hz == nextActive.highPassCut31Hz
                if (onlyBalanceUpdated) {
                    liveBalanceOverrideDb = null
                    _liveState.value = _liveState.value.copy(activeHardwareProfile = nextActive)
                    dspManager.updateBalanceFast(nextActive.balanceDb)
                } else {
                    liveBalanceOverrideDb = null
                    recomputeHardwareAndDsp(smooth = false)
                }
            }
        }

        scope.launch {
            bluetoothDetector.connectedDevice.collect { device ->
                val prevDevice = previousConnectedDevice
                previousConnectedDevice = device

                val isFreshBluetoothConnect = device.isBluetooth && (
                    prevDevice == null ||
                        !prevDevice.isBluetooth ||
                        !prevDevice.deviceName.equals(device.deviceName, ignoreCase = true)
                    )
                val deviceChanged = prevDevice == null ||
                    prevDevice.isBluetooth != device.isBluetooth ||
                    !prevDevice.deviceName.equals(device.deviceName, ignoreCase = true) ||
                    prevDevice.matchedHardwareProfileId != device.matchedHardwareProfileId

                if (deviceChanged) {
                    liveBalanceOverrideDb = null
                }

                val duplicateEffects = if (_liveState.value.isSmartBatteryEcoActive) {
                    _liveState.value.detectedSystemAudioEffects
                } else {
                    SystemAudioEffectDetector.detectPotentialDuplicateEffects()
                }
                val netSnap = networkMonitor.refreshNow()
                _liveState.value = _liveState.value.copy(
                    connectedDevice = device,
                    isOnline = netSnap.isOnline,
                    networkTransportLabel = netSnap.transport.labelEs,
                    networkValidationNote = netSnap.statusDetailEs,
                    detectedSystemAudioEffects = duplicateEffects,
                    lastRestoredBtVolumeNote = if (!device.isBluetooth) null else _liveState.value.lastRestoredBtVolumeNote
                )

                if (isFreshBluetoothConnect) {
                    Log.d(TAG, "Bluetooth headphones connected (${device.deviceName}) -> 300ms anti-clipping fade-in ramp + volume restore")
                    if (latestSettings.bluetoothVolumeMemoryEnabled) {
                        scheduleRestoreBluetoothDeviceVolume(device.deviceName)
                    }
                    recomputeHardwareAndDsp(
                        smooth = true,
                        transitionDurationMs = AudioDspManager.BLUETOOTH_FADE_IN_MS,
                        fadeInFromMuted = true
                    )
                } else if (deviceChanged) {
                    recomputeHardwareAndDsp(smooth = true)
                }
            }
        }
    }

    private fun applyBatteryEcoModeState() {
        val ecoActive = latestSettings.autoBatterySaverBelow20Enabled && latestBatteryState.isBelowThreshold
        val current = _liveState.value
        if (current.batteryPercent != latestBatteryState.batteryPercent ||
            current.isBatteryCharging != latestBatteryState.isCharging ||
            current.isSmartBatteryEcoActive != ecoActive
        ) {
            _liveState.value = current.copy(
                batteryPercent = latestBatteryState.batteryPercent,
                isBatteryCharging = latestBatteryState.isCharging,
                isSmartBatteryEcoActive = ecoActive
            )
        }
        if (initialized) {
            visualizerEngine.setBatteryEcoSuspended(ecoActive, _liveState.value.activeAudioSessionId)
        }
    }

    private fun scheduleSaveBluetoothDeviceVolume(deviceName: String, volumePercent: Int) {
        val key = UserPreferencesRepository.normalizeBluetoothDeviceKey(deviceName) ?: return
        btVolumeSaveJob?.cancel()
        btVolumeSaveJob = scope.launch {
            delay(450L)
            val currentDevice = _liveState.value.connectedDevice
            if (!currentDevice.isBluetooth) return@launch
            if (!currentDevice.deviceName.equals(deviceName, ignoreCase = true)) return@launch
            if (System.currentTimeMillis() < suppressBtVolumeSaveUntilMs) return@launch
            preferencesRepository.saveBluetoothDeviceVolume(key, volumePercent)
        }
    }

    private fun scheduleRestoreBluetoothDeviceVolume(deviceName: String) {
        val key = UserPreferencesRepository.normalizeBluetoothDeviceKey(deviceName) ?: return
        // Suppress saving during Bluetooth A2DP/BLE audio sink handoff so system default volume doesn't overwrite memory
        suppressBtVolumeSaveUntilMs = System.currentTimeMillis() + 2_200L
        btVolumeRestoreJob?.cancel()
        btVolumeRestoreJob = scope.launch {
            // Wait briefly for Android to finish routing STREAM_MUSIC to the Bluetooth output sink
            delay(450L)
            val currentDevice = _liveState.value.connectedDevice
            if (!currentDevice.isBluetooth || !currentDevice.deviceName.equals(deviceName, ignoreCase = true)) {
                return@launch
            }
            val settings = preferencesRepository.settingsFlow.first()
            if (!settings.bluetoothVolumeMemoryEnabled) return@launch

            val am = appContext.getSystemService(AudioManager::class.java) ?: return@launch
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val currentVolIndex = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
            val currentPercent = ((currentVolIndex.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            val maxSafetyPercent = settings.bluetoothMaxSafetyVolumePercent.coerceIn(
                UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT,
                UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT
            )

            val savedPercent = settings.bluetoothDeviceVolumes[key]
            if (savedPercent != null) {
                val safeTargetPercent = savedPercent.coerceAtMost(maxSafetyPercent)
                val targetIndex = ((safeTargetPercent / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0)
                    loudnessMonitor.refreshVolume()
                    val cappedNote = if (savedPercent > maxSafetyPercent) {
                        "Volumen BT restaurado y limitado a $safeTargetPercent% (seguridad auditiva)"
                    } else {
                        "Volumen de $key restaurado al $safeTargetPercent%"
                    }
                    _liveState.value = _liveState.value.copy(lastRestoredBtVolumeNote = cappedNote)
                    Log.d(TAG, "Restored BT volume for $key: saved=$savedPercent%, applied=$safeTargetPercent% (idx=$targetIndex/$maxVol)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed restoring Bluetooth volume for $key", e)
                }
            } else {
                // First time seeing this Bluetooth device: enforce ear safety cap if current volume is louder
                val safeInitialPercent = currentPercent.coerceAtMost(maxSafetyPercent)
                if (currentPercent > maxSafetyPercent) {
                    val targetIndex = ((safeInitialPercent / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                    try {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0)
                        loudnessMonitor.refreshVolume()
                        _liveState.value = _liveState.value.copy(
                            lastRestoredBtVolumeNote = "Límite auditivo aplicado en $key: $safeInitialPercent%"
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed applying ear safety cap for $key", e)
                    }
                }
                preferencesRepository.saveBluetoothDeviceVolume(key, safeInitialPercent)
            }
        }
    }

    /**
     * Immediately enforces a newly lowered safety cap if a Bluetooth device is currently connected above it.
     */
    fun enforceBluetoothSafetyCapNow(maxSafetyPercent: Int) {
        if (!initialized) return
        val device = _liveState.value.connectedDevice
        if (!device.isBluetooth || !latestSettings.bluetoothVolumeMemoryEnabled) return
        val clampedCap = maxSafetyPercent.coerceIn(
            UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT,
            UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT
        )
        try {
            val am = appContext.getSystemService(AudioManager::class.java) ?: return
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val currentIdx = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
            val currentPercent = ((currentIdx.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
            if (currentPercent > clampedCap) {
                suppressBtVolumeSaveUntilMs = System.currentTimeMillis() + 1_200L
                val targetIndex = ((clampedCap / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0)
                loudnessMonitor.refreshVolume()
                scope.launch {
                    preferencesRepository.saveBluetoothDeviceVolume(device.deviceName, clampedCap)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed enforcing Bluetooth safety volume cap", e)
        }
    }

    fun refreshListenerStatus(context: Context) {
        ensureInitialized(context)
        val granted = MediaMonitorService.isNotificationListenerEnabled(appContext)
        val netSnap = networkMonitor.refreshNow()
        _liveState.value = _liveState.value.copy(
            isNotificationAccessGranted = granted
        )
        applyNetworkSnapshotToState(netSnap)
        if (granted) {
            MediaMonitorService.requestRebindIfGranted(appContext)
        }
    }

    /**
     * Called on Lifecycle.Event.ON_RESUME to re-evaluate real connectivity (e.g. Wi-Fi -> 4G/VoLTE)
     * without interrupting active audio or DynamicsProcessing DSP.
     */
    fun onAppResumed() {
        if (!initialized) return
        val netSnap = networkMonitor.refreshNow()
        applyNetworkSnapshotToState(netSnap)
    }

    /**
     * Manual "Reintentar conexión": clears forced-offline/cooldown state, re-queries live network
     * transport (Wi-Fi / 4G / 5G), and re-analyzes the active track online if applicable—all
     * without touching or interrupting DSP playback.
     */
    fun retryOnlineConnection(): String {
        if (!initialized) return "Inicializando motor..."
        decisionEngine.resetRetryCooldowns()
        val netSnap = networkMonitor.refreshNow()
        val settings = latestSettings

        if (settings.strictOfflineMode) {
            applyNetworkSnapshotToState(netSnap, forceClearError = true)
            return "Modo Offline Estricto está activado. Desactívalo para usar IA Online."
        }

        if (!netSnap.isOnline) {
            val noNetDiag = AiNetworkDiagnostic(
                status = AiNetworkStatus.NO_INTERNET,
                summaryEs = "Sin internet (${netSnap.statusDetailEs})",
                detailMessage = "Verifica tus datos móviles o Wi-Fi y vuelve a pulsar Reintentar.",
                updatedAtMs = System.currentTimeMillis()
            )
            _liveState.value = _liveState.value.copy(
                isOnline = false,
                networkTransportLabel = netSnap.transport.labelEs,
                networkValidationNote = netSnap.statusDetailEs,
                lastNetworkDiagnostic = noNetDiag,
                aiErrorMessage = null,
                isRetryingConnection = false
            )
            return "Sin conexión detectada (${netSnap.statusDetailEs})"
        }

        if (!decisionEngine.isAiBackendReady()) {
            val notConfiguredDiag = AiNetworkDiagnostic(
                status = AiNetworkStatus.BACKEND_NOT_CONFIGURED,
                summaryEs = "Red activa (${netSnap.transport.labelEs}), pero falta clave GEMINI_API_KEY / Firebase AI",
                detailMessage = "Agrega GEMINI_API_KEY en Secrets para habilitar IA Online.",
                updatedAtMs = System.currentTimeMillis()
            )
            _liveState.value = _liveState.value.copy(
                isOnline = true,
                networkTransportLabel = netSnap.transport.labelEs,
                networkValidationNote = netSnap.statusDetailEs,
                lastNetworkDiagnostic = notConfiguredDiag,
                aiErrorMessage = notConfiguredDiag.summaryEs,
                isRetryingConnection = false
            )
            return notConfiguredDiag.summaryEs
        }

        val readyDiag = AiNetworkDiagnostic(
            status = AiNetworkStatus.ONLINE_OK,
            summaryEs = "Conectado por ${netSnap.transport.labelEs} · IA Online lista",
            detailMessage = netSnap.statusDetailEs,
            updatedAtMs = System.currentTimeMillis()
        )
        _liveState.value = _liveState.value.copy(
            isOnline = true,
            networkTransportLabel = netSnap.transport.labelEs,
            networkValidationNote = netSnap.statusDetailEs,
            lastNetworkDiagnostic = readyDiag,
            aiErrorMessage = null,
            isRetryingConnection = false
        )

        val currentTrack = lastTrackContext
        val currentTitle = currentTrack?.title?.ifBlank { _liveState.value.currentTrackTitle }
            ?: _liveState.value.currentTrackTitle
        val currentArtist = currentTrack?.artist?.ifBlank { _liveState.value.currentTrackArtist }
            ?: _liveState.value.currentTrackArtist

        // If a track is active and user is in Auto Híbrido (not pinned to manual preset), re-query online immediately
        val canReanalyzeActiveTrack = currentTitle.isNotBlank() &&
            settings.manualPresetId == null &&
            !settings.hasManualEqOverride &&
            !manualEqOverrideLock &&
            !_liveState.value.isCallVoiceClarityActive

        if (canReanalyzeActiveTrack) {
            analyzeAndApplyTrack(
                title = currentTitle,
                artist = currentArtist,
                sourceAppName = _liveState.value.detectedAppLabel.takeIf { it.isNotBlank() },
                detectedPackage = currentTrack?.packageName ?: _liveState.value.detectedAppPackage,
                album = currentTrack?.album.orEmpty(),
                genre = currentTrack?.genre.orEmpty(),
                durationMs = currentTrack?.durationMs ?: 0L,
                bypassRoomCache = true
            )
            return "Conectado (${netSnap.transport.labelEs}) · Reintentando IA Online para '$currentTitle'..."
        }

        return "Conectado (${netSnap.transport.labelEs}) · IA Online lista para la próxima canción"
    }

    private fun buildIdleDiagnosticForNetwork(
        netSnap: NetworkConnectivitySnapshot,
        strictOfflineMode: Boolean
    ): AiNetworkDiagnostic {
        val nowMs = System.currentTimeMillis()
        return when {
            strictOfflineMode -> AiNetworkDiagnostic(
                status = AiNetworkStatus.STRICT_OFFLINE,
                summaryEs = "Modo Offline Estricto activado",
                detailMessage = "Operando 100% local sin usar datos móviles.",
                updatedAtMs = nowMs
            )
            netSnap.isOnline -> AiNetworkDiagnostic(
                status = AiNetworkStatus.IDLE,
                summaryEs = "Conectado (${netSnap.transport.labelEs}) · IA Online lista",
                detailMessage = netSnap.statusDetailEs,
                updatedAtMs = nowMs
            )
            else -> AiNetworkDiagnostic(
                status = AiNetworkStatus.NO_INTERNET,
                summaryEs = "Sin conexión (${netSnap.statusDetailEs})",
                detailMessage = "Usando caché local y perfiles acústicos offline.",
                updatedAtMs = nowMs
            )
        }
    }

    private fun applyNetworkSnapshotToState(
        netSnap: NetworkConnectivitySnapshot,
        forceClearError: Boolean = false
    ) {
        val current = _liveState.value
        val strictOffline = latestSettings.strictOfflineMode
        val prevDiag = current.lastNetworkDiagnostic

        // When connectivity returns (e.g. Wi-Fi -> 4G/VoLTE handoff completes), clear stale offline/network errors
        // so the app never stays trapped in "Caché Offline".
        val shouldRecoverDiagnostic = forceClearError ||
            (netSnap.isOnline && (
                prevDiag.status == AiNetworkStatus.NO_INTERNET ||
                    prevDiag.status == AiNetworkStatus.DNS_OR_SOCKET_ERROR ||
                    prevDiag.status == AiNetworkStatus.TIMEOUT ||
                    prevDiag.status == AiNetworkStatus.IDLE
                )) ||
            (!netSnap.isOnline && !strictOffline && prevDiag.status == AiNetworkStatus.IDLE)

        val nextDiag = if (shouldRecoverDiagnostic) {
            buildIdleDiagnosticForNetwork(netSnap, strictOffline)
        } else if (strictOffline) {
            buildIdleDiagnosticForNetwork(netSnap, true)
        } else {
            prevDiag
        }

        val nextError = if (forceClearError || (netSnap.isOnline && (
                prevDiag.status == AiNetworkStatus.NO_INTERNET ||
                    prevDiag.status == AiNetworkStatus.DNS_OR_SOCKET_ERROR ||
                    prevDiag.status == AiNetworkStatus.TIMEOUT
                ))
        ) {
            null
        } else {
            current.aiErrorMessage
        }

        _liveState.value = current.copy(
            isOnline = netSnap.isOnline,
            networkTransportLabel = netSnap.transport.labelEs,
            networkValidationNote = netSnap.statusDetailEs,
            lastNetworkDiagnostic = nextDiag,
            aiErrorMessage = nextError
        )
    }

    fun onServiceStateChanged(running: Boolean) {
        val granted = if (initialized) MediaMonitorService.isNotificationListenerEnabled(appContext) else running
        _liveState.value = _liveState.value.copy(
            isServiceRunning = running,
            isNotificationAccessGranted = granted
        )
    }

    fun onAudioSessionOpened(context: Context, packageName: String, sessionId: Int) {
        ensureInitialized(context)
        scope.launch {
            if (packageName in MESSAGING_VOICE_NOTE_PACKAGES) {
                synchronized(openMessagingSessions) {
                    openMessagingSessions[sessionId] = packageName
                }
                onMessagingVoiceNoteStateChanged(packageName, isPlaying = true)
                return@launch
            }
            val monitored = latestSettings.monitoredPackages
            if (packageName !in monitored) return@launch
            synchronized(openAppSessions) {
                openAppSessions[sessionId] = packageName
            }
            // Returning to a monitored music app (Spotify/YouTube) restores the musical profile immediately
            clearMessagingVoiceNoteOnMusicResume(packageName)
            refreshSessionAttachment()
        }
    }

    fun onAudioSessionClosed(context: Context, packageName: String, sessionId: Int) {
        ensureInitialized(context)
        scope.launch {
            if (packageName in MESSAGING_VOICE_NOTE_PACKAGES) {
                val stillHasSessionForPkg = synchronized(openMessagingSessions) {
                    openMessagingSessions.remove(sessionId)
                    openMessagingSessions.values.any { it == packageName }
                }
                if (!stillHasSessionForPkg) {
                    onMessagingVoiceNoteStateChanged(packageName, isPlaying = false)
                }
                return@launch
            }
            synchronized(openAppSessions) {
                openAppSessions.remove(sessionId)
            }
            refreshSessionAttachment()
        }
    }

    fun onMessagingVoiceNoteStateChanged(packageName: String, isPlaying: Boolean) {
        if (packageName !in MESSAGING_VOICE_NOTE_PACKAGES) return
        val voiceEnabled = latestSettings.autoVoiceClearModeEnabled || latestSettings.callVoiceClarityEnabled

        if (isPlaying) {
            synchronized(activeMessagingVoiceApps) {
                activeMessagingVoiceApps.add(packageName)
            }
            if (!voiceEnabled || _liveState.value.isCallVoiceClarityActive) return
            activateMessagingVoiceNoteMode(packageName)
        } else {
            val remainingPkg = synchronized(activeMessagingVoiceApps) {
                activeMessagingVoiceApps.remove(packageName)
                activeMessagingVoiceApps.lastOrNull()
            }
            if (_liveState.value.isCallVoiceClarityActive) return
            if (remainingPkg != null && voiceEnabled) {
                activateMessagingVoiceNoteMode(remainingPkg)
            } else if (_liveState.value.isMessagingVoiceNoteActive) {
                restoreFromMessagingVoiceNoteIfNeeded(
                    smooth = false,
                    reasonEs = "Nota de voz de ${friendlyAppLabel(packageName)} finalizada · Perfil musical y Bluetooth restaurado al instante."
                )
            }
        }
    }

    private fun clearMessagingVoiceNoteOnMusicResume(musicPackageName: String?) {
        if (musicPackageName != null && musicPackageName in MESSAGING_VOICE_NOTE_PACKAGES) return
        synchronized(activeMessagingVoiceApps) {
            activeMessagingVoiceApps.clear()
        }
        synchronized(openMessagingSessions) {
            openMessagingSessions.clear()
        }
        if (_liveState.value.isMessagingVoiceNoteActive && !_liveState.value.isCallVoiceClarityActive) {
            val appLabel = musicPackageName?.let { friendlyAppLabel(it) } ?: "música"
            restoreFromMessagingVoiceNoteIfNeeded(
                smooth = false,
                reasonEs = "Reproduciendo en $appLabel · Restaurado al instante tu perfil musical y Bluetooth."
            )
        }
    }

    fun onPlaybackStopped(packageName: String) {
        val currentPkg = _liveState.value.detectedAppPackage
        if (currentPkg == null || currentPkg == packageName) {
            lastAutoProcessedTrackKey = null
            pendingDebouncedTrackKey = null
            trackMetadataDebounceJob?.cancel()
        }
    }

    fun onTrackMetadataDetected(
        context: Context,
        title: String,
        artist: String,
        packageName: String? = null,
        sourceAppName: String? = null,
        albumArt: Bitmap? = null,
        album: String = "",
        genre: String = "",
        durationMs: Long = 0L
    ) {
        ensureInitialized(context)
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty()) return

        val resolvedPackage = packageName ?: _liveState.value.detectedAppPackage
        val resolvedApp = sourceAppName ?: resolvedPackage?.let { friendlyAppLabel(it) }
        val key = normalizeSongKey(cleanArtist, cleanTitle)

        lastTrackContext = TrackMetadataContext(
            title = cleanTitle,
            artist = cleanArtist,
            album = album.trim(),
            genre = genre.trim(),
            packageName = resolvedPackage,
            durationMs = durationMs
        )

        // Update displayed metadata and artwork immediately on track switches
        val currentState = _liveState.value
        val metadataChangedUi = !currentState.currentTrackTitle.equals(cleanTitle, ignoreCase = true) ||
            !currentState.currentTrackArtist.equals(cleanArtist, ignoreCase = true) ||
            (resolvedApp != null && resolvedApp != currentState.detectedAppLabel) ||
            albumArt != null
        if (metadataChangedUi) {
            _liveState.value = currentState.copy(
                currentTrackTitle = cleanTitle,
                currentTrackArtist = cleanArtist,
                albumArtBitmap = albumArt ?: currentState.albumArtBitmap,
                detectedAppPackage = resolvedPackage,
                detectedAppLabel = resolvedApp ?: currentState.detectedAppLabel
            )
        }

        // In Manual mode ("Ajuste Personalizado" or fixed preset), never hijack the user's EQ curve
        val isManualLocked = latestSettings.manualPresetId != null ||
            latestSettings.hasManualEqOverride ||
            manualEqOverrideLock
        if (isManualLocked) {
            return
        }

        if (key == lastAutoProcessedTrackKey || key == pendingDebouncedTrackKey) {
            return
        }

        pendingDebouncedTrackKey = key
        trackMetadataDebounceJob?.cancel()
        trackAnalysisJob?.cancel()
        trackMetadataDebounceJob = scope.launch {
            delay(TRACK_METADATA_DEBOUNCE_MS)
            if (latestSettings.manualPresetId != null ||
                latestSettings.hasManualEqOverride ||
                manualEqOverrideLock
            ) {
                pendingDebouncedTrackKey = null
                return@launch
            }
            pendingDebouncedTrackKey = null
            lastAutoProcessedTrackKey = key
            analyzeAndApplyTrack(
                title = cleanTitle,
                artist = cleanArtist,
                sourceAppName = resolvedApp,
                detectedPackage = resolvedPackage,
                albumArt = albumArt,
                album = album,
                genre = genre,
                durationMs = durationMs
            )
        }
    }

    fun analyzeAndApplyTrack(
        title: String,
        artist: String,
        sourceAppName: String? = null,
        detectedPackage: String? = null,
        albumArt: Bitmap? = null,
        album: String = "",
        genre: String = "",
        durationMs: Long = 0L,
        bypassRoomCache: Boolean = false
    ) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty()) return

        val resolvedPackage = detectedPackage ?: _liveState.value.detectedAppPackage
        val trackCtx = TrackMetadataContext(
            title = cleanTitle,
            artist = cleanArtist,
            album = album.trim(),
            genre = genre.trim(),
            packageName = resolvedPackage,
            durationMs = durationMs
        )
        lastTrackContext = trackCtx

        // Do not overwrite the active call voice intelligibility curve if a call is in progress
        if (_liveState.value.isCallVoiceClarityActive) {
            return
        }

        trackMetadataDebounceJob?.cancel()
        pendingDebouncedTrackKey = null
        lastAutoProcessedTrackKey = normalizeSongKey(cleanArtist, cleanTitle)
        trackAnalysisJob?.cancel()
        trackAnalysisJob = scope.launch {
            try {
                val netSnap = networkMonitor.refreshNow()
                val online = netSnap.isOnline
                val settings = preferencesRepository.settingsFlow.first()

                // Si el usuario fijó un Preset Manual o ajustó manualmente Sub-Bass/Punch/Bandas,
                // actualizamos únicamente metadatos y carátula sin sobrescribir su curva manual.
                if (settings.manualPresetId != null || settings.hasManualEqOverride || manualEqOverrideLock) {
                    _liveState.value = _liveState.value.copy(
                        currentTrackTitle = cleanTitle,
                        currentTrackArtist = cleanArtist,
                        albumArtBitmap = albumArt ?: _liveState.value.albumArtBitmap,
                        detectedAppPackage = detectedPackage ?: _liveState.value.detectedAppPackage,
                        detectedAppLabel = sourceAppName ?: _liveState.value.detectedAppLabel,
                        isAnalyzingAi = false,
                        analyzingTrackTitle = "",
                        isOnline = online,
                        networkTransportLabel = netSnap.transport.labelEs,
                        networkValidationNote = netSnap.statusDetailEs
                    )
                    return@launch
                }

                _liveState.value = _liveState.value.copy(
                    currentTrackTitle = cleanTitle,
                    currentTrackArtist = cleanArtist,
                    albumArtBitmap = albumArt ?: _liveState.value.albumArtBitmap,
                    detectedAppPackage = detectedPackage ?: _liveState.value.detectedAppPackage,
                    detectedAppLabel = sourceAppName ?: _liveState.value.detectedAppLabel,
                    isAnalyzingAi = true,
                    analyzingTrackTitle = cleanTitle,
                    aiErrorMessage = null,
                    isOnline = online,
                    networkTransportLabel = netSnap.transport.labelEs,
                    networkValidationNote = netSnap.statusDetailEs
                )

                // Automatic Clear Voice Mode: detect podcasts / spoken videos via MediaSession metadata
                if (settings.autoVoiceClearModeEnabled && isSpokenVoiceContent(trackCtx)) {
                    activateTemporaryVoiceClearMode(trackCtx)
                    return@launch
                }

                // Returning from temporary Clear Voice Mode or Voice Note back to music -> clear override & restore Bluetooth profile
                val returningFromVoice = _liveState.value.isAutoVoiceClearActive || _liveState.value.isMessagingVoiceNoteActive
                if (returningFromVoice) {
                    synchronized(activeMessagingVoiceApps) { activeMessagingVoiceApps.clear() }
                    synchronized(openMessagingSessions) { openMessagingSessions.clear() }
                    savedMusicSnapshot = null
                    _liveState.value = _liveState.value.copy(
                        isAutoVoiceClearActive = false,
                        isMessagingVoiceNoteActive = false,
                        activeVoiceNoteAppName = ""
                    )
                }

                // In Smart Battery Saver (<20%), pause secondary cloud AI classification and use instant local cache/keywords only
                val effectiveSettingsForAnalysis = if (_liveState.value.isSmartBatteryEcoActive) {
                    settings.copy(strictOfflineMode = true)
                } else {
                    settings
                }

                val liveSnapshot = _liveState.value
                val activeHwProfile = liveSnapshot.activeHardwareProfile ?: resolveActiveHardwareProfile(liveSnapshot)
                val decision = decisionEngine.resolveTrackProfile(
                    title = cleanTitle,
                    artist = cleanArtist,
                    settings = effectiveSettingsForAnalysis,
                    outputDeviceName = liveSnapshot.connectedDevice.deviceName,
                    outputProfileName = activeHwProfile?.name.orEmpty(),
                    bypassRoomCache = bypassRoomCache,
                    onInstantPreview = { preview ->
                        currentCoroutineContext().ensureActive()
                        val voiceActive = settings.autoVoiceClearModeEnabled && preview.category == EqCategory.VOCAL_CLEAR
                        val previewBands = if (voiceActive) VOICE_CLEAR_CURVE_DB else preview.bandsDb
                        _liveState.value = _liveState.value.copy(
                            decisionSource = preview.source,
                            activeProfileLabel = preview.appliedLabel,
                            activeCategory = preview.category,
                            decisionReason = preview.reasonEs,
                            currentUserBandsDb = previewBands,
                            currentPreAmpOffsetDb = if (voiceActive) -2.5f else preview.preAmpOffsetDb,
                            isAutoVoiceClearActive = voiceActive
                        )
                        recomputeHardwareAndDsp(
                            smooth = true,
                            transitionDurationMs = AudioDspManager.AUTO_HYBRID_TRANSITION_MS
                        )
                    }
                )
                currentCoroutineContext().ensureActive()

                // If AI/Room classified as VOCAL_CLEAR while autoVoiceClearModeEnabled is ON, also mark voice clear active
                val aiDetectedVoice = settings.autoVoiceClearModeEnabled && decision.category == EqCategory.VOCAL_CLEAR
                val appliedBands = if (aiDetectedVoice) VOICE_CLEAR_CURVE_DB else decision.bandsDb
                val appliedLabel = if (aiDetectedVoice) "🎙️ Claridad Vocal (Auto)" else decision.appliedLabel
                val recentEntry = RecentHybridTrackAnalysis(
                    songKey = normalizeSongKey(cleanArtist, cleanTitle),
                    title = cleanTitle,
                    artist = cleanArtist,
                    appliedLabel = appliedLabel,
                    source = decision.source,
                    category = decision.category,
                    bandsDb = appliedBands,
                    subBassDb = appliedBands.getOrElse(0) { decision.subBassDb },
                    punchDb = appliedBands.getOrElse(2) { decision.punchDb },
                    reasonEs = decision.reasonEs
                )
                val updatedRecent = mergeRecentHybridAnalyses(_liveState.value.recentHybridAnalyses, recentEntry)
                val postNetSnap = networkMonitor.refreshNow()

                _liveState.value = _liveState.value.copy(
                    decisionSource = decision.source,
                    activeProfileLabel = appliedLabel,
                    activeCategory = decision.category,
                    decisionReason = if (returningFromVoice && !aiDetectedVoice) {
                        "Música detectada · Restaurado tu perfil Bluetooth asignado (${decision.appliedLabel})."
                    } else {
                        decision.reasonEs
                    },
                    currentUserBandsDb = appliedBands,
                    currentPreAmpOffsetDb = if (aiDetectedVoice) -2.5f else decision.preAmpOffsetDb,
                    isAutoVoiceClearActive = aiDetectedVoice,
                    isMessagingVoiceNoteActive = false,
                    activeVoiceNoteAppName = "",
                    isAnalyzingAi = false,
                    analyzingTrackTitle = "",
                    aiErrorMessage = decision.aiErrorMessage,
                    lastNetworkDiagnostic = decision.diagnostic,
                    isOnline = postNetSnap.isOnline,
                    networkTransportLabel = postNetSnap.transport.labelEs,
                    networkValidationNote = postNetSnap.statusDetailEs,
                    recentHybridAnalyses = updatedRecent
                )

                recomputeHardwareAndDsp(
                    smooth = true,
                    transitionDurationMs = AudioDspManager.AUTO_HYBRID_TRANSITION_MS
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Unexpected error analyzing track '$cleanTitle'", t)
                val diag = GeminiTrackClassifier.classifyThrowableToDiagnostic(t)
                _liveState.value = _liveState.value.copy(
                    isAnalyzingAi = false,
                    analyzingTrackTitle = "",
                    aiErrorMessage = diag.summaryEs,
                    lastNetworkDiagnostic = diag
                )
            }
        }
    }

    private fun activateTemporaryVoiceClearMode(ctx: TrackMetadataContext) {
        val current = _liveState.value
        if (!current.isAutoVoiceClearActive && !current.isMessagingVoiceNoteActive) {
            savedMusicSnapshot = MusicProfileSnapshot(
                userBandsDb = current.currentUserBandsDb,
                preAmpOffsetDb = current.currentPreAmpOffsetDb,
                activeProfileLabel = current.activeProfileLabel,
                decisionSource = current.decisionSource,
                activeCategory = current.activeCategory,
                decisionReason = current.decisionReason
            )
        }
        val voiceReason = "Podcast o video hablado detectado (${ctx.title}) · Volverá a tu perfil Bluetooth al sonar música."
        val voiceEntry = RecentHybridTrackAnalysis(
            songKey = normalizeSongKey(ctx.artist, ctx.title),
            title = ctx.title,
            artist = ctx.artist,
            appliedLabel = "🎙️ Claridad Vocal (Podcast)",
            source = DecisionSource.KEYWORD_OFFLINE,
            category = EqCategory.VOCAL_CLEAR,
            bandsDb = VOICE_CLEAR_CURVE_DB,
            subBassDb = VOICE_CLEAR_CURVE_DB.getOrElse(0) { -4.5f },
            punchDb = VOICE_CLEAR_CURVE_DB.getOrElse(2) { -1.5f },
            reasonEs = voiceReason
        )
        _liveState.value = current.copy(
            decisionSource = DecisionSource.KEYWORD_OFFLINE,
            activeProfileLabel = "🎙️ Claridad Vocal (Podcast)",
            activeCategory = EqCategory.VOCAL_CLEAR,
            decisionReason = voiceReason,
            currentUserBandsDb = VOICE_CLEAR_CURVE_DB,
            currentPreAmpOffsetDb = -2.5f,
            isAutoVoiceClearActive = true,
            isMessagingVoiceNoteActive = false,
            activeVoiceNoteAppName = "",
            isAnalyzingAi = false,
            aiErrorMessage = null,
            recentHybridAnalyses = mergeRecentHybridAnalyses(current.recentHybridAnalyses, voiceEntry)
        )
        recomputeHardwareAndDsp(smooth = true)
    }

    private fun activateMessagingVoiceNoteMode(packageName: String) {
        val current = _liveState.value
        val appLabel = friendlyAppLabel(packageName)
        if (!current.isAutoVoiceClearActive && !current.isMessagingVoiceNoteActive) {
            savedMusicSnapshot = MusicProfileSnapshot(
                userBandsDb = current.currentUserBandsDb,
                preAmpOffsetDb = current.currentPreAmpOffsetDb,
                activeProfileLabel = current.activeProfileLabel,
                decisionSource = current.decisionSource,
                activeCategory = current.activeCategory,
                decisionReason = current.decisionReason
            )
        }
        _liveState.value = current.copy(
            activeProfileLabel = "🎙️ Nota de Voz ($appLabel)",
            activeCategory = EqCategory.VOCAL_CLEAR,
            decisionReason = "Audio de $appLabel detectado · Graves <150 Hz recortados y voz 1.5–3.5 kHz nítida. Restaurará tu música al terminar.",
            currentUserBandsDb = CALL_VOICE_CLARITY_CURVE_DB,
            currentPreAmpOffsetDb = -3.5f,
            isAutoVoiceClearActive = true,
            isMessagingVoiceNoteActive = true,
            activeVoiceNoteAppName = appLabel,
            isAnalyzingAi = false,
            aiErrorMessage = null
        )
        recomputeHardwareAndDsp(smooth = false)
    }

    private fun restoreFromMessagingVoiceNoteIfNeeded(smooth: Boolean, reasonEs: String) {
        val snapshot = savedMusicSnapshot
        savedMusicSnapshot = null
        if (snapshot != null) {
            _liveState.value = _liveState.value.copy(
                currentUserBandsDb = snapshot.userBandsDb,
                currentPreAmpOffsetDb = snapshot.preAmpOffsetDb,
                activeProfileLabel = snapshot.activeProfileLabel,
                decisionSource = snapshot.decisionSource,
                activeCategory = snapshot.activeCategory,
                decisionReason = reasonEs,
                isAutoVoiceClearActive = false,
                isMessagingVoiceNoteActive = false,
                activeVoiceNoteAppName = ""
            )
        } else {
            _liveState.value = _liveState.value.copy(
                isAutoVoiceClearActive = false,
                isMessagingVoiceNoteActive = false,
                activeVoiceNoteAppName = ""
            )
        }
        recomputeHardwareAndDsp(smooth = smooth)
    }

    private fun restoreSavedMusicProfileIfNeeded(smooth: Boolean) {
        val snapshot = savedMusicSnapshot
        savedMusicSnapshot = null
        if (snapshot != null) {
            _liveState.value = _liveState.value.copy(
                currentUserBandsDb = snapshot.userBandsDb,
                currentPreAmpOffsetDb = snapshot.preAmpOffsetDb,
                activeProfileLabel = snapshot.activeProfileLabel,
                decisionSource = snapshot.decisionSource,
                activeCategory = snapshot.activeCategory,
                decisionReason = "Claridad Vocal desactivada · Restaurado perfil Bluetooth de música.",
                isAutoVoiceClearActive = false,
                isMessagingVoiceNoteActive = false,
                activeVoiceNoteAppName = ""
            )
        } else {
            _liveState.value = _liveState.value.copy(
                isAutoVoiceClearActive = false,
                isMessagingVoiceNoteActive = false,
                activeVoiceNoteAppName = ""
            )
        }
        recomputeHardwareAndDsp(smooth = smooth)
    }

    private fun activateCallVoiceClarityMode(callState: CallAudioModeState) {
        val current = _liveState.value
        if (!current.isCallVoiceClarityActive) {
            // Preserve the user's pre-call musical profile (if Auto Voice Clear was active, keep its saved music snapshot)
            savedCallMusicSnapshot = savedMusicSnapshot ?: MusicProfileSnapshot(
                userBandsDb = current.currentUserBandsDb,
                preAmpOffsetDb = current.currentPreAmpOffsetDb,
                activeProfileLabel = current.activeProfileLabel,
                decisionSource = current.decisionSource,
                activeCategory = current.activeCategory,
                decisionReason = current.decisionReason
            )
        }
        _liveState.value = current.copy(
            activeProfileLabel = "📞 Claridad de Voz (Llamada)",
            activeCategory = EqCategory.VOCAL_CLEAR,
            decisionReason = "${callState.modeLabel} activa · Graves <150 Hz atenuados y voz 1.5–3.5 kHz cristalina. Se restaurará tu música al colgar.",
            currentUserBandsDb = CALL_VOICE_CLARITY_CURVE_DB,
            currentPreAmpOffsetDb = -3.5f,
            isCallVoiceClarityActive = true,
            isMessagingVoiceNoteActive = false,
            activeVoiceNoteAppName = "",
            isAnalyzingAi = false,
            aiErrorMessage = null
        )
        recomputeHardwareAndDsp(smooth = false)
    }

    private fun restorePreCallMusicProfileIfNeeded(smooth: Boolean) {
        val snapshot = savedCallMusicSnapshot
        savedCallMusicSnapshot = null
        if (snapshot != null) {
            _liveState.value = _liveState.value.copy(
                currentUserBandsDb = snapshot.userBandsDb,
                currentPreAmpOffsetDb = snapshot.preAmpOffsetDb,
                activeProfileLabel = snapshot.activeProfileLabel,
                decisionSource = snapshot.decisionSource,
                activeCategory = snapshot.activeCategory,
                decisionReason = "Llamada finalizada · Restaurado tu perfil musical/Bluetooth (${snapshot.activeProfileLabel}).",
                isCallVoiceClarityActive = false,
                isAutoVoiceClearActive = false,
                isMessagingVoiceNoteActive = false,
                activeVoiceNoteAppName = ""
            )
        } else {
            _liveState.value = _liveState.value.copy(
                isCallVoiceClarityActive = false,
                isMessagingVoiceNoteActive = false,
                activeVoiceNoteAppName = ""
            )
        }
        recomputeHardwareAndDsp(smooth = smooth)
    }

    /**
     * Detects podcasts, interviews, audiobooks, talk shows, and spoken YouTube videos
     * from MediaSession metadata without affecting normal music tracks.
     */
    private fun isSpokenVoiceContent(ctx: TrackMetadataContext): Boolean {
        val pkg = ctx.packageName.orEmpty().lowercase()
        val spokenApps = setOf(
            "com.google.android.apps.podcasts",
            "au.com.shiftyjelly.pocketcasts",
            "com.audible.application",
            "com.ivoox.app",
            "com.bambuna.podcastaddict",
            "com.castbox.audiobook.radio.podcast"
        )
        if (pkg in spokenApps) return true

        val genre = ctx.genre.lowercase()
        if (genre.contains("podcast") || genre.contains("spoken") || genre.contains("speech") ||
            genre.contains("audiobook") || genre.contains("talk") || genre.contains("news")
        ) {
            return true
        }

        val combined = "${ctx.title} ${ctx.artist} ${ctx.album}".lowercase()
        val musicIndicators = listOf(
            "official video", "official audio", "music video", "video oficial", "audio oficial",
            "lyric", "letra", "remix", "vevo", "ft.", "feat.", "prod.", "dj ", "club mix",
            "album", "álbum", "phonk", "reggaeton", "reggaetón", "trap", "live session", "acoustic"
        )
        val hasStrongMusicHint = musicIndicators.any { combined.contains(it) }

        val spokenKeywords = listOf(
            "podcast", "episodio", "episode", "ep.", "entrevista", "interview", "charla",
            "ted talk", "noticias", "news", "debate", "documental", "audiolibro", "audiobook",
            "tutorial", "curso", "explicado", "historia de", "análisis", "analisis",
            "review", "reseña", "vlog", "reacción", "reaccion", "opinión", "opinion",
            "conferencia", "mesa redonda", "wild project", "jordi wild", "joe rogan",
            "leyendas legendarias", "la cotorrisa", "se regalan dudas", "creativo",
            "stand up", "monólogo", "monologo", "storytime", "unboxing", "resumen"
        )
        if (spokenKeywords.any { combined.contains(it) } && !hasStrongMusicHint) {
            return true
        }

        // Long YouTube videos (>= 12 min) without music indicators are typically podcasts/essays/talks
        if (pkg == "com.google.android.youtube" && ctx.durationMs >= 12L * 60_000L && !hasStrongMusicHint) {
            return true
        }

        return false
    }

    fun applyManualPreset(presetId: Long?) {
        manualEqOverrideLock = false
        manualEqPersistJob?.cancel()
        trackMetadataDebounceJob?.cancel()
        pendingDebouncedTrackKey = null
        if (presetId == null) {
            lastAutoProcessedTrackKey = null
            latestSettings = latestSettings.copy(
                manualPresetId = null,
                hasManualEqOverride = false
            )
        } else {
            latestSettings = latestSettings.copy(
                manualPresetId = presetId,
                hasManualEqOverride = false
            )
        }
        scope.launch {
            preferencesRepository.clearManualEqOverride()
            preferencesRepository.setManualPresetId(presetId)
            if (presetId != null) {
                val preset = repository.getPresetById(presetId)
                if (preset != null) {
                    savedMusicSnapshot = null
                    preferencesRepository.setExtraBassDb(preset.extraBassDb)
                    _liveState.value = _liveState.value.copy(
                        decisionSource = DecisionSource.MANUAL_PRESET,
                        activeProfileLabel = preset.name,
                        activeCategory = null,
                        decisionReason = preset.description.ifBlank { "Preset manual activo." },
                        currentUserBandsDb = preset.bandsCsv.parseBandsCsv(),
                        currentPreAmpOffsetDb = preset.preAmpOffsetDb,
                        isAutoVoiceClearActive = false,
                        aiErrorMessage = null
                    )
                    recomputeHardwareAndDsp(smooth = true)
                }
            } else {
                savedMusicSnapshot = null
                val ctx = lastTrackContext
                val state = _liveState.value
                when {
                    ctx != null && ctx.title.isNotBlank() -> {
                        analyzeAndApplyTrack(
                            title = ctx.title,
                            artist = ctx.artist,
                            sourceAppName = ctx.packageName?.let { friendlyAppLabel(it) },
                            detectedPackage = ctx.packageName,
                            album = ctx.album,
                            genre = ctx.genre,
                            durationMs = ctx.durationMs
                        )
                    }
                    state.currentTrackTitle.isNotBlank() -> {
                        analyzeAndApplyTrack(
                            title = state.currentTrackTitle,
                            artist = state.currentTrackArtist,
                            detectedPackage = state.detectedAppPackage
                        )
                    }
                    else -> {
                        _liveState.value = state.copy(
                            decisionSource = DecisionSource.KEYWORD_OFFLINE,
                            activeProfileLabel = "Auto Híbrido",
                            activeCategory = null,
                            isAutoVoiceClearActive = false,
                            aiErrorMessage = null,
                            decisionReason = "Modo Auto-Híbrido activo · Esperando cambio de canción en Spotify o YouTube."
                        )
                        MediaMonitorService.refreshActiveSessionsIfConnected()
                    }
                }
            }
        }
    }

    fun clearManualOverrideForAiAnalysis() {
        manualEqOverrideLock = false
        manualEqPersistJob?.cancel()
        trackMetadataDebounceJob?.cancel()
        pendingDebouncedTrackKey = null
        lastAutoProcessedTrackKey = null
        latestSettings = latestSettings.copy(
            manualPresetId = null,
            hasManualEqOverride = false
        )
    }

    fun updateLiveBand(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0..9) return
        val updated = _liveState.value.currentUserBandsDb.toMutableList()
        if (updated.size != 10) return
        updated[bandIndex] = gainDb.coerceIn(-12f, 12f)
        manualEqOverrideLock = true
        trackMetadataDebounceJob?.cancel()
        trackAnalysisJob?.cancel()
        _liveState.value = _liveState.value.copy(
            currentUserBandsDb = updated,
            decisionSource = DecisionSource.MANUAL_PRESET,
            activeProfileLabel = "Ajuste Personalizado",
            decisionReason = "Ajuste Personalizado activo · Bandas y perillas protegidas mientras editas.",
            isAnalyzingAi = false,
            analyzingTrackTitle = ""
        )
        applyLiveBandsFastPath(intArrayOf(bandIndex))
        persistManualEqToDataStore(updated, immediate = false)
        scheduleDebouncedDspSync()
    }

    /**
     * Rotary Hardware Knob 1: Sub-Bass (31 Hz & 62 Hz linked smoothly).
     */
    fun updateSubBassKnob(gainDb: Float) {
        val clamped = gainDb.coerceIn(-6f, 12f)
        val updated = _liveState.value.currentUserBandsDb.toMutableList()
        if (updated.size != 10) return
        updated[0] = clamped
        updated[1] = (clamped * 0.90f).coerceIn(-12f, 12f)
        manualEqOverrideLock = true
        trackMetadataDebounceJob?.cancel()
        trackAnalysisJob?.cancel()
        _liveState.value = _liveState.value.copy(
            currentUserBandsDb = updated,
            decisionSource = DecisionSource.MANUAL_PRESET,
            activeProfileLabel = "Ajuste Personalizado",
            decisionReason = "Ajuste Personalizado activo · Sub-Bass protegido.",
            isAnalyzingAi = false,
            analyzingTrackTitle = ""
        )
        applyLiveBandsFastPath(intArrayOf(0, 1))
        persistManualEqToDataStore(updated, immediate = false)
        scheduleDebouncedDspSync()
    }

    /**
     * Rotary Hardware Knob 2: Punch (125 Hz).
     */
    fun updatePunchKnob(gainDb: Float) {
        val clamped = gainDb.coerceIn(-6f, 12f)
        val updated = _liveState.value.currentUserBandsDb.toMutableList()
        if (updated.size != 10) return
        updated[2] = clamped
        manualEqOverrideLock = true
        trackMetadataDebounceJob?.cancel()
        trackAnalysisJob?.cancel()
        _liveState.value = _liveState.value.copy(
            currentUserBandsDb = updated,
            decisionSource = DecisionSource.MANUAL_PRESET,
            activeProfileLabel = "Ajuste Personalizado",
            decisionReason = "Ajuste Personalizado activo · Punch protegido.",
            isAnalyzingAi = false,
            analyzingTrackTitle = ""
        )
        applyLiveBandsFastPath(intArrayOf(2))
        persistManualEqToDataStore(updated, immediate = false)
        scheduleDebouncedDspSync()
    }

    /**
     * Fast-path in-memory Extra Bass drag update (updates 31/62/125 Hz + PreAmp directly
     * on DynamicsProcessing without touching DataStore or Tile/Widget IPC per pixel).
     */
    fun updateExtraBassLive(db: Float) {
        liveExtraBassOverrideDb = db.coerceIn(0f, 8f)
        applyLiveBandsFastPath(intArrayOf(0, 1, 2))
    }

    /**
     * Zero-glitch fast-path live drag for "🎧 Amplitud Estéreo (3D Soundstage)" (0%..100%).
     * Adjusts ONLY PostEq (2 kHz - 8 kHz) while keeping sub-bass (<120 Hz) centered and punchy.
     */
    fun updateStereoWidthLive(percent: Float) {
        val clampedPercent = percent.coerceIn(0f, 100f)
        liveStereoWidthOverridePercent = clampedPercent
        val state = _liveState.value
        val hwProfile = state.activeHardwareProfile ?: resolveActiveHardwareProfile(state)
        val headphoneProfile = isHeadphoneHardwareProfile(hwProfile, state.connectedDevice)
        val effectiveSmartStereo = latestSettings.smartStereoEnabled &&
            !state.isAutoVoiceClearActive &&
            !state.isCallVoiceClarityActive
        dspManager.updateStereoWidthFast(
            widthAmount = clampedPercent / 100f,
            smartStereoEnabled = effectiveSmartStereo,
            isHeadphoneProfile = headphoneProfile
        )
    }

    /**
     * Zero-glitch fast-path live drag for fine Left/Right Stereo Balance (-3.0 dB .. +3.0 dB in 0.2 dB steps).
     */
    fun updateBalanceLive(balanceDb: Float) {
        val snapped = AudioDspManager.snapBalanceDb(balanceDb)
        liveBalanceOverrideDb = snapped
        dspManager.updateBalanceFast(snapped)
    }

    /**
     * Fast-path in-memory Spotify/YouTube per-app gain offset drag update (updates master inputGain directly).
     */
    fun updatePerAppGainLive(isSpotify: Boolean, db: Float) {
        val clamped = db.coerceIn(-6f, 6f)
        if (isSpotify) {
            liveSpotifyGainOverrideDb = clamped
        } else {
            liveYoutubeGainOverrideDb = clamped
        }
        applyLiveBandsFastPath(intArrayOf())
    }

    private fun persistManualEqToDataStore(
        bands: List<Float>,
        immediate: Boolean
    ) {
        if (!initialized || bands.size != 10) return
        val csv = bands.toBandsCsv()
        val subBass = bands.getOrElse(0) { 0f }
        val punch = bands.getOrElse(2) { 0f }
        manualEqPersistJob?.cancel()
        manualEqPersistJob = scope.launch {
            if (!immediate) {
                delay(40L)
            }
            preferencesRepository.saveManualEqOverride(
                bandsCsv = csv,
                subBassDb = subBass,
                punchDb = punch
            )
        }
    }

    /**
     * Called when the user releases an EQ fader, rotary knob, or gain slider to flush
     * manual EQ adjustments immediately to DataStore and refresh Quick Settings Tile / Home Widget.
     */
    fun commitInteractiveDspChanges() {
        debouncedSyncJob?.cancel()
        if (initialized && manualEqOverrideLock) {
            persistManualEqToDataStore(_liveState.value.currentUserBandsDb, immediate = true)
        }
        scope.launch {
            if (!initialized) return@launch
            BassAiQuickTileService.requestTileUpdate(appContext)
            BassAiAppWidgetProvider.requestWidgetUpdate(appContext)
        }
    }

    private fun scheduleDebouncedDspSync() {
        if (_liveState.value.isSmartBatteryEcoActive) return
        debouncedSyncJob?.cancel()
        debouncedSyncJob = scope.launch {
            delay(350L)
            if (!initialized) return@launch
            BassAiQuickTileService.requestTileUpdate(appContext)
            BassAiAppWidgetProvider.requestWidgetUpdate(appContext)
        }
    }

    fun setMomentaryBypass(bypassed: Boolean) {
        dspManager.setMomentaryBypass(bypassed)
        if (initialized) {
            val telemetry = dspManager.telemetry.value
            visualizerEngine.updateDspContext(
                appliedBandsDb = telemetry.appliedBandsDb,
                inputGainDb = telemetry.inputGainDb,
                limiterEnabled = latestSettings.limiterEnabled,
                dspEffectiveOn = telemetry.isEnabled && !bypassed,
                mbcLowPostGainDb = telemetry.mbcLowPostGainDb,
                limiterThresholdDb = telemetry.limiterCeilingDb,
                limiterRatio = telemetry.limiterRatio,
                isMomentaryBypassed = bypassed
            )
            BassAiQuickTileService.requestTileUpdate(appContext)
        }
    }

    fun setLimiterDebugDiagnosticsEnabled(enabled: Boolean) {
        _liveState.value = _liveState.value.copy(showLimiterDebugDiagnostics = enabled)
    }

    fun updatePreGainTrimLive(preGainTrimDb: Float) {
        val snapped = AudioDspManager.snapPreGainTrimDb(preGainTrimDb)
        _liveState.value = _liveState.value.copy(preGainTrimDb = snapped)
        if (initialized) {
            dspManager.updatePreGainTrimFast(
                preGainTrimDb = snapped,
                autoHeadroomTrimEnabled = _liveState.value.autoHeadroomTrimEnabled
            )
        }
    }

    fun setAutoHeadroomTrimEnabled(enabled: Boolean) {
        _liveState.value = _liveState.value.copy(autoHeadroomTrimEnabled = enabled)
        if (initialized) {
            dspManager.updatePreGainTrimFast(
                preGainTrimDb = _liveState.value.preGainTrimDb,
                autoHeadroomTrimEnabled = enabled
            )
        }
    }

    fun setSubsonicFilter25HzLive(enabled: Boolean) {
        dspManager.updateSubsonicFilter25HzFast(enabled)
    }

    fun setVisualizerUiActive(active: Boolean) {
        if (!initialized) return
        visualizerEngine.setUiActive(active, _liveState.value.activeAudioSessionId)
    }

    fun onAudioPermissionChanged() {
        if (!initialized) return
        visualizerEngine.onPermissionChanged(_liveState.value.activeAudioSessionId)
    }

    fun notifyPlaybackResumed(resumedPackageName: String? = null) {
        scope.launch {
            clearMessagingVoiceNoteOnMusicResume(resumedPackageName)
            ensureSessionContinuityOnPlaybackChange()
        }
    }

    fun resetFlatBands() {
        val flatBands = List(10) { 0f }
        manualEqOverrideLock = true
        _liveState.value = _liveState.value.copy(
            currentUserBandsDb = flatBands,
            currentPreAmpOffsetDb = 0f,
            decisionSource = DecisionSource.MANUAL_PRESET,
            activeProfileLabel = "Plano (0 dB)"
        )
        persistManualEqToDataStore(flatBands, immediate = true)
        recomputeHardwareAndDsp(smooth = true)
    }

    fun clearAiError() {
        _liveState.value = _liveState.value.copy(aiErrorMessage = null)
    }

    fun refreshBluetoothDevices() {
        bluetoothDetector.refreshDevices()
        val duplicateEffects = if (_liveState.value.isSmartBatteryEcoActive) {
            _liveState.value.detectedSystemAudioEffects
        } else {
            SystemAudioEffectDetector.detectPotentialDuplicateEffects()
        }
        val netSnap = networkMonitor.refreshNow()
        _liveState.value = _liveState.value.copy(
            isNotificationAccessGranted = MediaMonitorService.isNotificationListenerEnabled(appContext),
            detectedSystemAudioEffects = duplicateEffects
        )
        applyNetworkSnapshotToState(netSnap)
    }

    private fun refreshSessionAttachment() {
        val latestEntry = synchronized(openAppSessions) {
            openAppSessions.entries.lastOrNull()
        }
        val activeSessionId: Int
        if (latestEntry != null) {
            val (sessionId, pkg) = latestEntry
            activeSessionId = sessionId
            dspManager.attachToSession(sessionId = sessionId, isGlobal = false)
            _liveState.value = _liveState.value.copy(
                detectedAppPackage = pkg,
                detectedAppLabel = friendlyAppLabel(pkg),
                activeAudioSessionId = sessionId,
                isGlobalFallbackActive = false
            )
        } else if (latestSettings.globalFallbackMode) {
            activeSessionId = 0
            dspManager.attachToSession(sessionId = 0, isGlobal = true)
            _liveState.value = _liveState.value.copy(
                detectedAppPackage = _liveState.value.detectedAppPackage,
                detectedAppLabel = _liveState.value.detectedAppPackage?.let { friendlyAppLabel(it) }
                    ?: "Modo Global (Sesión 0)",
                activeAudioSessionId = 0,
                isGlobalFallbackActive = true
            )
        } else {
            activeSessionId = -1
            dspManager.attachToSession(sessionId = -1, isGlobal = false)
            _liveState.value = _liveState.value.copy(
                detectedAppPackage = null,
                detectedAppLabel = "Esperando Spotify / YouTube",
                activeAudioSessionId = -1,
                isGlobalFallbackActive = false
            )
        }
        visualizerEngine.attachToSession(activeSessionId)
    }

    suspend fun cycleNextPresetFromTile(): String {
        val presets = repository.getAllPresetsSnapshot()
        if (presets.isEmpty()) return _liveState.value.activeProfileLabel
        val currentId = latestSettings.manualPresetId
        val nextPreset = if (currentId == null) {
            presets.first()
        } else {
            val idx = presets.indexOfFirst { it.id == currentId }
            if (idx < 0 || idx >= presets.lastIndex) null else presets[idx + 1]
        }
        applyManualPreset(nextPreset?.id)
        val appliedLabel = nextPreset?.name ?: "Auto Híbrido"
        BassAiQuickTileService.requestTileUpdate(appContext)
        BassAiAppWidgetProvider.requestWidgetUpdate(appContext)
        return appliedLabel
    }

    suspend fun toggleBassBoostFromWidget() {
        val current = preferencesRepository.settingsFlow.first()
        if (!current.dspEnabled) {
            preferencesRepository.setDspEnabled(true)
            preferencesRepository.setExtraBassDb(4.5f)
        } else if (current.extraBassDb >= 1.5f) {
            preferencesRepository.setExtraBassDb(0.0f)
        } else {
            preferencesRepository.setExtraBassDb(4.5f)
        }
        BassAiAppWidgetProvider.requestWidgetUpdate(appContext)
    }

    private fun ensureSessionContinuityOnPlaybackChange() {
        val latestEntry = synchronized(openAppSessions) {
            openAppSessions.entries.lastOrNull()
        }
        if (latestEntry != null) {
            dspManager.ensureHealthyAttachment(sessionId = latestEntry.key, isGlobal = false)
            visualizerEngine.attachToSession(latestEntry.key)
        } else if (latestSettings.globalFallbackMode) {
            dspManager.ensureHealthyAttachment(sessionId = 0, isGlobal = true)
            visualizerEngine.attachToSession(0)
        }
    }

    private fun resolveActiveAppGainOffsetDb(state: LiveEngineState): Float {
        val pkg = state.detectedAppPackage.orEmpty()
        val label = state.detectedAppLabel
        return when {
            pkg == "com.spotify.music" || label.equals("Spotify", ignoreCase = true) ->
                liveSpotifyGainOverrideDb ?: latestSettings.spotifyGainOffsetDb
            pkg == "com.google.android.youtube" ||
                pkg == "com.google.android.apps.youtube.music" ||
                label.contains("YouTube", ignoreCase = true) ->
                liveYoutubeGainOverrideDb ?: latestSettings.youtubeGainOffsetDb
            else -> 0f
        }
    }

    private fun isHeadphoneHardwareProfile(
        hwProfile: HardwareProfileEntity?,
        device: ConnectedAudioDevice
    ): Boolean {
        if (hwProfile?.highPassCut31Hz == true || hwProfile?.id == HardwareProfileIds.BLUETOOTH_SPEAKER_BASS) {
            return false
        }
        if (hwProfile?.id == HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC || hwProfile?.id?.startsWith("AUTOEQ_") == true) {
            return true
        }
        return device.transportType == AudioTransportType.WIRED_HEADSET ||
            device.transportType == AudioTransportType.BLUETOOTH_A2DP ||
            device.transportType == AudioTransportType.BLUETOOTH_LE
    }

    private fun resolveActiveHardwareProfile(state: LiveEngineState): HardwareProfileEntity? {
        val desiredHwId = if (latestSettings.selectedHardwareProfileId == HardwareProfileIds.AUTO) {
            state.connectedDevice.matchedHardwareProfileId
        } else {
            latestSettings.selectedHardwareProfileId
        }
        return hardwareProfilesCache.firstOrNull { it.id == desiredHwId }
            ?: hardwareProfilesCache.firstOrNull { it.id == HardwareProfileIds.NEUTRAL_CUSTOM }
    }

    private fun buildDspTargetProfile(
        state: LiveEngineState,
        hwProfile: HardwareProfileEntity?
    ): DspTargetProfile {
        val isVoiceOverride = state.isAutoVoiceClearActive ||
            state.isCallVoiceClarityActive ||
            state.isMessagingVoiceNoteActive
        // During Auto Voice Clear, Messaging Voice Notes, or Calls, bypass heavy bass hardware curves & Extra Bass
        // so spoken vocals stay ultra-crisp, returning cleanly to the assigned Bluetooth profile when done.
        val effectiveHwProfile = if (isVoiceOverride) {
            hardwareProfilesCache.firstOrNull { it.id == HardwareProfileIds.NEUTRAL_CUSTOM }
        } else {
            hwProfile
        }
        val loudness31 = if (latestSettings.dynamicLoudnessEnabled && !isVoiceOverride) latestLoudness.boost31HzDb else 0f
        val loudness62 = if (latestSettings.dynamicLoudnessEnabled && !isVoiceOverride) latestLoudness.boost62HzDb else 0f
        val appGainOffset = if (state.isCallVoiceClarityActive || state.isMessagingVoiceNoteActive) {
            0f
        } else {
            resolveActiveAppGainOffsetDb(state)
        }
        val headphoneProfile = isHeadphoneHardwareProfile(hwProfile, state.connectedDevice)
        val effectiveExtraBass = if (isVoiceOverride) 0f else (liveExtraBassOverrideDb ?: latestSettings.extraBassDb)
        val effectiveStereoWidth = if (isVoiceOverride) {
            0f
        } else {
            ((liveStereoWidthOverridePercent ?: latestSettings.stereoWidthPercent) / 100f).coerceIn(0f, 1f)
        }

        val activeBalanceDb = AudioDspManager.snapBalanceDb(
            liveBalanceOverrideDb ?: hwProfile?.balanceDb ?: 0f
        )

        return DspTargetProfile(
            userBandsDb = state.currentUserBandsDb,
            hardwareProfile = effectiveHwProfile,
            extraBassDb = effectiveExtraBass,
            preAmpOffsetDb = state.currentPreAmpOffsetDb,
            mbcEnabled = latestSettings.mbcEnabled && !isVoiceOverride,
            limiterEnabled = latestSettings.limiterEnabled,
            subsonicFilter25HzEnabled = latestSettings.subsonicFilter25HzEnabled ||
                state.isCallVoiceClarityActive ||
                state.isMessagingVoiceNoteActive,
            smartStereoEnabled = latestSettings.smartStereoEnabled && !isVoiceOverride,
            stereoWidthAmount = effectiveStereoWidth,
            isHeadphoneProfile = headphoneProfile,
            appGainOffsetDb = appGainOffset,
            loudnessBoost31HzDb = loudness31,
            loudnessBoost62HzDb = loudness62,
            volumePercent = latestLoudness.volumePercent,
            balanceDb = activeBalanceDb,
            preGainTrimDb = state.preGainTrimDb,
            autoHeadroomTrimEnabled = state.autoHeadroomTrimEnabled
        )
    }

    private fun applyLiveBandsFastPath(changedIndices: IntArray) {
        val state = _liveState.value
        val hwProfile = state.activeHardwareProfile ?: resolveActiveHardwareProfile(state)
        dspManager.updateLiveBandsFast(
            target = buildDspTargetProfile(state, hwProfile),
            changedIndices = changedIndices
        )
    }

    private fun recomputeHardwareAndDsp(
        smooth: Boolean,
        transitionDurationMs: Long = AudioDspManager.DEFAULT_TRANSITION_MS,
        fadeInFromMuted: Boolean = false
    ) {
        val state = _liveState.value
        val hwProfile = resolveActiveHardwareProfile(state)

        if (state.activeHardwareProfile != hwProfile) {
            _liveState.value = _liveState.value.copy(activeHardwareProfile = hwProfile)
        }

        dspManager.applyProfile(
            target = buildDspTargetProfile(_liveState.value, hwProfile),
            smoothTransition = smooth,
            transitionDurationMs = transitionDurationMs,
            fadeInFromMuted = fadeInFromMuted
        )
        BassAiQuickTileService.requestTileUpdate(appContext)
        BassAiAppWidgetProvider.requestWidgetUpdate(appContext)
    }

    fun mergeRecentHybridAnalyses(
        existing: List<RecentHybridTrackAnalysis>,
        latest: RecentHybridTrackAnalysis,
        maxItems: Int = 3
    ): List<RecentHybridTrackAnalysis> =
        (listOf(latest) + existing.filterNot { it.songKey == latest.songKey }).take(maxItems)

    fun friendlyAppLabel(packageName: String): String = when (packageName) {
        "com.spotify.music" -> "Spotify"
        "com.google.android.youtube" -> "YouTube"
        "com.google.android.apps.youtube.music" -> "YouTube Music"
        "com.aspiro.tidal" -> "TIDAL"
        "com.apple.android.music" -> "Apple Music"
        "deezer.android.app" -> "Deezer"
        "com.whatsapp" -> "WhatsApp"
        "com.whatsapp.w4b" -> "WhatsApp Business"
        "org.telegram.messenger" -> "Telegram"
        "com.facebook.orca" -> "Messenger"
        else -> packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}

/**
 * NotificationListenerService + MediaSessionManager monitor that automatically detects
 * live track title and artist from Spotify, YouTube, and user-added media apps in background.
 */
class MediaMonitorService : NotificationListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSessionManager: MediaSessionManager? = null
    private val activeControllers = LinkedHashMap<String, Pair<MediaController, MediaController.Callback>>()
    private var sessionsListenerRegistered = false

    private val componentName by lazy {
        ComponentName(this, MediaMonitorService::class.java)
    }

    private val activeSessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            syncMediaControllers(controllers.orEmpty())
        }

    override fun onCreate() {
        super.onCreate()
        BassAiEngineHub.ensureInitialized(applicationContext)
        // Ensure physical VOLUME_CHANGED_ACTION, AudioManager call-mode listener, and battery saver monitor are active
        BassAiEngineHub.loudnessMonitor.start()
        BassAiEngineHub.callModeMonitor.start()
        BassAiEngineHub.batterySaverMonitor.start()
        mediaSessionManager = getSystemService(MediaSessionManager::class.java)

        // Re-sync controllers whenever monitored package list changes in DataStore
        serviceScope.launch {
            BassAiEngineHub.preferencesRepository.settingsFlow.collect {
                if (sessionsListenerRegistered) {
                    refreshActiveMediaSessions()
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "NotificationListenerService connected")
        activeServiceInstance = this
        BassAiEngineHub.ensureInitialized(applicationContext)
        BassAiEngineHub.onServiceStateChanged(true)
        registerMediaSessionListener()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.d(TAG, "NotificationListenerService disconnected")
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
        unregisterMediaSessionListener()
        BassAiEngineHub.onServiceStateChanged(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == applicationContext.packageName) return
        val monitored = BassAiEngineHub.latestSettings.monitoredPackages
        val isMessagingVoiceApp = pkg in BassAiEngineHub.MESSAGING_VOICE_NOTE_PACKAGES

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return
        val isMediaNotification = extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
            notification.category == Notification.CATEGORY_TRANSPORT

        if (!isMediaNotification && pkg !in monitored && !isMessagingVoiceApp) return
        if (!isMediaNotification) return

        // Refresh MediaSessionManager controllers first (most accurate source)
        refreshActiveMediaSessions()

        // Messaging apps only control voice-note vocal clarity; never overwrite Spotify/YouTube track metadata
        if (isMessagingVoiceApp) return

        // If an active MediaController for this package already publishes metadata, trust MediaSession over notification extras
        val hasControllerMetadata = activeControllers.values.any { (ctrl, _) ->
            ctrl.packageName == pkg && ctrl.metadata != null
        }
        if (hasControllerMetadata) return

        // Secondary fallback directly from notification extras if controller hasn't published yet
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val artist = (
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            )?.trim().orEmpty()

        if (title.isNotBlank()) {
            BassAiEngineHub.onTrackMetadataDetected(
                context = applicationContext,
                title = title,
                artist = artist,
                packageName = pkg
            )
        }
    }

    override fun onDestroy() {
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
        unregisterMediaSessionListener()
        BassAiEngineHub.onServiceStateChanged(false)
        super.onDestroy()
    }

    private fun registerMediaSessionListener() {
        val manager = mediaSessionManager ?: return
        if (sessionsListenerRegistered) {
            refreshActiveMediaSessions()
            return
        }
        try {
            manager.addOnActiveSessionsChangedListener(activeSessionsChangedListener, componentName)
            sessionsListenerRegistered = true
            refreshActiveMediaSessions()
        } catch (se: SecurityException) {
            Log.w(TAG, "Notification listener permission not yet active for MediaSessionManager", se)
        } catch (e: Exception) {
            Log.e(TAG, "Failed registering OnActiveSessionsChangedListener", e)
        }
    }

    private fun unregisterMediaSessionListener() {
        try {
            if (sessionsListenerRegistered) {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsChangedListener)
                sessionsListenerRegistered = false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error removing OnActiveSessionsChangedListener", e)
        }
        clearAllControllers()
    }

    private fun refreshActiveMediaSessions() {
        val manager = mediaSessionManager ?: return
        try {
            val controllers = manager.getActiveSessions(componentName)
            syncMediaControllers(controllers)
        } catch (se: SecurityException) {
            Log.w(TAG, "Cannot query active sessions without listener access", se)
        } catch (e: Exception) {
            Log.w(TAG, "Error querying active MediaSessions", e)
        }
    }

    private fun syncMediaControllers(controllers: List<MediaController>) {
        val monitored = BassAiEngineHub.latestSettings.monitoredPackages
        val messagingPackages = BassAiEngineHub.MESSAGING_VOICE_NOTE_PACKAGES
        val selfPackage = applicationContext.packageName
        val filtered = controllers.filter { ctrl ->
            val pkg = ctrl.packageName
            if (pkg == selfPackage) return@filter false
            val pb = ctrl.playbackState?.state
            val isActivelyPlaying = pb == PlaybackState.STATE_PLAYING || pb == PlaybackState.STATE_BUFFERING
            pkg in monitored || pkg in messagingPackages || isActivelyPlaying
        }
        val activeKeys = filtered.map { controllerKey(it) }.toSet()

        // Remove stale controllers
        val staleKeys = activeControllers.keys.filter { it !in activeKeys }
        staleKeys.forEach { key ->
            activeControllers.remove(key)?.let { (controller, cb) ->
                if (controller.packageName in messagingPackages) {
                    BassAiEngineHub.onMessagingVoiceNoteStateChanged(controller.packageName, isPlaying = false)
                }
                try {
                    controller.unregisterCallback(cb)
                } catch (_: Exception) {
                }
            }
        }

        // Register callbacks for new controllers & inspect playing state immediately
        filtered.forEach { controller ->
            val key = controllerKey(controller)
            val isMessagingApp = controller.packageName in messagingPackages
            if (!activeControllers.containsKey(key)) {
                val callback = object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        if (!isMessagingApp) {
                            extractAndEmitMetadata(
                                packageName = controller.packageName,
                                metadata = metadata,
                                playbackState = controller.playbackState,
                                allowPausedDuringTransition = true
                            )
                        }
                    }

                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        if (isMessagingApp) {
                            val playing = state?.state == PlaybackState.STATE_PLAYING ||
                                state?.state == PlaybackState.STATE_BUFFERING
                            BassAiEngineHub.onMessagingVoiceNoteStateChanged(controller.packageName, isPlaying = playing)
                        } else if (state?.state == PlaybackState.STATE_PLAYING ||
                            state?.state == PlaybackState.STATE_BUFFERING
                        ) {
                            BassAiEngineHub.notifyPlaybackResumed(controller.packageName)
                            extractAndEmitMetadata(
                                packageName = controller.packageName,
                                metadata = controller.metadata,
                                playbackState = state,
                                allowPausedDuringTransition = false
                            )
                        } else if (state?.state == PlaybackState.STATE_STOPPED) {
                            BassAiEngineHub.onPlaybackStopped(controller.packageName)
                        }
                    }
                }
                try {
                    controller.registerCallback(callback)
                    activeControllers[key] = controller to callback
                } catch (e: Exception) {
                    Log.w(TAG, "Failed registering MediaController callback for ${controller.packageName}", e)
                }
            }

            // Immediately process currently playing session
            val pbState = controller.playbackState
            if (isMessagingApp) {
                val playing = pbState?.state == PlaybackState.STATE_PLAYING ||
                    pbState?.state == PlaybackState.STATE_BUFFERING
                BassAiEngineHub.onMessagingVoiceNoteStateChanged(controller.packageName, isPlaying = playing)
            } else if (pbState?.state == PlaybackState.STATE_PLAYING ||
                pbState?.state == PlaybackState.STATE_BUFFERING ||
                pbState == null
            ) {
                if (pbState?.state == PlaybackState.STATE_PLAYING) {
                    BassAiEngineHub.notifyPlaybackResumed(controller.packageName)
                }
                extractAndEmitMetadata(
                    packageName = controller.packageName,
                    metadata = controller.metadata,
                    playbackState = pbState,
                    allowPausedDuringTransition = false
                )
            }
        }
    }

    private fun extractAndEmitMetadata(
        packageName: String,
        metadata: MediaMetadata?,
        playbackState: PlaybackState?,
        allowPausedDuringTransition: Boolean = false
    ) {
        if (metadata == null) return
        val pbCode = playbackState?.state
        val validPlayback = when {
            playbackState == null -> true
            pbCode == PlaybackState.STATE_PLAYING ||
                pbCode == PlaybackState.STATE_BUFFERING ||
                pbCode == PlaybackState.STATE_NONE ||
                pbCode == PlaybackState.STATE_CONNECTING ||
                pbCode == PlaybackState.STATE_SKIPPING_TO_NEXT ||
                pbCode == PlaybackState.STATE_SKIPPING_TO_PREVIOUS ||
                pbCode == PlaybackState.STATE_FAST_FORWARDING ||
                pbCode == PlaybackState.STATE_REWINDING -> true
            allowPausedDuringTransition && pbCode == PlaybackState.STATE_PAUSED -> true
            else -> false
        }
        if (!validPlayback) {
            return
        }

        val title = (
            metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            )?.trim().orEmpty()

        val artist = (
            metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_AUTHOR)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            )?.trim().orEmpty()

        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)?.trim().orEmpty()
        val genre = metadata.getString(MediaMetadata.METADATA_KEY_GENRE)?.trim().orEmpty()
        val durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L)

        val rawArt = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val scaledArt = rawArt?.let { bmp ->
            val maxDim = 256
            if (bmp.width > maxDim || bmp.height > maxDim) {
                val scale = maxDim.toFloat() / maxOf(bmp.width, bmp.height).toFloat()
                Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bmp
            }
        }

        if (title.isNotBlank()) {
            Log.d(TAG, "MediaSession detected [$packageName]: $artist - $title (album=$album, genre=$genre, dur=${durationMs}ms)")
            BassAiEngineHub.onTrackMetadataDetected(
                context = applicationContext,
                title = title,
                artist = artist,
                packageName = packageName,
                albumArt = scaledArt,
                album = album,
                genre = genre,
                durationMs = durationMs
            )
        }
    }

    private fun clearAllControllers() {
        activeControllers.values.forEach { (controller, cb) ->
            try {
                controller.unregisterCallback(cb)
            } catch (_: Exception) {
            }
        }
        activeControllers.clear()
    }

    private fun controllerKey(controller: MediaController): String =
        "${controller.packageName}:${controller.sessionToken.hashCode()}"

    companion object {
        @Volatile
        private var activeServiceInstance: MediaMonitorService? = null

        fun refreshActiveSessionsIfConnected() {
            val svc = activeServiceInstance ?: return
            svc.serviceScope.launch {
                svc.refreshActiveMediaSessions()
            }
        }

        fun isNotificationListenerEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            return enabled.contains(context.packageName)
        }

        fun openNotificationListenerSettings(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not open Notification Listener settings", e)
            }
        }

        fun requestRebindIfGranted(context: Context) {
            if (!isNotificationListenerEnabled(context)) return
            try {
                requestRebind(ComponentName(context, MediaMonitorService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Failed requesting NotificationListenerService rebind", e)
            }
        }
    }
}
