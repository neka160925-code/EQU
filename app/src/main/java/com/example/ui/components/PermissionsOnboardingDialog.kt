package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.example.service.MediaMonitorService

data class RuntimePermissionsStatus(
    val bluetoothConnectGranted: Boolean,
    val recordAudioGranted: Boolean,
    val postNotificationsGranted: Boolean,
    val notificationListenerGranted: Boolean
) {
    val allGranted: Boolean
        get() = bluetoothConnectGranted &&
            recordAudioGranted &&
            postNotificationsGranted &&
            notificationListenerGranted

    val grantedCount: Int
        get() = listOf(
            bluetoothConnectGranted,
            recordAudioGranted,
            postNotificationsGranted,
            notificationListenerGranted
        ).count { it }
}

fun readRuntimePermissionsStatus(context: Context): RuntimePermissionsStatus {
    val btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED

    val recordGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    val postNotifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED

    val listenerGranted = MediaMonitorService.isNotificationListenerEnabled(context)

    return RuntimePermissionsStatus(
        bluetoothConnectGranted = btGranted,
        recordAudioGranted = recordGranted,
        postNotificationsGranted = postNotifGranted,
        notificationListenerGranted = listenerGranted
    )
}

/**
 * Guided Dark Studio OLED welcome dialog that verifies and requests Android 12–15+
 * permissions sequentially: BLUETOOTH_CONNECT -> RECORD_AUDIO -> POST_NOTIFICATIONS -> NotificationListenerService.
 */
@Composable
fun PermissionsOnboardingDialog(
    status: RuntimePermissionsStatus,
    onRequestBluetooth: () -> Unit,
    onRequestRecordAudio: () -> Unit,
    onRequestPostNotifications: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onFinish: () -> Unit
) {
    Dialog(
        onDismissRequest = onFinish,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f),
                    RoundedCornerShape(24.dp)
                )
                .testTag("permissions_onboarding_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Configuración Inicial DSP",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Permisos Android 12–15+ (${status.grantedCount}/4 listos)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }

                Text(
                    text = "Concede estos permisos en orden para detectar tus audífonos Bluetooth, animar el espectro RTA con el limitador LED y leer Spotify/YouTube automáticamente.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PermissionStepCard(
                    stepNumber = 1,
                    title = "Bluetooth (BLUETOOTH_CONNECT)",
                    description = "Identifica tus audífonos o bocina (ej. Soundcore Liberty 4 NC) para aplicar su curva base.",
                    icon = Icons.Rounded.BluetoothAudio,
                    granted = status.bluetoothConnectGranted,
                    actionLabel = "Permitir",
                    onAction = onRequestBluetooth,
                    testTag = "perm_step_bluetooth"
                )

                PermissionStepCard(
                    stepNumber = 2,
                    title = "Espectro Visual (RECORD_AUDIO)",
                    description = "Requerido por Android Visualizer para el espectro en vivo y medidor LED (no graba audio).",
                    icon = Icons.Rounded.Mic,
                    granted = status.recordAudioGranted,
                    actionLabel = "Permitir",
                    onAction = onRequestRecordAudio,
                    testTag = "perm_step_audio"
                )

                PermissionStepCard(
                    stepNumber = 3,
                    title = "Notificaciones (POST_NOTIFICATIONS)",
                    description = "Permite mostrar avisos del estado DSP y reconexiones de sesión en Android 13+.",
                    icon = Icons.Rounded.Notifications,
                    granted = status.postNotificationsGranted,
                    actionLabel = "Permitir",
                    onAction = onRequestPostNotifications,
                    testTag = "perm_step_post_notif"
                )

                PermissionStepCard(
                    stepNumber = 4,
                    title = "Lectura de Media (NotificationListener)",
                    description = "Acceso especial para leer automáticamente canción, artista y carátula de Spotify y YouTube.",
                    icon = Icons.Rounded.NotificationsActive,
                    granted = status.notificationListenerGranted,
                    actionLabel = "Abrir",
                    onAction = onOpenNotificationListenerSettings,
                    testTag = "perm_step_listener"
                )

                Spacer(modifier = Modifier.height(2.dp))

                val nextActionLabel: String
                val nextAction: () -> Unit
                when {
                    !status.bluetoothConnectGranted -> {
                        nextActionLabel = "1. Conceder permiso Bluetooth"
                        nextAction = onRequestBluetooth
                    }
                    !status.recordAudioGranted -> {
                        nextActionLabel = "2. Conceder permiso Espectro Audio"
                        nextAction = onRequestRecordAudio
                    }
                    !status.postNotificationsGranted -> {
                        nextActionLabel = "3. Conceder permiso Notificaciones"
                        nextAction = onRequestPostNotifications
                    }
                    !status.notificationListenerGranted -> {
                        nextActionLabel = "4. Activar Acceso a Notificaciones"
                        nextAction = onOpenNotificationListenerSettings
                    }
                    else -> {
                        nextActionLabel = "Todo listo · Entrar a BassAI EQ"
                        nextAction = onFinish
                    }
                }

                Button(
                    onClick = nextAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("onboarding_next_permission_button")
                ) {
                    Text(
                        text = nextActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (!status.allGranted) {
                    TextButton(
                        onClick = onFinish,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("onboarding_skip_button")
                    ) {
                        Text(
                            text = "Continuar en modo básico (configurar después)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStepCard(
    stepNumber: Int,
    title: String,
    description: String,
    icon: ImageVector,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    testTag: String
) {
    val accent = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (granted) accent.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                RoundedCornerShape(14.dp)
            )
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "$stepNumber. $title",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (granted) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "Listo",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}
