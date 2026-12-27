package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.EqPresetEntity
import com.example.data.local.HardwareProfileEntity
import com.example.data.model.DecisionSource
import com.example.data.model.HardwareProfileIds
import com.example.dsp.AudioDspManager
import com.example.dsp.AudioTransportType
import com.example.dsp.BassToneCalibrator
import com.example.dsp.SpectrumMeterState
import com.example.dsp.ToneCalibrationState
import com.example.service.AiNetworkDiagnostic
import com.example.service.AiNetworkStatus
import com.example.service.RecentHybridTrackAnalysis
import com.example.ui.BassAiUiState
import com.example.ui.components.MiniEqCurveSparkline
import com.example.ui.components.TenBandEqualizerDeck
import com.example.ui.components.bassReactiveAccentColor
import com.example.ui.components.computeBassIntensity
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.abs

@Composable
fun StudioTabContent(
    uiState: BassAiUiState,
    spectrumFlow: StateFlow<SpectrumMeterState>,
    toneCalibrationFlow: StateFlow<ToneCalibrationState>,
    onToggleDsp: (Boolean) -> Unit,
    onToggleStrictOffline: (Boolean) -> Unit,
    onToggleDynamicLoudness: (Boolean) -> Unit,
    onToggleSubsonicFilter25Hz: (Boolean) -> Unit,
    onToggleAutoVoiceClear: (Boolean) -> Unit,
    onToggleCallVoiceClarity: (Boolean) -> Unit,
    onSelectCalibrationFrequency: (Int) -> Unit,
    onPlayCalibrationTone: (Int) -> Unit,
    onStopCalibrationTone: () -> Unit,
    onSelectHardwareProfile: (String) -> Unit,
    onRefreshBluetooth: () -> Unit,
    onSelectPreset: (Long?) -> Unit,
    onBandChanged: (Int, Float) -> Unit,
    onBandChangeFinished: () -> Unit,
    onSubBassKnobChanged: (Float) -> Unit,
    onPunchKnobChanged: (Float) -> Unit,
    onKnobChangeFinished: () -> Unit,
    onExtraBassChanged: (Float) -> Unit,
    onExtraBassChangeFinished: (Float) -> Unit,
    onStereoWidthChanged: (Float) -> Unit,
    onStereoWidthChangeFinished: (Float) -> Unit,
    onStereoBalanceChanged: (Float) -> Unit,
    onStereoBalanceChangeFinished: (Float) -> Unit,
    onResetStereoBalance: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onResetFlat: () -> Unit,
    onOpenSavePresetDialog: () -> Unit,
    onAnalyzeTrack: (String, String) -> Unit,
    onRetryConnection: () -> Unit,
    onDismissAiError: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var trackTitleInput by rememberSaveable { mutableStateOf("") }
    var trackArtistInput by rememberSaveable { mutableStateOf("") }
    var showOutputPickerDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Immersive OLED "Now Playing" Card with Blurred Album Art
        item(key = "studio_now_playing", contentType = "now_playing_card") {
            ImmersiveNowPlayingCard(
                uiState = uiState,
                onToggleDsp = onToggleDsp,
                onRefreshBluetooth = onRefreshBluetooth,
                onOpenOutputPicker = { showOutputPickerDialog = true }
            )
        }

        // 1b. Notification Listener Permission Banner for automatic MediaSession detection
        if (!uiState.liveState.isNotificationAccessGranted) {
            item(key = "studio_notif_banner", contentType = "permission_banner") {
                NotificationAccessBannerCard(onOpenSettings = onOpenNotificationSettings)
            }
        }

        // 1c. Compact Card of the Last 3 Auto-Híbrido Analyzed Songs + Applied AI Curve
        item(key = "studio_recent_hybrid_tracks", contentType = "recent_hybrid_tracks") {
            RecentHybridTracksCard(
                recentTracks = uiState.liveState.recentHybridAnalyses,
                isManualPinned = uiState.settings.manualPresetId != null || uiState.settings.hasManualEqOverride,
                strictOffline = uiState.settings.strictOfflineMode
            )
        }

        // 2. Strict Offline, Subsonic 25 Hz Filter, Fletcher-Munson Loudness & Auto Voice Clear Quick Switches
        item(key = "studio_quick_toggles", contentType = "quick_toggles") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SubsonicFilter25HzToggleCard(
                    enabled = uiState.settings.subsonicFilter25HzEnabled,
                    onToggle = onToggleSubsonicFilter25Hz
                )
                StrictOfflineToggleCard(
                    strictOffline = uiState.settings.strictOfflineMode,
                    isOnline = uiState.liveState.isOnline,
                    networkTransportLabel = uiState.liveState.networkTransportLabel,
                    networkValidationNote = uiState.liveState.networkValidationNote,
                    diagnostic = uiState.liveState.lastNetworkDiagnostic,
                    onToggle = onToggleStrictOffline,
                    onRetryConnection = onRetryConnection
                )
                AdaptiveLoudnessToggleCard(
                    enabled = uiState.settings.dynamicLoudnessEnabled,
                    volumePercent = uiState.dspTelemetry.volumePercent,
                    loudnessBoostDb = uiState.dspTelemetry.loudnessBoostDb,
                    onToggle = onToggleDynamicLoudness
                )
                AutoVoiceClearToggleCard(
                    enabled = uiState.settings.autoVoiceClearModeEnabled,
                    isVoiceOverrideActive = uiState.liveState.isAutoVoiceClearActive,
                    isMessagingVoiceNoteActive = uiState.liveState.isMessagingVoiceNoteActive,
                    activeVoiceNoteAppName = uiState.liveState.activeVoiceNoteAppName,
                    assignedBluetoothProfileName = uiState.liveState.activeHardwareProfile?.name ?: "Perfil Bluetooth",
                    onToggle = onToggleAutoVoiceClear
                )
                CallVoiceClarityToggleCard(
                    enabled = uiState.settings.callVoiceClarityEnabled,
                    isCallClarityActive = uiState.liveState.isCallVoiceClarityActive,
                    assignedBluetoothProfileName = uiState.liveState.activeHardwareProfile?.name ?: "Perfil Bluetooth",
                    onToggle = onToggleCallVoiceClarity
                )
            }
        }

        // 3. AI / Network Error Banner (Separates API/network failures from offline cache + quick Retry)
        item(key = "studio_ai_error", contentType = "ai_error_banner") {
            AnimatedVisibility(visible = !uiState.liveState.aiErrorMessage.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_error_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = uiState.liveState.aiErrorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onDismissAiError) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Cerrar aviso de error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            FilledTonalButton(
                                onClick = onRetryConnection,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_error_retry_connection_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Reintentar conexión")
                            }
                        }
                    }
                }
            }
        }

        // 4. Quick Presets Horizontal Carousel
        item(key = "studio_preset_carousel", contentType = "preset_carousel") {
            QuickPresetCarousel(
                presets = uiState.presets,
                selectedManualPresetId = uiState.settings.manualPresetId,
                hasManualEqOverride = uiState.settings.hasManualEqOverride,
                onSelectPreset = onSelectPreset
            )
        }

        // 5. Interactive OLED Studio Console (Bezier Curve + Isolated Live FFT + Limiter LED + A/B Bypass + Knobs + 10-Band EQ)
        item(key = "studio_eq_deck", contentType = "eq_console") {
            TenBandEqualizerDeck(
                userBandsDb = uiState.liveState.currentUserBandsDb,
                telemetry = uiState.dspTelemetry,
                spectrumFlow = spectrumFlow,
                limiterEnabled = uiState.settings.limiterEnabled,
                extraBassDb = uiState.settings.extraBassDb,
                stereoWidthPercent = uiState.settings.stereoWidthPercent,
                smartStereoEnabled = uiState.settings.smartStereoEnabled,
                isVoiceClearActive = uiState.liveState.isAutoVoiceClearActive || uiState.liveState.isCallVoiceClarityActive,
                onBandChanged = onBandChanged,
                onBandChangeFinished = onBandChangeFinished,
                onSubBassKnobChanged = onSubBassKnobChanged,
                onPunchKnobChanged = onPunchKnobChanged,
                onKnobChangeFinished = onKnobChangeFinished,
                onExtraBassChanged = onExtraBassChanged,
                onExtraBassChangeFinished = onExtraBassChangeFinished,
                onStereoWidthChanged = onStereoWidthChanged,
                onStereoWidthChangeFinished = onStereoWidthChangeFinished,
                onRequestAudioPermission = onRequestAudioPermission,
                onResetFlat = onResetFlat,
                onSavePresetClick = onOpenSavePresetDialog
            )
        }

        // 5a. Audiophile Left / Right Stereo Balance (-3.0 dB to +3.0 dB in 0.2 dB steps, saved per Bluetooth profile)
        item(key = "studio_lr_balance", contentType = "lr_balance_card") {
            StereoBalanceCalibrationCard(
                balanceDb = uiState.liveState.activeHardwareProfile?.balanceDb ?: uiState.dspTelemetry.balanceDb,
                activeProfileName = uiState.liveState.activeHardwareProfile?.name ?: uiState.liveState.connectedDevice.deviceName,
                onBalanceChanged = onStereoBalanceChanged,
                onBalanceChangeFinished = onStereoBalanceChangeFinished,
                onResetBalance = onResetStereoBalance
            )
        }

        // 5b. Clean 3-Second Bass Sine Wave Calibrator (35 Hz / 55 Hz / 80 Hz / 120 Hz)
        item(key = "studio_bass_calibrator", contentType = "bass_calibrator") {
            BassFrequencyCalibratorCard(
                toneCalibrationFlow = toneCalibrationFlow,
                onSelectFrequency = onSelectCalibrationFrequency,
                onPlayTone = onPlayCalibrationTone,
                onStopTone = onStopCalibrationTone
            )
        }

        // 6. Hybrid Track Analyzer (Room -> Artist -> Gemini AI -> Offline Keywords)
        item(key = "studio_track_analyzer", contentType = "track_analyzer") {
            HybridTrackAnalyzerCard(
                titleInput = trackTitleInput,
                artistInput = trackArtistInput,
                isAnalyzing = uiState.liveState.isAnalyzingAi,
                strictOffline = uiState.settings.strictOfflineMode,
                onTitleChange = { trackTitleInput = it },
                onArtistChange = { trackArtistInput = it },
                onAnalyzeClick = {
                    onAnalyzeTrack(trackTitleInput, trackArtistInput)
                }
            )
        }

        item(key = "studio_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(16.dp)) }
    }

    if (showOutputPickerDialog) {
        AudioOutputPickerDialog(
            selectedProfileId = uiState.settings.selectedHardwareProfileId,
            connectedDeviceName = uiState.liveState.connectedDevice.deviceName,
            hardwareProfiles = uiState.hardwareProfiles,
            onSelectProfile = { profileId ->
                onSelectHardwareProfile(profileId)
                showOutputPickerDialog = false
            },
            onDismiss = { showOutputPickerDialog = false }
        )
    }
}

