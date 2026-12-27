package com.example.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.MediaMonitorService
import com.example.ui.components.PermissionsOnboardingDialog
import com.example.ui.components.TopBarAbBypassButton
import com.example.ui.components.readRuntimePermissionsStatus
import com.example.ui.screens.MemoryTabContent
import com.example.ui.screens.PresetsAndHardwareTab
import com.example.ui.screens.SettingsTabContent
import com.example.ui.screens.StudioTabContent

private enum class BassAiTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    STUDIO("studio", R.string.tab_studio, Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
    PRESETS("presets", R.string.tab_presets, Icons.Rounded.Tune, Icons.Outlined.Tune),
    MEMORY("memory", R.string.tab_memory, Icons.Rounded.LibraryMusic, Icons.Outlined.LibraryMusic),
    SETTINGS("settings", R.string.tab_settings, Icons.Rounded.Settings, Icons.Outlined.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var currentTab by rememberSaveable { mutableStateOf(BassAiTab.STUDIO) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var forceShowPermissionsWizard by rememberSaveable { mutableStateOf(false) }
    var permissionsStatus by remember { mutableStateOf(readRuntimePermissionsStatus(context)) }

    // Pause Visualizer automatically on ON_STOP to save CPU and battery; resume on ON_START / ON_RESUME
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    viewModel.setVisualizerUiActive(true)
                }
                Lifecycle.Event.ON_RESUME -> {
                    permissionsStatus = readRuntimePermissionsStatus(context)
                    viewModel.onAudioPermissionChanged()
                    viewModel.onAppResumed()
                    viewModel.setVisualizerUiActive(true)
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.setVisualizerUiActive(false)
                    viewModel.stopCalibrationTone()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setVisualizerUiActive(false)
            viewModel.stopCalibrationTone()
        }
    }

    // Return to Studio tab on system Back press from secondary tabs
    BackHandler(enabled = currentTab != BassAiTab.STUDIO) {
        currentTab = BassAiTab.STUDIO
    }

    // Zero-permission SAF JSON Export & Import launchers
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackupToUri(context, uri)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importBackupFromUri(context, uri)
        }
    }

    val autoEqImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importAutoEqFromUri(context, uri)
        }
    }

    // Runtime permission launcher for BLUETOOTH_CONNECT (Android 12+)
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        permissionsStatus = readRuntimePermissionsStatus(context)
        viewModel.refreshBluetooth()
    }

    // Runtime permission launcher for RECORD_AUDIO (required by Android Visualizer FFT engine)
    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        permissionsStatus = readRuntimePermissionsStatus(context)
        viewModel.onAudioPermissionChanged()
    }

    // Runtime permission launcher for POST_NOTIFICATIONS (Android 13+)
    val postNotificationsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        permissionsStatus = readRuntimePermissionsStatus(context)
    }

    fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissionsStatus = readRuntimePermissionsStatus(context)
            viewModel.refreshBluetooth()
        }
    }

    fun requestAudioVisualizerPermission() {
        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun requestPostNotificationsPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            postNotificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            permissionsStatus = readRuntimePermissionsStatus(context)
        }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp)
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = stringResource(R.string.app_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    },
                    actions = {
                        if (currentTab == BassAiTab.STUDIO) {
                            TopBarAbBypassButton(
                                isBypassed = uiState.dspTelemetry.isMomentaryBypassed,
                                onBypassChanged = viewModel::setMomentaryBypass,
                                modifier = Modifier.padding(end = 10.dp)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 4.dp
                    ) {
                        BassAiTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag("nav_tab_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        BassAiTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_tab_${tab.route}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                    ) {
                        when (currentTab) {
                            BassAiTab.STUDIO -> StudioTabContent(
                                uiState = uiState,
                                spectrumFlow = viewModel.spectrumState,
                                toneCalibrationFlow = viewModel.toneCalibrationState,
                                onToggleDsp = viewModel::toggleDsp,
                                onToggleStrictOffline = viewModel::toggleStrictOfflineMode,
                                onToggleDynamicLoudness = viewModel::toggleDynamicLoudness,
                                onToggleSubsonicFilter25Hz = viewModel::toggleSubsonicFilter25Hz,
                                onToggleAutoVoiceClear = viewModel::toggleAutoVoiceClearMode,
                                onToggleCallVoiceClarity = viewModel::toggleCallVoiceClarity,
                                onSelectCalibrationFrequency = viewModel::selectCalibrationFrequency,
                                onPlayCalibrationTone = viewModel::playCalibrationTone,
                                onStopCalibrationTone = viewModel::stopCalibrationTone,
                                onSelectHardwareProfile = viewModel::selectHardwareProfile,
                                onRefreshBluetooth = viewModel::refreshBluetooth,
                                onSelectPreset = viewModel::selectPreset,
                                onBandChanged = viewModel::updateEqBand,
                                onBandChangeFinished = viewModel::commitInteractiveDspChanges,
                                onSubBassKnobChanged = viewModel::updateSubBassKnob,
                                onPunchKnobChanged = viewModel::updatePunchKnob,
                                onKnobChangeFinished = viewModel::commitInteractiveDspChanges,
                                onExtraBassChanged = viewModel::setExtraBassDb,
                                onExtraBassChangeFinished = viewModel::commitExtraBassDb,
                                onStereoWidthChanged = viewModel::setStereoWidthPercent,
                                onStereoWidthChangeFinished = viewModel::commitStereoWidthPercent,
                                onStereoBalanceChanged = viewModel::setStereoBalanceDb,
                                onStereoBalanceChangeFinished = viewModel::commitStereoBalanceDb,
                                onResetStereoBalance = viewModel::resetStereoBalance,
                                onRequestAudioPermission = ::requestAudioVisualizerPermission,
                                onResetFlat = viewModel::resetEqFlat,
                                onOpenSavePresetDialog = { showSavePresetDialog = true },
                                onAnalyzeTrack = { title, artist ->
                                    viewModel.analyzeTrack(title = title, artist = artist)
                                },
                                onRetryConnection = viewModel::retryOnlineConnection,
                                onDismissAiError = viewModel::clearAiError,
                                onOpenNotificationSettings = {
                                    MediaMonitorService.openNotificationListenerSettings(context)
                                }
                            )

                            BassAiTab.PRESETS -> PresetsAndHardwareTab(
                                uiState = uiState,
                                onSelectHardwareProfile = viewModel::selectHardwareProfile,
                                onUpdateHardwareProfile = viewModel::updateHardwareProfile,
                                onDeleteHardwareProfile = viewModel::deleteHardwareProfile,
                                onImportAutoEqClick = {
                                    autoEqImportLauncher.launch(arrayOf("text/plain", "*/*"))
                                },
                                onPasteClipboardCurveClick = {
                                    viewModel.importPresetFromClipboard(context)
                                },
                                onApplyPreset = { id ->
                                    viewModel.selectPreset(id)
                                    currentTab = BassAiTab.STUDIO
                                },
                                onSharePreset = { preset ->
                                    viewModel.sharePresetToClipboard(context, preset)
                                },
                                onSetFavoritePreset = viewModel::setFavoritePreset,
                                onDeletePreset = viewModel::deletePreset,
                                onOpenSavePresetDialog = { showSavePresetDialog = true },
                                onExportJsonClick = {
                                    exportLauncher.launch("bassai_eq_backup.json")
                                },
                                onImportJsonClick = {
                                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                }
                            )

                            BassAiTab.MEMORY -> MemoryTabContent(
                                uiState = uiState,
                                onReplaySong = { song ->
                                    viewModel.analyzeTrack(song.title, song.artist)
                                    currentTab = BassAiTab.STUDIO
                                },
                                onDeleteSong = viewModel::deleteSong,
                                onDeleteArtist = viewModel::deleteArtist
                            )

                            BassAiTab.SETTINGS -> SettingsTabContent(
                                uiState = uiState,
                                updateState = updateState,
                                hasAudioVisualizerPermission = permissionsStatus.recordAudioGranted,
                                onToggleStrictOffline = viewModel::toggleStrictOfflineMode,
                                onRetryConnection = viewModel::retryOnlineConnection,
                                onToggleGlobalFallback = viewModel::toggleGlobalFallbackMode,
                                onToggleMbc = viewModel::toggleMbc,
                                onToggleLimiter = viewModel::toggleLimiter,
                                onToggleSubsonicFilter25Hz = viewModel::toggleSubsonicFilter25Hz,
                                onToggleDynamicLoudness = viewModel::toggleDynamicLoudness,
                                onToggleSmartStereo = viewModel::toggleSmartStereo,
                                onToggleAutoVoiceClear = viewModel::toggleAutoVoiceClearMode,
                                onToggleCallVoiceClarity = viewModel::toggleCallVoiceClarity,
                                onToggleAutoBatterySaverBelow20 = viewModel::toggleAutoBatterySaverBelow20,
                                onToggleBluetoothVolumeMemory = viewModel::toggleBluetoothVolumeMemory,
                                onBluetoothMaxSafetyVolumeChanged = viewModel::setBluetoothMaxSafetyVolumePercent,
                                onRemoveBluetoothDeviceVolume = viewModel::removeBluetoothDeviceVolume,
                                onClearBluetoothDeviceVolumes = viewModel::clearBluetoothDeviceVolumes,
                                onSpotifyGainOffsetChanged = viewModel::setSpotifyGainOffsetDb,
                                onSpotifyGainOffsetFinished = viewModel::commitSpotifyGainOffsetDb,
                                onYoutubeGainOffsetChanged = viewModel::setYoutubeGainOffsetDb,
                                onYoutubeGainOffsetFinished = viewModel::commitYoutubeGainOffsetDb,
                                onResetPerAppGainOffsets = viewModel::resetPerAppGainOffsets,
                                onTileModeChanged = viewModel::setTileActionMode,
                                onPinQuickSettingsTile = { viewModel.requestPinQuickSettingsTile(context) },
                                onAddPackage = viewModel::addMonitoredPackage,
                                onRemovePackage = viewModel::removeMonitoredPackage,
                                onRequestPermissions = ::requestBluetoothPermission,
                                onRequestAudioPermission = ::requestAudioVisualizerPermission,
                                onOpenPermissionsWizard = {
                                    permissionsStatus = readRuntimePermissionsStatus(context)
                                    forceShowPermissionsWizard = true
                                },
                                onOpenNotificationSettings = {
                                    MediaMonitorService.openNotificationListenerSettings(context)
                                },
                                onImportAutoEq = {
                                    autoEqImportLauncher.launch(arrayOf("text/plain", "*/*"))
                                },
                                onExportJson = { exportLauncher.launch("bassai_eq_backup.json") },
                                onImportJson = {
                                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                },
                                onSaveGithubRepo = viewModel::saveGithubUpdateRepo,
                                onCheckUpdates = { repo -> viewModel.checkForAppUpdate(repo) },
                                onDownloadUpdate = { release ->
                                    viewModel.downloadAndInstallUpdate(context, release)
                                },
                                onInstallUpdate = { viewModel.installDownloadedUpdate(context) }
                            )
                        }
                    }
                }
            }
        }
    }

    // Guided Welcome & Android 12-15+ Permissions Onboarding Dialog
    val shouldShowOnboarding = forceShowPermissionsWizard ||
        (!uiState.settings.onboardingCompleted && !permissionsStatus.allGranted)
    if (shouldShowOnboarding) {
        PermissionsOnboardingDialog(
            status = permissionsStatus,
            onRequestBluetooth = ::requestBluetoothPermission,
            onRequestRecordAudio = ::requestAudioVisualizerPermission,
            onRequestPostNotifications = ::requestPostNotificationsPermission,
            onOpenNotificationListenerSettings = {
                MediaMonitorService.openNotificationListenerSettings(context)
            },
            onFinish = {
                forceShowPermissionsWizard = false
                viewModel.completeOnboarding()
            }
        )
    }

    if (showSavePresetDialog) {
        SavePresetDialog(
            onDismiss = { showSavePresetDialog = false },
            onSave = { name, desc ->
                viewModel.saveCurrentAsPreset(name, desc)
                showSavePresetDialog = false
            }
        )
    }
}

@Composable
private fun SavePresetDialog(
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Guardar Perfil en Room") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nombre del perfil") },
                    placeholder = { Text("Ej. Bajos Extremos, Reggaetón Nocturno") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_preset_name_input")
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Descripción (opcional)") },
                    placeholder = { Text("Curva personalizada para mis audífonos") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_preset_desc_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, description) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("confirm_save_preset_button")
            ) {
                Text("Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}
