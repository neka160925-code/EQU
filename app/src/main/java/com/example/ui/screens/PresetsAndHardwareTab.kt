package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.EqPresetEntity
import com.example.data.local.HardwareProfileEntity
import com.example.data.model.HardwareProfileIds
import com.example.ui.BassAiUiState
import java.util.Locale

@Composable
fun PresetsAndHardwareTab(
    uiState: BassAiUiState,
    onSelectHardwareProfile: (String) -> Unit,
    onUpdateHardwareProfile: (HardwareProfileEntity) -> Unit,
    onDeleteHardwareProfile: (String) -> Unit,
    onImportAutoEqClick: () -> Unit,
    onPasteClipboardCurveClick: () -> Unit,
    onApplyPreset: (Long) -> Unit,
    onSharePreset: (EqPresetEntity) -> Unit,
    onSetFavoritePreset: (Long) -> Unit,
    onDeletePreset: (Long) -> Unit,
    onOpenSavePresetDialog: () -> Unit,
    onExportJsonClick: () -> Unit,
    onImportJsonClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingHardware by remember { mutableStateOf<HardwareProfileEntity?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Section 1: Bluetooth Hardware Profiles + AutoEQ Importer
        item(key = "hw_section_header", contentType = "section_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Hardware Bluetooth & AutoEQ",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Curvas editables o mediciones AutoEQ (.txt)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = onImportAutoEqClick,
                    modifier = Modifier.testTag("import_autoeq_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("AutoEQ .txt")
                }
            }
        }

        // Auto-Detect Option
        item(key = "hw_auto_detect", contentType = "hardware_auto_card") {
            val isAuto = uiState.settings.selectedHardwareProfileId == HardwareProfileIds.AUTO
            Surface(
                color = if (isAuto) {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.surface
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        1.dp,
                        if (isAuto) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline,
                        MaterialTheme.shapes.medium
                    )
                    .clickable { onSelectHardwareProfile(HardwareProfileIds.AUTO) }
                    .testTag("hardware_profile_auto")
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BluetoothAudio,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Detección Automática Bluetooth",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Detectado: ${uiState.liveState.connectedDevice.deviceName} -> ${uiState.liveState.activeHardwareProfile?.name ?: "Neutro"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isAuto) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Seleccionado",
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }

        items(
            items = uiState.hardwareProfiles,
            key = { it.id },
            contentType = { "hardware_profile_card" }
        ) { hw ->
            val isSelected = uiState.settings.selectedHardwareProfileId == hw.id
            val isActiveNow = uiState.liveState.activeHardwareProfile?.id == hw.id
            HardwareProfileCard(
                profile = hw,
                isExplicitlySelected = isSelected,
                isActiveNow = isActiveNow,
                onSelect = { onSelectHardwareProfile(hw.id) },
                onEdit = { editingHardware = hw },
                onDelete = if (hw.id.startsWith("AUTOEQ_")) {
                    { onDeleteHardwareProfile(hw.id) }
                } else {
                    null
                }
            )
        }

        // Section 2: Saved User Presets + Paste AutoEQ / BASSAI_V1 from Clipboard
        item(key = "presets_section_header", contentType = "section_header") {
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Perfiles Preguardados (Room)",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "La estrella marca tu favorito · Comparte en texto BASSAI_V1",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onOpenSavePresetDialog,
                        modifier = Modifier.testTag("add_new_preset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Nuevo")
                    }
                }

                OutlinedButton(
                    onClick = onPasteClipboardCurveClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("paste_autoeq_clipboard_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentPaste,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.paste_curve_clipboard_action))
                }
            }
        }

        items(
            items = uiState.presets,
            key = { it.id },
            contentType = { "saved_preset_card" }
        ) { preset ->
            PresetItemCard(
                preset = preset,
                isActive = uiState.settings.manualPresetId == preset.id,
                onApply = { onApplyPreset(preset.id) },
                onShare = { onSharePreset(preset) },
                onFavorite = { onSetFavoritePreset(preset.id) },
                onDelete = { onDeletePreset(preset.id) }
            )
        }

        // Section 3: JSON Local Backup / Restore
        item(key = "presets_json_backup", contentType = "backup_card") {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), MaterialTheme.shapes.large)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Respaldo Local JSON",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Exporta o importa tus perfiles personalizados, curvas de hardware y base de canciones aprendidas al cambiar de teléfono.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onExportJsonClick,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("export_json_button")
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.export_json_action))
                        }
                        OutlinedButton(
                            onClick = onImportJsonClick,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("import_json_button")
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.import_json_action))
                        }
                    }
                }
            }
        }

        item(key = "presets_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(16.dp)) }
    }

    editingHardware?.let { hw ->
        EditHardwareProfileDialog(
            profile = hw,
            onDismiss = { editingHardware = null },
            onSave = { updated ->
                onUpdateHardwareProfile(updated)
                editingHardware = null
            }
        )
    }
}