@Composable
private fun ImmersiveNowPlayingCard(
    uiState: BassAiUiState,
    onToggleDsp: (Boolean) -> Unit,
    onRefreshBluetooth: () -> Unit,
    onOpenOutputPicker: () -> Unit
) {
    val live = uiState.liveState
    val dspEnabled = uiState.settings.dspEnabled
    val isBypassed = uiState.dspTelemetry.isMomentaryBypassed

    val bassIntensity = remember(uiState.dspTelemetry.appliedBandsDb) {
        computeBassIntensity(uiState.dspTelemetry.appliedBandsDb)
    }
    val dynamicAccent = bassReactiveAccentColor(bassIntensity)
    val albumBitmap = remember(live.albumArtBitmap) { live.albumArtBitmap?.asImageBitmap() }

    val (sourceColor, sourceBg, sourceIcon) = when (live.decisionSource) {
        DecisionSource.AI_ONLINE -> Triple(
            MaterialTheme.colorScheme.secondary,
            MaterialTheme.colorScheme.secondaryContainer,
            Icons.Rounded.AutoAwesome
        )
        DecisionSource.AI_FALLBACK_OFFLINE -> Triple(
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer,
            Icons.Rounded.WarningAmber
        )
        DecisionSource.ROOM_SONG_CACHE,
        DecisionSource.ROOM_ARTIST_CACHE,
        DecisionSource.KEYWORD_OFFLINE -> Triple(
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.tertiaryContainer,
            Icons.Rounded.Memory
        )
        DecisionSource.MANUAL_PRESET -> Triple(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primaryContainer,
            Icons.Rounded.Tune
        )
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = if (dspEnabled && !isBypassed) {
                        listOf(
                            dynamicAccent.copy(alpha = 0.7f),
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f),
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                    } else {
                        listOf(MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.outline)
                    }
                ),
                shape = MaterialTheme.shapes.large
            )
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Blurred Album Art background (METADATA_KEY_ALBUM_ART) or ambient OLED studio banner
            if (albumBitmap != null) {
                Image(
                    bitmap = albumBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.42f,
                    modifier = Modifier
                        .matchParentSize()
                        .blur(26.dp)
                )
            } else {
                Image(
                    painter = painterResource(id = R.drawable.img_dsp_header_1797962383384),
                    contentDescription = stringResource(R.string.cd_studio_banner),
                    contentScale = ContentScale.Crop,
                    alpha = 0.25f,
                    modifier = Modifier
                        .matchParentSize()
                        .blur(8.dp)
                )
            }

            // Dynamic OLED Dark Studio gradient scrim reactive to bass intensity
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.background.copy(alpha = 0.58f),
                                dynamicAccent.copy(alpha = if (dspEnabled) 0.10f else 0.02f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Top Status Badges + Power Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = sourceBg.copy(alpha = 0.92f),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.testTag("decision_source_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = sourceIcon,
                                    contentDescription = null,
                                    tint = sourceColor,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = live.decisionSource.labelEs,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = sourceColor,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Surface(
                            color = when {
                                isBypassed -> MaterialTheme.colorScheme.tertiaryContainer
                                dspEnabled -> dynamicAccent.copy(alpha = 0.18f)
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = when {
                                    isBypassed -> "BYPASS A/B"
                                    dspEnabled -> stringResource(R.string.status_dsp_active)
                                    else -> stringResource(R.string.status_dsp_bypassed)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    isBypassed -> MaterialTheme.colorScheme.tertiary
                                    dspEnabled -> dynamicAccent
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }

                        if (live.isSmartBatteryEcoActive) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.testTag("studio_battery_eco_pill")
                            ) {
                                Text(
                                    text = "🌿 ECO ${live.batteryPercent}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { onToggleDsp(!dspEnabled) },
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (dspEnabled) dynamicAccent
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                            .testTag("dsp_power_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = stringResource(R.string.cd_toggle_dsp),
                            tint = if (dspEnabled) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }

                // Now Playing Row: Album Cover Art Thumbnail + Track Info + Active EQ Profile
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .border(
                                1.dp,
                                dynamicAccent.copy(alpha = 0.55f),
                                RoundedCornerShape(14.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (albumBitmap != null) {
                            Image(
                                bitmap = albumBitmap,
                                contentDescription = "Carátula de ${live.currentTrackTitle}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Album,
                                contentDescription = "Carátula de reproducción",
                                tint = dynamicAccent,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val primaryHeadline = if (live.currentTrackTitle.isNotBlank()) {
                            "🎵 ${live.currentTrackTitle} · ${live.activeProfileLabel}"
                        } else {
                            live.activeProfileLabel
                        }
                        val accentSubtitle = when {
                            live.currentTrackArtist.isNotBlank() ->
                                "${live.currentTrackArtist} · ${live.decisionSource.labelEs}"
                            live.currentTrackTitle.isNotBlank() ->
                                live.decisionSource.labelEs
                            live.isNotificationAccessGranted ->
                                "Escuchando Spotify y YouTube automáticamente"
                            else ->
                                "Modo Estudio · Ajuste DSP en tiempo real"
                        }
                        val isDuplicateNotifHint = !live.isNotificationAccessGranted &&
                            live.decisionReason.contains("notificaciones", ignoreCase = true)
                        val cleanReason = when {
                            isDuplicateNotifHint ->
                                "Ecualización activa; activa Acceso a Notificaciones abajo para lectura automática."
                            live.decisionReason.isNotBlank() &&
                                !live.decisionReason.equals(accentSubtitle, ignoreCase = true) ->
                                live.decisionReason
                            else -> ""
                        }

                        Text(
                            text = primaryHeadline,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = accentSubtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = dynamicAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (cleanReason.isNotBlank()) {
                            Text(
                                text = cleanReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = live.isAnalyzingAi) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f),
                                RoundedCornerShape(10.dp)
                            )
                            .testTag("auto_hybrid_analyzing_indicator")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            val targetSongLabel = live.analyzingTrackTitle.ifBlank { live.currentTrackTitle }
                            Text(
                                text = "🤖 Analizando: $targetSongLabel...",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Full-width vertically stacked App/Session & Audio Output Selector rows
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Row 1: App / Active Audio Session (full width)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.90f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                RoundedCornerShape(12.dp)
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "APP / SESIÓN",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = live.detectedAppLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = if (live.isGlobalFallbackActive) {
                                        "Global #0"
                                    } else if (live.activeAudioSessionId >= 0) {
                                        "Sesión #${live.activeAudioSessionId}"
                                    } else {
                                        "En espera"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    // Row 2: Audio Output & Hardware Profile Selector (full width with "Cambiar" button)
                    val deviceIcon = when {
                        uiState.settings.selectedHardwareProfileId == HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC ->
                            Icons.Rounded.Headphones
                        uiState.settings.selectedHardwareProfileId == HardwareProfileIds.BLUETOOTH_SPEAKER_BASS ->
                            Icons.Rounded.Speaker
                        live.connectedDevice.transportType == AudioTransportType.BLUETOOTH_A2DP ||
                            live.connectedDevice.transportType == AudioTransportType.BLUETOOTH_LE ->
                            Icons.Rounded.BluetoothAudio
                        live.connectedDevice.transportType == AudioTransportType.WIRED_HEADSET ->
                            Icons.Rounded.Headphones
                        else -> Icons.Rounded.Speaker
                    }

                    val outputModeLabel = if (uiState.settings.selectedHardwareProfileId == HardwareProfileIds.AUTO) {
                        "SALIDA AUTO · ${live.activeHardwareProfile?.name ?: "Perfil Neutro"}"
                    } else {
                        "SALIDA FIJADA · ${live.activeHardwareProfile?.name ?: "Perfil Neutro"}"
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.90f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f),
                                RoundedCornerShape(12.dp)
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = deviceIcon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = outputModeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    val codecLabel = live.connectedDevice.activeCodecLabel
                                    if (live.connectedDevice.isBluetooth && !codecLabel.isNullOrBlank()) {
                                        val isHiResCodec = codecLabel.equals("LDAC", ignoreCase = true) ||
                                            codecLabel.contains("HD", ignoreCase = true) ||
                                            codecLabel.equals("LC3", ignoreCase = true) ||
                                            codecLabel.contains("LHDC", ignoreCase = true)
                                        val codecBg = if (isHiResCodec) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                                        } else {
                                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f)
                                        }
                                        val codecFg = if (isHiResCodec) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.secondary
                                        }
                                        Surface(
                                            color = codecBg,
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier.testTag("bluetooth_codec_badge")
                                        ) {
                                            Text(
                                                text = codecLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = codecFg,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = live.connectedDevice.deviceName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!live.lastRestoredBtVolumeNote.isNullOrBlank() && live.connectedDevice.isBluetooth) {
                                    Text(
                                        text = live.lastRestoredBtVolumeNote,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("bt_restored_volume_note")
                                    )
                                }
                            }
                            IconButton(
                                onClick = onRefreshBluetooth,
                                modifier = Modifier.testTag("refresh_bluetooth_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.cd_refresh_bt),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            FilledTonalButton(
                                onClick = onOpenOutputPicker,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .wrapContentWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("change_audio_output_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapHoriz,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Cambiar",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    // Discreet warning strip if competing system audio enhancers (Dolby/Dirac/SoundAlive/etc.) are detected
                    if (live.detectedSystemAudioEffects.isNotEmpty()) {
                        val effectsSummary = live.detectedSystemAudioEffects.joinToString(", ")
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.34f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f),
                                    RoundedCornerShape(10.dp)
                                )
                                .testTag("duplicate_audio_effects_notice")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = "Aviso de efectos de audio del sistema",
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Efecto del sistema detectado ($effectsSummary): desactívalo en Ajustes de sonido para evitar ganancia doble sobre BassAI EQ.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioOutputPickerDialog(
    selectedProfileId: String,
    connectedDeviceName: String,
    hardwareProfiles: List<HardwareProfileEntity>,
    onSelectProfile: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Cambiar Salida de Audio",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Elige el perfil acústico para tu Altavoz, Audífonos Bluetooth o Bocina:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Automatic detection option
                AudioOutputOptionRow(
                    title = "Automático ($connectedDeviceName)",
                    subtitle = "Detecta Bluetooth, audífonos o altavoz automáticamente",
                    icon = Icons.Rounded.BluetoothAudio,
                    selected = selectedProfileId == HardwareProfileIds.AUTO,
                    onClick = { onSelectProfile(HardwareProfileIds.AUTO) },
                    testTag = "output_option_auto"
                )

                hardwareProfiles.forEach { profile ->
                    val optionIcon = when (profile.id) {
                        HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC -> Icons.Rounded.Headphones
                        HardwareProfileIds.BLUETOOTH_SPEAKER_BASS -> Icons.Rounded.Speaker
                        HardwareProfileIds.NEUTRAL_CUSTOM -> Icons.Rounded.Speaker
                        else -> Icons.Rounded.Headphones
                    }
                    val displayTitle = when (profile.id) {
                        HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC -> "Audífonos Bluetooth · ${profile.name}"
                        HardwareProfileIds.BLUETOOTH_SPEAKER_BASS -> "Bocina · ${profile.name}"
                        HardwareProfileIds.NEUTRAL_CUSTOM -> "Altavoz / Neutro · ${profile.name}"
                        else -> profile.name
                    }
                    AudioOutputOptionRow(
                        title = displayTitle,
                        subtitle = profile.subtitle,
                        icon = optionIcon,
                        selected = selectedProfileId == profile.id,
                        onClick = { onSelectProfile(profile.id) },
                        testTag = "output_option_${profile.id}"
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cerrar")
            }
        }
    )
}

@Composable
private fun AudioOutputOptionRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .border(
                1.dp,
                if (selected) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                },
                RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            RadioButton(
                selected = selected,
                onClick = onClick
            )
        }
    }
}

@Composable
private fun RecentHybridTracksCard(
    recentTracks: List<RecentHybridTrackAnalysis>,
    isManualPinned: Boolean,
    strictOffline: Boolean
) {
    val visibleTracks = recentTracks.take(3)
    val accent = MaterialTheme.colorScheme.secondary

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                accent.copy(alpha = if (visibleTracks.isNotEmpty()) 0.45f else 0.28f),
                MaterialTheme.shapes.medium
            )
            .testTag("recent_hybrid_tracks_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "🤖 Últimas Canciones · Auto-Híbrido",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = if (isManualPinned) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f)
                    },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = when {
                            isManualPinned -> "Modo Manual"
                            strictOffline -> "Solo Offline"
                            else -> "Auto Activo"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isManualPinned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            accent
                        },
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            if (visibleTracks.isEmpty()) {
                Text(
                    text = "Reproduce música en Spotify o YouTube para ver aquí las últimas 3 pistas detectadas y la curva aplicada por la IA.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                visibleTracks.forEachIndexed { index, track ->
                    val rowAccent = when (track.source) {
                        DecisionSource.AI_ONLINE -> MaterialTheme.colorScheme.primary
                        DecisionSource.AI_FALLBACK_OFFLINE -> MaterialTheme.colorScheme.error
                        DecisionSource.ROOM_SONG_CACHE,
                        DecisionSource.ROOM_ARTIST_CACHE,
                        DecisionSource.KEYWORD_OFFLINE -> MaterialTheme.colorScheme.secondary
                        DecisionSource.MANUAL_PRESET -> MaterialTheme.colorScheme.tertiary
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.92f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                RoundedCornerShape(10.dp)
                            )
                            .testTag("recent_hybrid_track_$index")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = if (track.artist.isNotBlank()) {
                                        "${track.title} · ${track.artist}"
                                    } else {
                                        track.title
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%s · %s · Sub %+.1f / Punch %+.1f dB",
                                        track.appliedLabel,
                                        track.source.labelEs,
                                        track.subBassDb,
                                        track.punchDb
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = rowAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            MiniEqCurveSparkline(
                                bandsDb = track.bandsDb,
                                accentColor = rowAccent,
                                modifier = Modifier
                                    .width(72.dp)
                                    .height(28.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationAccessBannerCard(
    onOpenSettings: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f),
                MaterialTheme.shapes.medium
            )
            .clickable(onClick = onOpenSettings)
            .testTag("notification_access_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.NotificationsActive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Activar detección automática (MediaSession)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Toca aquí para conceder acceso a notificaciones y leer carátulas, canciones y artistas de Spotify/YouTube",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("grant_notification_access_button")
            ) {
                Text("Activar")
            }
        }
    }
}

@Composable
private fun StrictOfflineToggleCard(
    strictOffline: Boolean,
    isOnline: Boolean,
    networkTransportLabel: String,
    networkValidationNote: String,
    diagnostic: AiNetworkDiagnostic,
    onToggle: (Boolean) -> Unit,
    onRetryConnection: () -> Unit
) {
    val hasApiFailure = !strictOffline && diagnostic.isFailure && diagnostic.status != AiNetworkStatus.NO_INTERNET
    val statusBorderColor = when {
        strictOffline -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)
        hasApiFailure -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
        isOnline -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.50f)
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    }
    Surface(
        color = if (strictOffline) {
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, statusBorderColor, MaterialTheme.shapes.medium)
            .clickable { onToggle(!strictOffline) }
            .testTag("strict_offline_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = when {
                        strictOffline -> Icons.Rounded.CloudOff
                        hasApiFailure -> Icons.Rounded.WarningAmber
                        isOnline -> Icons.Rounded.AutoAwesome
                        else -> Icons.Rounded.CloudOff
                    },
                    contentDescription = null,
                    tint = when {
                        strictOffline -> MaterialTheme.colorScheme.tertiary
                        hasApiFailure -> MaterialTheme.colorScheme.error
                        isOnline -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.strict_offline_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when {
                            strictOffline ->
                                "100% Offline: Room + Reglas locales sin usar datos"
                            hasApiFailure ->
                                "Red activa ($networkTransportLabel) · ${diagnostic.summaryEs}"
                            isOnline ->
                                "IA Online lista ($networkTransportLabel) · Caché Room primero, IA en pistas nuevas"
                            else ->
                                "Sin internet ($networkValidationNote) · Operando en respaldo local"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasApiFailure) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = strictOffline,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onTertiary,
                        checkedTrackColor = MaterialTheme.colorScheme.tertiary
                    ),
                    modifier = Modifier.testTag("strict_offline_switch")
                )
            }

            if (!strictOffline && (!isOnline || hasApiFailure)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = diagnostic.detailMessage?.takeIf { it.isNotBlank() } ?: networkValidationNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onRetryConnection,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("studio_retry_connection_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Reintentar")
                    }
                }
            }
        }
    }
}

@Composable
private fun AdaptiveLoudnessToggleCard(
    enabled: Boolean,
    volumePercent: Int,
    loudnessBoostDb: Float,
    onToggle: (Boolean) -> Unit
) {
    Surface(
        color = if (enabled) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (enabled) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                },
                MaterialTheme.shapes.medium
            )
            .clickable { onToggle(!enabled) }
            .testTag("studio_loudness_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Hearing,
                contentDescription = null,
                tint = if (enabled) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Loudness Adaptativo (Fletcher-Munson)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (enabled) {
                        String.format(
                            java.util.Locale.US,
                            "Vol. %d%% · 31/62 Hz: %+.1f dB (+2.5 dB <45%% · 0 dB 45–75%% · atenúa >75%%)",
                            volumePercent,
                            loudnessBoostDb
                        )
                    } else {
                        "Desactivado · Sin compensación de bajos por volumen"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                    checkedTrackColor = MaterialTheme.colorScheme.secondary
                ),
                modifier = Modifier.testTag("studio_loudness_switch")
            )
        }
    }
}

