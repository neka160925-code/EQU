package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.data.local.ArtistProfileEntity
import com.example.data.local.SongClassificationEntity
import com.example.data.local.UserSettings
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.service.AiNetworkStatus
import com.example.ui.BassAiUiState
import com.example.updater.AppUpdateState
import com.example.updater.ReleaseInfo
import java.util.Locale

@Composable
fun MemoryTabContent(
    uiState: BassAiUiState,
    onReplaySong: (SongClassificationEntity) -> Unit,
    onDeleteSong: (String) -> Unit,
    onDeleteArtist: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showArtists by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Summary Stats Strip
        item(key = "memory_stats", contentType = "memory_stats") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MemoryStatCard(
                    title = "Canciones Offline",
                    count = uiState.songs.size.toString(),
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                MemoryStatCard(
                    title = "Artistas Aprendidos",
                    count = uiState.artists.size.toString(),
                    accent = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Segment Filter
        item(key = "memory_segment_filter", contentType = "segment_filter") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(
                    selected = !showArtists,
                    onClick = { showArtists = false },
                    label = { Text("Canciones (${uiState.songs.size})") },
                    leadingIcon = {
                        Icon(Icons.Rounded.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier.testTag("memory_filter_songs")
                )
                FilterChip(
                    selected = showArtists,
                    onClick = { showArtists = true },
                    label = { Text("Artistas (${uiState.artists.size})") },
                    leadingIcon = {
                        Icon(Icons.Rounded.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    modifier = Modifier.testTag("memory_filter_artists")
                )
            }
        }

        if (!showArtists) {
            if (uiState.songs.isEmpty()) {
                item(key = "memory_empty_songs", contentType = "empty_state") {
                    EmptyMemoryCard(
                        title = "Caché de canciones vacía",
                        body = "Cada pista que analices en la pestaña Estudio o compartas desde Spotify/YouTube se guardará aquí en Room para aplicarse al instante sin internet."
                    )
                }
            } else {
                items(
                    items = uiState.songs,
                    key = { it.songKey },
                    contentType = { "song_memory_card" }
                ) { song ->
                    SongMemoryCard(
                        song = song,
                        onReplay = { onReplaySong(song) },
                        onDelete = { onDeleteSong(song.songKey) }
                    )
                }
            }
        } else {
            if (uiState.artists.isEmpty()) {
                item(key = "memory_empty_artists", contentType = "empty_state") {
                    EmptyMemoryCard(
                        title = "Sin artistas registrados",
                        body = "Cuando la IA clasifique canciones de un artista, BassAI EQ recordará su género dominante para futuras pistas offline."
                    )
                }
            } else {
                items(
                    items = uiState.artists,
                    key = { it.artistKey },
                    contentType = { "artist_memory_card" }
                ) { artist ->
                    ArtistMemoryCard(
                        artist = artist,
                        onDelete = { onDeleteArtist(artist.artistKey) }
                    )
                }
            }
        }

        item(key = "memory_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun MemoryStatCard(
    title: String,
    count: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.border(1.dp, accent.copy(alpha = 0.35f), MaterialTheme.shapes.medium)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = count,
                style = MaterialTheme.typography.headlineMedium,
                color = accent
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SongMemoryCard(
    song: SongClassificationEntity,
    onReplay: () -> Unit,
    onDelete: () -> Unit
) {
    val category = EqCategory.fromNameOrDefault(song.category)
    val source = DecisionSource.fromNameOrDefault(song.source)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), MaterialTheme.shapes.medium)
            .clickable(onClick = onReplay)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = song.artist.ifBlank { "Artista no especificado" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = category.shortBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = source.labelEs,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (song.reason.isNotBlank()) {
                    Text(
                        text = song.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.cd_delete_item),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun ArtistMemoryCard(
    artist: ArtistProfileEntity,
    onDelete: () -> Unit
) {
    val dominant = EqCategory.fromNameOrDefault(artist.dominantCategory)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), MaterialTheme.shapes.medium)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = artist.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Perfil predominante: ${dominant.displayName} (${artist.songCount} pistas)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.cd_delete_item),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun EmptyMemoryCard(title: String, body: String) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), MaterialTheme.shapes.large)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTabContent(
    uiState: BassAiUiState,
    updateState: AppUpdateState,
    hasAudioVisualizerPermission: Boolean,
    onToggleStrictOffline: (Boolean) -> Unit,
    onRetryConnection: () -> Unit,
    onToggleGlobalFallback: (Boolean) -> Unit,
    onToggleMbc: (Boolean) -> Unit,
    onToggleLimiter: (Boolean) -> Unit,
    onToggleSubsonicFilter25Hz: (Boolean) -> Unit,
    onToggleDynamicLoudness: (Boolean) -> Unit,
    onToggleSmartStereo: (Boolean) -> Unit,
    onToggleAutoVoiceClear: (Boolean) -> Unit,
    onToggleCallVoiceClarity: (Boolean) -> Unit,
    onToggleAutoBatterySaverBelow20: (Boolean) -> Unit,
    onToggleBluetoothVolumeMemory: (Boolean) -> Unit,
    onBluetoothMaxSafetyVolumeChanged: (Int) -> Unit,
    onRemoveBluetoothDeviceVolume: (String) -> Unit,
    onClearBluetoothDeviceVolumes: () -> Unit,
    onSpotifyGainOffsetChanged: (Float) -> Unit,
    onSpotifyGainOffsetFinished: (Float) -> Unit,
    onYoutubeGainOffsetChanged: (Float) -> Unit,
    onYoutubeGainOffsetFinished: (Float) -> Unit,
    onResetPerAppGainOffsets: () -> Unit,
    onTileModeChanged: (String) -> Unit,
    onPinQuickSettingsTile: () -> Unit,
    onAddPackage: (String) -> Unit,
    onRemovePackage: (String) -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onOpenPermissionsWizard: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onImportAutoEq: () -> Unit,
    onExportJson: () -> Unit,
    onImportJson: () -> Unit,
    onSaveGithubRepo: (String) -> Unit,
    onCheckUpdates: (String) -> Unit,
    onDownloadUpdate: (ReleaseInfo) -> Unit,
    onInstallUpdate: () -> Unit,
    modifier: Modifier = Modifier
) {
    var newPackageInput by rememberSaveable { mutableStateOf("") }
    var githubRepoInput by rememberSaveable { mutableStateOf(uiState.settings.githubUpdateRepo) }

    var localSpotifyGain by remember { mutableFloatStateOf(uiState.settings.spotifyGainOffsetDb) }
    var draggingSpotifyGain by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.settings.spotifyGainOffsetDb) {
        if (!draggingSpotifyGain) localSpotifyGain = uiState.settings.spotifyGainOffsetDb
    }

    var localYoutubeGain by remember { mutableFloatStateOf(uiState.settings.youtubeGainOffsetDb) }
    var draggingYoutubeGain by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.settings.youtubeGainOffsetDb) {
        if (!draggingYoutubeGain) localYoutubeGain = uiState.settings.youtubeGainOffsetDb
    }

    var localBtSafetyCap by remember { mutableFloatStateOf(uiState.settings.bluetoothMaxSafetyVolumePercent.toFloat()) }
    var draggingBtSafetyCap by remember { mutableStateOf(false) }
    LaunchedEffect(uiState.settings.bluetoothMaxSafetyVolumePercent) {
        if (!draggingBtSafetyCap) {
            localBtSafetyCap = uiState.settings.bluetoothMaxSafetyVolumePercent.toFloat()
        }
    }

    LaunchedEffect(uiState.settings.githubUpdateRepo) {
        githubRepoInput = uiState.settings.githubUpdateRepo
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Connectivity & Online AI Diagnostics Card (4G/VoLTE + Wi-Fi live status + Retry)
        item(key = "settings_network_diagnostics", contentType = "settings_card") {
            val live = uiState.liveState
            val diag = live.lastNetworkDiagnostic
            val strictOffline = uiState.settings.strictOfflineMode
            val isApiError = !strictOffline && diag.isFailure && diag.status != AiNetworkStatus.NO_INTERNET
            val statusColor = when {
                strictOffline -> MaterialTheme.colorScheme.tertiary
                isApiError -> MaterialTheme.colorScheme.error
                live.isOnline -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.error
            }
            SettingsCardContainer(title = "Conectividad y Diagnóstico IA Online") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = when {
                            isApiError -> Icons.Rounded.WarningAmber
                            live.isOnline -> Icons.Rounded.SignalCellularAlt
                            else -> Icons.Rounded.WifiOff
                        },
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (live.isOnline) {
                                "Red activa · ${live.networkTransportLabel}"
                            } else {
                                "Sin conexión · ${live.networkTransportLabel}"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = statusColor,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = live.networkValidationNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            statusColor.copy(alpha = 0.35f),
                            RoundedCornerShape(10.dp)
                        )
                        .testTag("settings_network_diagnostic_box")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val codeTag = diag.httpCode?.let { " (HTTP $it)" }.orEmpty()
                        Text(
                            text = "Último estado IA/API: ${diag.status.shortLabelEs}$codeTag",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = statusColor
                        )
                        Text(
                            text = diag.summaryEs,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!diag.detailMessage.isNullOrBlank() && diag.detailMessage != diag.summaryEs) {
                            Text(
                                text = diag.detailMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                FilledTonalButton(
                    onClick = onRetryConnection,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_retry_connection_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Reintentar conexión")
                }
            }
        }

        // DSP Engine Options
        item(key = "settings_dsp_engine", contentType = "settings_card") {
            SettingsCardContainer(title = "Motor DSP y Sesión de Audio") {
                SettingToggleRow(
                    title = stringResource(R.string.strict_offline_title),
                    subtitle = stringResource(R.string.strict_offline_desc),
                    checked = uiState.settings.strictOfflineMode,
                    onCheckedChange = onToggleStrictOffline,
                    testTag = "settings_strict_offline_switch"
                )
                SettingToggleRow(
                    title = stringResource(R.string.global_mode_title),
                    subtitle = stringResource(R.string.global_mode_desc),
                    checked = uiState.settings.globalFallbackMode,
                    onCheckedChange = onToggleGlobalFallback,
                    testTag = "settings_global_mode_switch"
                )
                SettingToggleRow(
                    title = "Procesamiento Estéreo Inteligente",
                    subtitle = "Mantiene bajos <120 Hz centrados con pegada y abre 2–8 kHz en perfiles de audífonos",
                    checked = uiState.settings.smartStereoEnabled,
                    onCheckedChange = onToggleSmartStereo,
                    testTag = "settings_smart_stereo_switch"
                )
                SettingToggleRow(
                    title = "Compresor Multibanda (MBC <120 Hz)",
                    subtitle = "Mantiene subgraves potentes sin que las bocinas bajen el volumen",
                    checked = uiState.settings.mbcEnabled,
                    onCheckedChange = onToggleMbc,
                    testTag = "settings_mbc_switch"
                )
                SettingToggleRow(
                    title = "Limitador Maestro Anti-Clipping (-2.0 dB · 4:1)",
                    subtitle = "Auto-Headroom exacto (-máx. banda) · Ataque 5 ms / Relajación 60 ms · Fade-in suave de 300 ms al conectar audífonos Bluetooth",
                    checked = uiState.settings.limiterEnabled,
                    onCheckedChange = onToggleLimiter,
                    testTag = "settings_limiter_switch"
                )
                SettingToggleRow(
                    title = "🛡️ Filtro Subsónico (25 Hz)",
                    subtitle = "Atenúa frecuencias infrasónicas <25 Hz antes del refuerzo Sub-Bass para bajos más limpios sin vibración sucia",
                    checked = uiState.settings.subsonicFilter25HzEnabled,
                    onCheckedChange = onToggleSubsonicFilter25Hz,
                    testTag = "settings_subsonic_25hz_switch"
                )
                SettingToggleRow(
                    title = "Loudness Adaptativo (Fletcher-Munson · ${uiState.dspTelemetry.volumePercent}%)",
                    subtitle = String.format(
                        Locale.US,
                        "Escala 31/62 Hz: hasta +4.5 dB bajo 40%% y 0 dB sobre 75%% (activo: %+.1f dB)",
                        uiState.dspTelemetry.loudnessBoostDb
                    ),
                    checked = uiState.settings.dynamicLoudnessEnabled,
                    onCheckedChange = onToggleDynamicLoudness,
                    testTag = "settings_loudness_switch"
                )
                SettingToggleRow(
                    title = "🎙️ Claridad de Voz Automática",
                    subtitle = "Activa voz nítida (<150 Hz recortados · 1.5–3.5 kHz realzados) en notas de voz (WhatsApp, Telegram, Messenger), llamadas y podcasts, restaurando tu música y perfil Bluetooth al instante",
                    checked = uiState.settings.autoVoiceClearModeEnabled,
                    onCheckedChange = onToggleAutoVoiceClear,
                    testTag = "settings_auto_voice_clear_switch"
                )
                SettingToggleRow(
                    title = "📞 Claridad de Voz en Llamadas (Auto)",
                    subtitle = "En llamadas telefónicas/VoIP atenúa graves <150 Hz y realza 1.5–3.5 kHz; al colgar restaura automáticamente tu música",
                    checked = uiState.settings.callVoiceClarityEnabled,
                    onCheckedChange = onToggleCallVoiceClarity,
                    testTag = "settings_call_voice_clarity_switch"
                )
                SettingToggleRow(
                    title = "🌿 Ahorro de Batería Automático (< 20%)",
                    subtitle = if (uiState.liveState.isSmartBatteryEcoActive) {
                        "ACTIVO (${uiState.liveState.batteryPercent}%) · Animaciones RTA y análisis secundarios pausados · Solo DSP activo con consumo mínimo"
                    } else {
                        "Batería actual: ${uiState.liveState.batteryPercent}% · Pausa el espectro RTA y análisis secundarios al bajar del 20%, conservando solo el ecualizador DSP"
                    },
                    checked = uiState.settings.autoBatterySaverBelow20Enabled,
                    onCheckedChange = onToggleAutoBatterySaverBelow20,
                    testTag = "settings_auto_battery_saver_20_switch"
                )
                Text(
                    text = "Reconector AudioPlaybackCallback activo · Reconexiones automáticas: ${uiState.dspTelemetry.reconnectionsCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        // Per-App Volume Gain Compensation (Spotify vs YouTube)
        item(key = "settings_per_app_gain", contentType = "settings_card") {
            SettingsCardContainer(title = "Compensación de Volumen por App") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Iguala el volumen base entre Spotify y YouTube automáticamente al cambiar de plataforma.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onResetPerAppGainOffsets,
                        modifier = Modifier.testTag("reset_app_gain_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = "Restablecer ganancias",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("0 dB")
                    }
                }

                // Spotify Gain Slider
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Spotify (com.spotify.music)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1f dB", localSpotifyGain),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = localSpotifyGain,
                        onValueChange = { v ->
                            draggingSpotifyGain = true
                            localSpotifyGain = v
                            onSpotifyGainOffsetChanged(v)
                        },
                        onValueChangeFinished = {
                            draggingSpotifyGain = false
                            onSpotifyGainOffsetFinished(localSpotifyGain)
                        },
                        valueRange = -6f..6f,
                        steps = 23,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("spotify_gain_offset_slider")
                    )
                }

                // YouTube Gain Slider
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "YouTube (com.google.android.youtube)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1f dB", localYoutubeGain),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Slider(
                        value = localYoutubeGain,
                        onValueChange = { v ->
                            draggingYoutubeGain = true
                            localYoutubeGain = v
                            onYoutubeGainOffsetChanged(v)
                        },
                        onValueChangeFinished = {
                            draggingYoutubeGain = false
                            onYoutubeGainOffsetFinished(localYoutubeGain)
                        },
                        valueRange = -6f..6f,
                        steps = 23,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.secondary,
                            activeTrackColor = MaterialTheme.colorScheme.secondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("youtube_gain_offset_slider")
                    )
                }
            }
        }

        // Per-Bluetooth Device Automatic Volume Memory + Ear Safety Cap
        item(key = "settings_bt_volume_memory", contentType = "settings_card") {
            SettingsCardContainer(title = "Memoria Automática de Volumen Bluetooth") {
                SettingToggleRow(
                    title = "Recordar volumen por dispositivo Bluetooth",
                    subtitle = "Guarda en DataStore el último volumen multimedia (STREAM_MUSIC) de cada audífono o bocina y lo restaura al conectarse.",
                    checked = uiState.settings.bluetoothVolumeMemoryEnabled,
                    onCheckedChange = onToggleBluetoothVolumeMemory,
                    testTag = "settings_bt_volume_memory_switch"
                )

                val safetyPercentInt = (localBtSafetyCap / 5f).toInt() * 5
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Límite máximo de seguridad auditiva",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "$safetyPercentInt%",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (safetyPercentInt <= 85) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            }
                        )
                    }
                    Slider(
                        value = localBtSafetyCap,
                        onValueChange = { v ->
                            draggingBtSafetyCap = true
                            localBtSafetyCap = v
                        },
                        onValueChangeFinished = {
                            draggingBtSafetyCap = false
                            val snapped = ((localBtSafetyCap / 5f).toInt() * 5).coerceIn(
                                UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT,
                                UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT
                            )
                            localBtSafetyCap = snapped.toFloat()
                            onBluetoothMaxSafetyVolumeChanged(snapped)
                        },
                        valueRange = UserSettings.MIN_BT_SAFETY_VOLUME_PERCENT.toFloat()..UserSettings.MAX_BT_SAFETY_VOLUME_PERCENT.toFloat(),
                        steps = 11,
                        enabled = uiState.settings.bluetoothVolumeMemoryEnabled,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bt_max_safety_volume_slider")
                    )
                    Text(
                        text = "Al conectar un Bluetooth, BassAI EQ nunca restaurará un volumen superior a $safetyPercentInt% para proteger tus oídos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (uiState.settings.bluetoothDeviceVolumes.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Dispositivos recordados (${uiState.settings.bluetoothDeviceVolumes.size}):",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        TextButton(
                            onClick = onClearBluetoothDeviceVolumes,
                            modifier = Modifier.testTag("clear_bt_volumes_button")
                        ) {
                            Text("Limpiar")
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        uiState.settings.bluetoothDeviceVolumes.entries.sortedBy { it.key }.forEach { (devName, volPct) ->
                            InputChip(
                                selected = true,
                                onClick = { onRemoveBluetoothDeviceVolume(devName) },
                                label = {
                                    Text(
                                        text = "$devName · $volPct%",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Bluetooth,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Olvidar volumen de $devName",
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Conecta tus audífonos o bocina Bluetooth y ajusta el volumen; se guardará automáticamente aquí.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Quick Settings Tile Configuration (BassAiQuickTileService)
        item(key = "settings_quick_tile", contentType = "settings_card") {
            SettingsCardContainer(title = "Panel Rápido de Android (TileService)") {
                Text(
                    text = "Añade BassAI EQ a los ajustes rápidos de la barra de notificaciones para alternar Activo / Bypass o ciclar tus perfiles sin abrir la app:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = uiState.settings.tileActionMode == UserSettings.TILE_MODE_TOGGLE_DSP,
                        onClick = { onTileModeChanged(UserSettings.TILE_MODE_TOGGLE_DSP) },
                        label = {
                            Text(
                                text = "Activo / Bypass",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tile_mode_toggle")
                    )
                    FilterChip(
                        selected = uiState.settings.tileActionMode == UserSettings.TILE_MODE_CYCLE_PRESET,
                        onClick = { onTileModeChanged(UserSettings.TILE_MODE_CYCLE_PRESET) },
                        label = {
                            Text(
                                text = "Ciclar Perfiles",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tile_mode_cycle")
                    )
                }
                FilledTonalButton(
                    onClick = onPinQuickSettingsTile,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("pin_quick_tile_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Añadir BassAI EQ al Panel Rápido")
                }
            }
        }

        // Monitored Audio Apps Filter
        item(key = "settings_monitored_apps", contentType = "settings_card") {
            SettingsCardContainer(title = "Apps Filtradas por Sesión de Audio") {
                Text(
                    text = "BassAI EQ vincula DynamicsProcessing a la sesión dedicada de estas aplicaciones.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    uiState.settings.monitoredPackages.sorted().forEach { pkg ->
                        val isCore = pkg == "com.spotify.music" || pkg == "com.google.android.youtube"
                        InputChip(
                            selected = true,
                            onClick = { if (!isCore) onRemovePackage(pkg) },
                            label = {
                                Text(
                                    text = when (pkg) {
                                        "com.spotify.music" -> "Spotify"
                                        "com.google.android.youtube" -> "YouTube"
                                        else -> pkg
                                    },
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            trailingIcon = if (!isCore) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Quitar $pkg",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else {
                                null
                            }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newPackageInput,
                        onValueChange = { newPackageInput = it },
                        label = { Text("Agregar paquete (ej. com.aspiro.tidal)") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_package_input")
                    )
                    FilledTonalButton(
                        onClick = {
                            onAddPackage(newPackageInput)
                            newPackageInput = ""
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("add_package_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Agregar app")
                    }
                }
            }
        }

        // Background Monitor Service & Runtime Permissions
        item(key = "settings_monitor_permissions", contentType = "settings_card") {
            SettingsCardContainer(title = "Monitor Automático (MediaSession) y Permisos") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (uiState.liveState.isNotificationAccessGranted) {
                            Icons.Rounded.Shield
                        } else {
                            Icons.Rounded.NotificationsActive
                        },
                        contentDescription = null,
                        tint = if (uiState.liveState.isNotificationAccessGranted) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        }
                    )
                    Text(
                        text = when {
                            uiState.liveState.isServiceRunning ->
                                "MediaMonitorService conectado · Detectando Spotify y YouTube automáticamente"
                            uiState.liveState.isNotificationAccessGranted ->
                                "Permiso concedido · Reconectando MediaSessionManager..."
                            else ->
                                "Concede Acceso a Notificaciones para leer Título y Artista automáticamente en segundo plano"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onOpenNotificationSettings,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("open_notification_access_button")
                    ) {
                        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Acceso Notif.")
                    }
                    OutlinedButton(
                        onClick = onRequestPermissions,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("request_permissions_button")
                    ) {
                        Icon(Icons.Rounded.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Permisos BT")
                    }
                }

                OutlinedButton(
                    onClick = onRequestAudioPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("request_visualizer_permission_button")
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (hasAudioVisualizerPermission) {
                            "Analizador de Espectro RTA y LED activos"
                        } else {
                            "Activar permiso Audio (Espectro RTA + LED)"
                        }
                    )
                }

                FilledTonalButton(
                    onClick = onOpenPermissionsWizard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_permissions_wizard_button")
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Asistente de Permisos (Android 12–15+)")
                }
            }
        }

        // AutoEQ (.txt) Parametric / GraphicEQ Importer in Settings
        item(key = "settings_autoeq_import", contentType = "settings_card") {
            SettingsCardContainer(title = "Importador de Curvas AutoEQ (.txt)") {
                Text(
                    text = "Carga mediciones paramétricas (PK/LSC/HSC con Q) o GraphicEQ de AutoEQ (como Soundcore Liberty 4 NC) y guárdalas como perfil base de hardware.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onImportAutoEq,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_import_autoeq_button")
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Cargar archivo AutoEQ (.txt)")
                }
            }
        }

        // Backup Quick Section
        item(key = "settings_backup_json", contentType = "settings_card") {
            SettingsCardContainer(title = "Copia de Seguridad (JSON Local)") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onExportJson,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Exportar")
                    }
                    OutlinedButton(
                        onClick = onImportJson,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Importar")
                    }
                }
            }
        }

        // Direct Self-Updater from GitHub Releases
        item(key = "settings_github_updater", contentType = "settings_card") {
            SettingsCardContainer(title = "Actualizaciones Directas (GitHub Releases)") {
                Text(
                    text = "Versión instalada: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) · ${BuildConfig.APPLICATION_ID}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = githubRepoInput,
                        onValueChange = { githubRepoInput = it },
                        label = { Text("Repositorio GitHub (usuario/repo)") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("github_repo_input")
                    )
                    FilledTonalButton(
                        onClick = { onSaveGithubRepo(githubRepoInput) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("save_github_repo_button")
                    ) {
                        Text("Guardar")
                    }
                }

                when (updateState) {
                    AppUpdateState.Idle -> {
                        Text(
                            text = "Comprueba si hay un nuevo app-debug.apk publicado en GitHub Releases e instálalo directamente.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AppUpdateState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Consultando última release en GitHub...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    is AppUpdateState.UpToDate -> {
                        Text(
                            text = "Ya tienes la última versión (v${updateState.currentVersion} · última release: ${updateState.latestVersion}).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    is AppUpdateState.UpdateAvailable -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Nueva versión disponible: ${updateState.release.releaseName} (${updateState.release.tagName})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (updateState.release.releaseNotes.isNotBlank()) {
                                Text(
                                    text = updateState.release.releaseNotes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { onDownloadUpdate(updateState.release) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("download_update_button")
                            ) {
                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Descargar e instalar ${updateState.release.apkName}")
                            }
                        }
                    }

                    is AppUpdateState.Downloading -> {
                        val downloadedMb = updateState.downloadedBytes / (1024f * 1024f)
                        val totalMb = updateState.totalBytes / (1024f * 1024f)
                        val percent = (updateState.progress * 100f).toInt().coerceIn(0, 100)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (updateState.totalBytes > 0L) {
                                    String.format(
                                        Locale.US,
                                        "Descargando %s... %d%% (%.1f / %.1f MB)",
                                        updateState.release.apkName,
                                        percent,
                                        downloadedMb,
                                        totalMb
                                    )
                                } else {
                                    String.format(
                                        Locale.US,
                                        "Descargando %s... %.1f MB",
                                        updateState.release.apkName,
                                        downloadedMb
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            if (updateState.totalBytes > 0L) {
                                LinearProgressIndicator(
                                    progress = { updateState.progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("update_download_progress")
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("update_download_progress")
                                )
                            }
                        }
                    }

                    is AppUpdateState.ReadyToInstall -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (updateState.waitingForInstallPermission) {
                                    "Permiso requerido: activa 'Permitir desde esta fuente' y toca el botón para instalar ${updateState.release.tagName}."
                                } else {
                                    "APK ${updateState.release.tagName} descargado y listo para instalar."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Button(
                                onClick = onInstallUpdate,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("install_update_button")
                            ) {
                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Instalar APK ahora")
                            }
                        }
                    }

                    is AppUpdateState.Error -> {
                        Text(
                            text = updateState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                if (updateState !is AppUpdateState.Downloading) {
                    OutlinedButton(
                        onClick = { onCheckUpdates(githubRepoInput) },
                        enabled = updateState !is AppUpdateState.Checking,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("check_updates_button")
                    ) {
                        Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Buscar actualización en GitHub")
                    }
                }
            }
        }

        item(key = "settings_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun SettingsCardContainer(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), MaterialTheme.shapes.large)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
