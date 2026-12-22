package com.example.dsp

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.local.HardwareProfileEntity
import com.example.data.model.HardwareProfileIds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "BluetoothAudioDetector"

enum class AudioTransportType(val labelEs: String) {
    BLUETOOTH_A2DP("Bluetooth A2DP"),
    BLUETOOTH_LE("Bluetooth LE Audio"),
    WIRED_HEADSET("Audífonos / USB"),
    INTERNAL_SPEAKER("Altavoz del teléfono")
}

data class ConnectedAudioDevice(
    val deviceName: String = "Altavoz del teléfono",
    val transportType: AudioTransportType = AudioTransportType.INTERNAL_SPEAKER,
    val isBluetooth: Boolean = false,
    val matchedHardwareProfileId: String = HardwareProfileIds.NEUTRAL_CUSTOM
)

class BluetoothAudioDetector(private val context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val _connectedDevice = MutableStateFlow(ConnectedAudioDevice())
    val connectedDevice: StateFlow<ConnectedAudioDevice> = _connectedDevice.asStateFlow()

    @Volatile
    private var knownProfiles: List<HardwareProfileEntity> = emptyList()
    private var isRegistered = false

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshDevices()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshDevices()
        }
    }

    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val btDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val safeName = extractBluetoothNameSafely(btDevice)
                    if (!safeName.isNullOrBlank()) {
                        val matched = matchHardwareProfileId(safeName, isBluetooth = true)
                        _connectedDevice.value = ConnectedAudioDevice(
                            deviceName = safeName,
                            transportType = AudioTransportType.BLUETOOTH_A2DP,
                            isBluetooth = true,
                            matchedHardwareProfileId = matched
                        )
                    } else {
                        refreshDevices()
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    refreshDevices()
                }
            }
        }
    }

    fun updateHardwareProfiles(profiles: List<HardwareProfileEntity>) {
        knownProfiles = profiles
        refreshDevices()
    }

    fun start() {
        if (isRegistered) return
        try {
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            ContextCompat.registerReceiver(
                context,
                aclReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            isRegistered = true
            refreshDevices()
        } catch (e: Exception) {
            Log.w(TAG, "Error registering BluetoothAudioDetector", e)
        }
    }

    fun stop() {
        if (!isRegistered) return
        try {
            audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
            context.unregisterReceiver(aclReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering BluetoothAudioDetector", e)
        } finally {
            isRegistered = false
        }
    }

    fun hasBluetoothConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED

    fun refreshDevices() {
        val outputs = try {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed querying audio outputs", t)
            emptyArray()
        }
        val canReadBtName = hasBluetoothConnectPermission()

        val btA2dp = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        val btBle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }
        } else {
            null
        }
        val wired = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }

        val resolved = when {
            btA2dp != null -> {
                val name = if (canReadBtName) {
                    runCatching { btA2dp.productName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: "Dispositivo Bluetooth"
                } else {
                    "Audio Bluetooth (concede permiso BT)"
                }
                ConnectedAudioDevice(
                    deviceName = name,
                    transportType = AudioTransportType.BLUETOOTH_A2DP,
                    isBluetooth = true,
                    matchedHardwareProfileId = if (canReadBtName) {
                        matchHardwareProfileId(name, isBluetooth = true)
                    } else {
                        HardwareProfileIds.NEUTRAL_CUSTOM
                    }
                )
            }
            btBle != null -> {
                val name = if (canReadBtName) {
                    runCatching { btBle.productName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: "Audio Bluetooth LE"
                } else {
                    "Bluetooth LE (concede permiso BT)"
                }
                ConnectedAudioDevice(
                    deviceName = name,
                    transportType = AudioTransportType.BLUETOOTH_LE,
                    isBluetooth = true,
                    matchedHardwareProfileId = if (canReadBtName) {
                        val isBleSpeaker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            btBle.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                        matchHardwareProfileId(
                            deviceName = name,
                            isBluetooth = true,
                            isExplicitSpeaker = isBleSpeaker
                        )
                    } else {
                        HardwareProfileIds.NEUTRAL_CUSTOM
                    }
                )
            }
            wired != null -> {
                val name = runCatching { wired.productName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Audífonos por cable / USB"
                ConnectedAudioDevice(
                    deviceName = name,
                    transportType = AudioTransportType.WIRED_HEADSET,
                    isBluetooth = false,
                    matchedHardwareProfileId = matchHardwareProfileId(name, isBluetooth = false)
                )
            }
            else -> {
                ConnectedAudioDevice(
                    deviceName = "Altavoz interno",
                    transportType = AudioTransportType.INTERNAL_SPEAKER,
                    isBluetooth = false,
                    matchedHardwareProfileId = HardwareProfileIds.NEUTRAL_CUSTOM
                )
            }
        }
        _connectedDevice.value = resolved
    }

    private fun extractBluetoothNameSafely(device: BluetoothDevice?): String? {
        if (device == null || !hasBluetoothConnectPermission()) return null
        return try {
            device.name
        } catch (se: SecurityException) {
            Log.w(TAG, "Missing BLUETOOTH_CONNECT permission for device name", se)
            null
        } catch (t: Throwable) {
            Log.w(TAG, "Unexpected error reading Bluetooth device name", t)
            null
        }
    }

    fun matchHardwareProfileId(
        deviceName: String,
        isBluetooth: Boolean,
        isExplicitSpeaker: Boolean = false
    ): String {
        val lower = deviceName.lowercase()

        // Priority match: Soundcore Liberty 4 NC
        if (lower.contains("liberty 4 nc")) {
            return HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC
        }

        for (profile in knownProfiles) {
            val keywords = profile.matchKeywordsCsv
                .split(",")
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
            if (keywords.any { kw -> lower.contains(kw) }) {
                return profile.id
            }
        }

        if (isExplicitSpeaker || (isBluetooth && (
                lower.contains("speaker") ||
                    lower.contains("bocina") ||
                    lower.contains("jbl") ||
                    lower.contains("bose") ||
                    lower.contains("boom") ||
                    lower.contains("srs") ||
                    lower.contains("tribit") ||
                    lower.contains("marshall") ||
                    lower.contains("motion") ||
                    lower.contains("soundlink")
                ))
        ) {
            return HardwareProfileIds.BLUETOOTH_SPEAKER_BASS
        }

        if (lower.contains("liberty") || lower.contains("soundcore")) {
            return HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC
        }

        return HardwareProfileIds.NEUTRAL_CUSTOM
    }
}