@Composable
private fun AutoVoiceClearToggleCard(
    enabled: Boolean,
    isVoiceOverrideActive: Boolean,
    isMessagingVoiceNoteActive: Boolean,
    activeVoiceNoteAppName: String,
    assignedBluetoothProfileName: String,
    onToggle: (Boolean) -> Unit
) {
    val activeOverride = isVoiceOverrideActive || isMessagingVoiceNoteActive
    val activeAccent = if (activeOverride) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondary
    }

    Surface(
        color = when {
            activeOverride -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.50f)
            enabled -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                when {
                    activeOverride -> MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                    enabled -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                },
                MaterialTheme.shapes.medium
            )
            .clickable { onToggle(!enabled) }
            .testTag("studio_auto_voice_clear_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.RecordVoiceOver,
                contentDescription = null,
                tint = if (enabled) activeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "🎙️ Claridad de Voz Automática",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when {
                        isMessagingVoiceNoteActive ->
                            "NOTA DE VOZ (${activeVoiceNoteAppName.ifBlank { "Mensajería" }}) · Graves <150 Hz recortados y 1.5–3.5 kHz nítidos (volverá a $assignedBluetoothProfileName)"
                        isVoiceOverrideActive ->
                            "ACTIVO AHORA · Podcast/voz detectado (volverá a $assignedBluetoothProfileName con música)"
                        enabled ->
                            "Activo en notas de voz (WhatsApp, Telegram, Messenger), llamadas y podcasts · Restaura $assignedBluetoothProfileName al instante"
                        else ->
                            "Desactivado · Mantener ecualización musical en notas de voz y podcasts"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (activeOverride) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = activeAccent
                ),
                modifier = Modifier.testTag("studio_auto_voice_clear_switch")
            )
        }
    }
}