@Composable
private fun HardwareProfileCard(
    profile: HardwareProfileEntity,
    isExplicitlySelected: Boolean,
    isActiveNow: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = when {
                    isExplicitlySelected -> MaterialTheme.colorScheme.primary
                    isActiveNow -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                },
                shape = MaterialTheme.shapes.medium
            )
            .clickable(onClick = onSelect)
            .testTag("hardware_card_${profile.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActiveNow) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "ACTIVO",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = profile.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = String.format(Locale.US, "Pre-amp %.1f dB", profile.basePreAmpDb),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Text(
                        text = if (profile.highPassCut31Hz) "Corte <45 Hz ON" else "Subgrave 35 Hz Libre",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            IconButton(
                onClick = onEdit,
                modifier = Modifier.testTag("edit_hardware_${profile.id}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Editar perfil ${profile.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (onDelete != null) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_hardware_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.cd_delete_item),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetItemCard(
    preset: EqPresetEntity,
    isActive: Boolean,
    onApply: () -> Unit,
    onShare: () -> Unit,
    onFavorite: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = if (isActive) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                MaterialTheme.shapes.medium
            )
            .clickable(onClick = onApply)
            .testTag("preset_card_${preset.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = preset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Pre-amp %.1f dB · Bajos Extra +%.1f dB · MBC %s",
                        preset.preAmpOffsetDb,
                        preset.extraBassDb,
                        if (preset.mbcEnabled) "ON" else "OFF"
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            IconButton(
                onClick = onShare,
                modifier = Modifier.testTag("share_preset_${preset.id}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = stringResource(R.string.cd_share_preset),
                    tint = MaterialTheme.colorScheme.secondary
                )
            }

            IconButton(
                onClick = onFavorite,
                modifier = Modifier.testTag("favorite_preset_${preset.id}")
            ) {
                Icon(
                    imageVector = if (preset.isFavoriteDefault) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    contentDescription = "Marcar como perfil favorito offline",
                    tint = if (preset.isFavoriteDefault) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            if (!preset.isSystemPreset) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_preset_${preset.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.cd_delete_item),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun EditHardwareProfileDialog(
    profile: HardwareProfileEntity,
    onDismiss: () -> Unit,
    onSave: (HardwareProfileEntity) -> Unit
) {
    var preAmpDb by remember { mutableFloatStateOf(profile.basePreAmpDb) }
    var mbcActive by remember { mutableStateOf(profile.mbcLowFreqActive) }
    var highPassCut by remember { mutableStateOf(profile.highPassCut31Hz) }
    var keywords by remember { mutableStateOf(profile.matchKeywordsCsv) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Editar ${profile.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column {
                    Text(
                        text = String.format(Locale.US, "Pre-Amp Base: %.1f dB", preAmpDb),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Slider(
                        value = preAmpDb,
                        onValueChange = { preAmpDb = it },
                        valueRange = -12f..0f,
                        steps = 23
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Compresor MBC Bajos (<120 Hz)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = mbcActive, onCheckedChange = { mbcActive = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Corte protector <45 Hz (Bocina)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = highPassCut, onCheckedChange = { highPassCut = it })
                }

                OutlinedTextField(
                    value = keywords,
                    onValueChange = { keywords = it },
                    label = { Text("Palabras clave Bluetooth (coma)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        profile.copy(
                            basePreAmpDb = preAmpDb,
                            mbcLowFreqActive = mbcActive,
                            highPassCut31Hz = highPassCut,
                            matchKeywordsCsv = keywords
                        )
                    )
                }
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