@Composable
private fun CallVoiceClarityToggleCard(
    enabled: Boolean,
    isCallClarityActive: Boolean,
    assignedBluetoothProfileName: String,
    onToggle: (Boolean) -> Unit
) {
    val activeAccent = if (isCallClarityActive) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondary
    }

    Surface(
        color = when {
            isCallClarityActive -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.52f)
            enabled -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                when {
                    isCallClarityActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
                    enabled -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                },
                MaterialTheme.shapes.medium
            )
            .clickable { onToggle(!enabled) }
            .testTag("studio_call_voice_clarity_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.PhoneInTalk,
                contentDescription = null,
                tint = if (enabled) activeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "📞 Claridad de Voz en Llamadas (Auto)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when {
                        isCallClarityActive ->
                            "EN LLAMADA · Graves <150 Hz atenuados y voz 1.5–3.5 kHz cristalina (restaurará $assignedBluetoothProfileName al colgar)"
                        enabled ->
                            "Detecta llamadas telefónicas/VoIP (atenúa <150 Hz · realza 1.5–3.5 kHz) y restaura tu música al colgar"
                        else ->
                            "Desactivado · Sin cambio automático de perfil en llamadas"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isCallClarityActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = activeAccent
                ),
                modifier = Modifier.testTag("studio_call_voice_clarity_switch")
            )
        }
    }
}

@Composable
private fun SubsonicFilter25HzToggleCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val activeAccent = MaterialTheme.colorScheme.primary
    Surface(
        color = if (enabled) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.34f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (enabled) {
                    activeAccent.copy(alpha = 0.58f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                },
                MaterialTheme.shapes.medium
            )
            .clickable { onToggle(!enabled) }
            .testTag("studio_subsonic_25hz_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = if (enabled) activeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "🛡️ Filtro Subsónico (25 Hz)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (enabled) {
                        "Activo · Corta infrasonidos <25 Hz (-12 dB) antes del Sub-Bass para bajos limpios sin vibración sucia"
                    } else {
                        "Desactivado · Permite paso completo de frecuencias infrasónicas <25 Hz"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = activeAccent
                ),
                modifier = Modifier.testTag("studio_subsonic_25hz_switch")
            )
        }
    }
}

/**
 * Audiophile Left / Right Stereo Balance card (-3.0 dB to +3.0 dB in 0.2 dB steps)
 * with 1-tap 0.0 dB Center button, persisted per Bluetooth / hardware profile in Room.
 */
@Composable
private fun StereoBalanceCalibrationCard(
    balanceDb: Float,
    activeProfileName: String,
    onBalanceChanged: (Float) -> Unit,
    onBalanceChangeFinished: (Float) -> Unit,
    onResetBalance: () -> Unit
) {
    var localBalance by remember { mutableFloatStateOf(AudioDspManager.snapBalanceDb(balanceDb)) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(balanceDb) {
        if (!isDragging) {
            localBalance = AudioDspManager.snapBalanceDb(balanceDb)
        }
    }

    val isCentered = abs(localBalance) < 0.05f
    val accent = if (isCentered) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    val readoutText = when {
        isCentered -> "Centrado · 0.0 dB"
        localBalance < 0f -> String.format(Locale.US, "L +%.1f dB", abs(localBalance))
        else -> String.format(Locale.US, "R +%.1f dB", localBalance)
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                accent.copy(alpha = if (isCentered) 0.35f else 0.65f),
                MaterialTheme.shapes.large
            )
            .testTag("stereo_balance_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Balance Estéreo (L / R)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Guardado en: $activeProfileName · Pasos de 0.2 dB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = {
                        localBalance = 0f
                        onResetBalance()
                    },
                    enabled = !isCentered,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .wrapContentWidth()
                        .heightIn(min = 48.dp)
                        .testTag("reset_balance_button")
                ) {
                    Text(
                        text = "Centrar 0.0 dB",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "L ◀",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (localBalance < -0.05f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
                Slider(
                    value = localBalance,
                    onValueChange = { raw ->
                        isDragging = true
                        val snapped = AudioDspManager.snapBalanceDb(raw)
                        localBalance = snapped
                        onBalanceChanged(snapped)
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        val snapped = AudioDspManager.snapBalanceDb(localBalance)
                        localBalance = snapped
                        onBalanceChangeFinished(snapped)
                    },
                    valueRange = AudioDspManager.BALANCE_MIN_DB..AudioDspManager.BALANCE_MAX_DB,
                    steps = 29, // Exact 0.2 dB increments from -3.0 dB to +3.0 dB (31 ticks)
                    colors = SliderDefaults.colors(
                        thumbColor = accent,
                        activeTrackColor = accent,
                        inactiveTrackColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("stereo_balance_slider")
                )
                Text(
                    text = "▶ R",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (localBalance > 0.05f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "-3.0 dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    color = accent.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = readoutText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = "+3.0 dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Isolated Studio Bass Calibration Sine Generator (35 Hz / 55 Hz / 80 Hz / 120 Hz for 3 seconds).
 * Collects [toneCalibrationFlow] inside its own scope so progress ticks never recompose the EQ deck.
 */
@Composable
private fun BassFrequencyCalibratorCard(
    toneCalibrationFlow: StateFlow<ToneCalibrationState>,
    onSelectFrequency: (Int) -> Unit,
    onPlayTone: (Int) -> Unit,
    onStopTone: () -> Unit
) {
    val calibrationState by toneCalibrationFlow.collectAsStateWithLifecycle()
    val accentColor = if (calibrationState.isPlaying) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondary
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                accentColor.copy(alpha = if (calibrationState.isPlaying) 0.7f else 0.4f),
                MaterialTheme.shapes.large
            )
            .testTag("bass_calibrator_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "Calibrador de Graves (Tono Seno · 3 s)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Genera una onda seno limpia para calibrar respuesta de audífonos y bocinas",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Selectable bass test frequencies: 35 Hz, 55 Hz, 80 Hz, 120 Hz
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BassToneCalibrator.SUPPORTED_FREQUENCIES_HZ.forEach { freqHz ->
                    val selected = calibrationState.selectedFrequencyHz == freqHz
                    val isPlayingThis = calibrationState.isPlaying && calibrationState.activeFrequencyHz == freqHz
                    FilterChip(
                        selected = selected || isPlayingThis,
                        onClick = {
                            onSelectFrequency(freqHz)
                            if (calibrationState.isPlaying) {
                                onPlayTone(freqHz)
                            }
                        },
                        label = {
                            Text(
                                text = "$freqHz Hz",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected || isPlayingThis) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = if (isPlayingThis) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            selectedLabelColor = if (isPlayingThis) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondary
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("bass_tone_chip_$freqHz")
                    )
                }
            }

            if (calibrationState.isPlaying) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Emitiendo seno puro de ${calibrationState.activeFrequencyHz ?: calibrationState.selectedFrequencyHz} Hz...",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f s", calibrationState.remainingSeconds),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { calibrationState.progress },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .testTag("bass_tone_progress")
                    )
                }
            }

            Button(
                onClick = {
                    if (calibrationState.isPlaying) {
                        onStopTone()
                    } else {
                        onPlayTone(calibrationState.selectedFrequencyHz)
                    }
                },
                colors = if (calibrationState.isPlaying) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("play_bass_tone_button")
            ) {
                Icon(
                    imageVector = if (calibrationState.isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (calibrationState.isPlaying) {
                        "Detener tono de calibración"
                    } else {
                        "Probar frecuencia de graves"
                    },
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (calibrationState.isPlaying) {
                        "Detener Tono (${calibrationState.activeFrequencyHz ?: calibrationState.selectedFrequencyHz} Hz)"
                    } else {
                        "🎛️ Probar Frecuencia de Graves (${calibrationState.selectedFrequencyHz} Hz · 3 s)"
                    }
                )
            }
        }
    }
}

@Composable
private fun QuickPresetCarousel(
    presets: List<EqPresetEntity>,
    selectedManualPresetId: Long?,
    hasManualEqOverride: Boolean,
    onSelectPreset: (Long?) -> Unit
) {
    val isAutoHybridActive = selectedManualPresetId == null && !hasManualEqOverride
    val isCustomManualActive = selectedManualPresetId == null && hasManualEqOverride

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Selector Rápido Offline",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = when {
                    selectedManualPresetId != null -> "Preset Fijado"
                    hasManualEqOverride -> "Ajuste Personalizado"
                    else -> "Auto Híbrido Activo"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (isAutoHybridActive) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("quick_presets_carousel")
        ) {
            item(key = "preset_chip_auto_key", contentType = "preset_chip") {
                FilterChip(
                    selected = isAutoHybridActive,
                    onClick = { onSelectPreset(null) },
                    label = {
                        Text(
                            text = "Auto Híbrido",
                            style = MaterialTheme.typography.labelLarge
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.secondary,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.secondary
                    ),
                    modifier = Modifier.testTag("preset_chip_auto")
                )
            }

            if (isCustomManualActive) {
                item(key = "preset_chip_custom_manual_key", contentType = "preset_chip") {
                    FilterChip(
                        selected = true,
                        onClick = { onSelectPreset(null) },
                        label = {
                            Text(
                                text = "Ajuste Personalizado",
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.testTag("preset_chip_custom_manual")
                    )
                }
            }

            items(
                items = presets,
                key = { it.id },
                contentType = { "preset_chip" }
            ) { preset ->
                val isSelected = selectedManualPresetId == preset.id
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectPreset(preset.id) },
                    label = {
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.labelLarge
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier.testTag("preset_chip_${preset.id}")
                )
            }
        }
    }
}

@Composable
private fun HybridTrackAnalyzerCard(
    titleInput: String,
    artistInput: String,
    isAnalyzing: Boolean,
    strictOffline: Boolean,
    onTitleChange: (String) -> Unit,
    onArtistChange: (String) -> Unit,
    onAnalyzeClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                MaterialTheme.shapes.large
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Column {
                    Text(
                        text = "Analizador Híbrido Manual",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Prueba cualquier canción o artista en la cascada Room -> IA -> Reglas Offline",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = titleInput,
                onValueChange = onTitleChange,
                label = { Text("Título de canción o video") },
                placeholder = { Text("Ej. Tití Me Preguntó / Phonk Remix / Podcast") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("track_title_input")
            )

            OutlinedTextField(
                value = artistInput,
                onValueChange = onArtistChange,
                label = { Text("Artista o canal (opcional)") },
                placeholder = { Text("Ej. Bad Bunny, Kordhell, The Wild Project") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("track_artist_input")
            )

            Button(
                onClick = onAnalyzeClick,
                enabled = !isAnalyzing && titleInput.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("analyze_track_button")
            ) {
                if (isAnalyzing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Clasificando con motor híbrido...")
                } else {
                    Icon(
                        imageVector = if (strictOffline) Icons.Rounded.Memory else Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (strictOffline) {
                            "Clasificar Offline y Aplicar DSP"
                        } else {
                            "Analizar (Offline-First + IA)"
                        }
                    )
                }
            }
        }
    }
}
