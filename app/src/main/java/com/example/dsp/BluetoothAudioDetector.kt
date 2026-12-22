package com.example.dsp

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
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
private const val ACTION_A2DP_CODEC_CONFIG_CHANGED =
    "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
private const val ACTION_A2DP_ACTIVE_DEVICE_CHANGED =
    "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED"
private const val EXTRA_A2DP_CODEC_STATUS =
    "android.bluetooth.extra.CODEC_STATUS"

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
    val matchedHardwareProfileId: String = HardwareProfileIds.NEUTRAL_CUSTOM,
    val activeCodecLabel: String? = null
)

class BluetoothAudioDetector(private val context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
    private val _connectedDevice = MutableStateFlow(ConnectedAudioDevice())
    val connectedDevice: StateFlow<ConnectedAudioDevice> = _connectedDevice.asStateFlow()

    @Volatile
    private var knownProfiles: List<HardwareProfileEntity> = emptyList()

    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null

    @Volatile
    private var lastReportedA2dpCodec: String? = null

    private var isRegistered = false
    private var a2dpProxyRequested = false

    private val a2dpServiceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.A2DP && proxy is BluetoothA2dp) {
                a2dpProxy = proxy
                val detected = queryActiveA2dpCodec(proxy)
                if (detected != null) {
                    lastReportedA2dpCodec = detected
                }
                refreshDevices()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            ensureA2dpProxyConnected()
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
                    ensureA2dpProxyConnected()
                    val btDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val safeName = extractBluetoothNameSafely(btDevice)
                    val codec = a2dpProxy?.let { queryActiveA2dpCodec(it, btDevice) } ?: lastReportedA2dpCodec
                    if (!safeName.isNullOrBlank()) {
                        val matched = matchHardwareProfileId(safeName, isBluetooth = true)
                        _connectedDevice.value = ConnectedAudioDevice(
                            deviceName = safeName,
                            transportType = AudioTransportType.BLUETOOTH_A2DP,
                            isBluetooth = true,
                            matchedHardwareProfileId = matched,
                            activeCodecLabel = codec
                        )
                    } else {
                        refreshDevices()
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    lastReportedA2dpCodec = null
                    refreshDevices()
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                ACTION_A2DP_ACTIVE_DEVICE_CHANGED -> {
                    ensureA2dpProxyConnected()
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        lastReportedA2dpCodec = null
                    }
                    refreshDevices()
                }
                ACTION_A2DP_CODEC_CONFIG_CHANGED -> {
                    val codecStatus: BluetoothCodecStatus? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(EXTRA_A2DP_CODEC_STATUS, BluetoothCodecStatus::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(EXTRA_A2DP_CODEC_STATUS)
                    }
                    val parsedCodec = parseCodecConfigLabel(codecStatus?.codecConfig)
                    if (parsedCodec != null) {
                        lastReportedA2dpCodec = parsedCodec
                    }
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
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(ACTION_A2DP_CODEC_CONFIG_CHANGED)
                addAction(ACTION_A2DP_ACTIVE_DEVICE_CHANGED)
            }
            ContextCompat.registerReceiver(
                context,
                aclReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            isRegistered = true
            ensureA2dpProxyConnected()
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
            val proxy = a2dpProxy
            if (proxy != null) {
                bluetoothManager?.adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering BluetoothAudioDetector", e)
        } finally {
            a2dpProxy = null
            a2dpProxyRequested = false
            isRegistered = false
        }
    }

    fun hasBluetoothConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED

    private fun ensureA2dpProxyConnected() {
        if (a2dpProxy != null || a2dpProxyRequested) return
        if (!hasBluetoothConnectPermission()) return
        try {
            val adapter: BluetoothAdapter = bluetoothManager?.adapter ?: return
            if (!adapter.isEnabled) return
            a2dpProxyRequested = adapter.getProfileProxy(context, a2dpServiceListener, BluetoothProfile.A2DP)
        } catch (se: SecurityException) {
            Log.w(TAG, "Missing BLUETOOTH_CONNECT for A2DP profile proxy", se)
        } catch (t: Throwable) {
            Log.w(TAG, "Could not bind BluetoothA2dp profile proxy: ${t.message}")
        }
    }

    fun refreshDevices() {
        ensureA2dpProxyConnected()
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
                val queriedCodec = if (canReadBtName) {
                    a2dpProxy?.let { queryActiveA2dpCodec(it) }
                } else {
                    null
                }
                if (queriedCodec != null) {
                    lastReportedA2dpCodec = queriedCodec
                }
                val codecLabel = queriedCodec
                    ?: lastReportedA2dpCodec
                    ?: inferCodecFromAudioDeviceInfo(btA2dp)
                    ?: "A2DP"
                ConnectedAudioDevice(
                    deviceName = name,
                    transportType = AudioTransportType.BLUETOOTH_A2DP,
                    isBluetooth = true,
                    matchedHardwareProfileId = if (canReadBtName) {
                        matchHardwareProfileId(name, isBluetooth = true)
                    } else {
                        HardwareProfileIds.NEUTRAL_CUSTOM
                    },
                    activeCodecLabel = codecLabel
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
                    },
                    activeCodecLabel = inferCodecFromAudioDeviceInfo(btBle) ?: "LC3"
                )
            }
            wired != null -> {
                lastReportedA2dpCodec = null
                val name = runCatching { wired.productName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Audífonos por cable / USB"
                ConnectedAudioDevice(
                    deviceName = name,
                    transportType = AudioTransportType.WIRED_HEADSET,
                    isBluetooth = false,
                    matchedHardwareProfileId = matchHardwareProfileId(name, isBluetooth = false),
                    activeCodecLabel = null
                )
            }
            else -> {
                lastReportedA2dpCodec = null
                ConnectedAudioDevice(
                    deviceName = "Altavoz interno",
                    transportType = AudioTransportType.INTERNAL_SPEAKER,
                    isBluetooth = false,
                    matchedHardwareProfileId = HardwareProfileIds.NEUTRAL_CUSTOM,
                    activeCodecLabel = null
                )
            }
        }
        _connectedDevice.value = resolved
    }

    /**
     * Queries active Bluetooth A2DP codec (LDAC / aptX HD / aptX / AAC / SBC / LC3 / Opus)
     * via [BluetoothA2dp] on compatible Android devices, failing silently to null if restricted by OEM/SDK.
     */
    private fun queryActiveA2dpCodec(
        proxy: BluetoothA2dp,
        preferredDevice: BluetoothDevice? = null
    ): String? {
        if (!hasBluetoothConnectPermission()) return null
        return try {
            val targetDevice = preferredDevice
                ?: runCatching {
                    val getActiveMethod = proxy.javaClass.getMethod("getActiveDevice")
                    getActiveMethod.invoke(proxy) as? BluetoothDevice
                }.getOrNull()
                ?: proxy.connectedDevices.firstOrNull()
                ?: return null

            val getCodecStatusMethod = proxy.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java)
            val status = getCodecStatusMethod.invoke(proxy, targetDevice) as? BluetoothCodecStatus
            parseCodecConfigLabel(status?.codecConfig)
        } catch (se: SecurityException) {
            Log.w(TAG, "Missing BLUETOOTH_CONNECT while querying A2DP codec", se)
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseCodecConfigLabel(config: BluetoothCodecConfig?): String? {
        if (config == null) return null
        // Try newer Android 13+ / OEM codec name string first when descriptive
        val rawName = runCatching {
            val method = config.javaClass.getMethod("getCodecName")
            (method.invoke(config) as? String)?.trim()
        }.getOrNull()

        if (!rawName.isNullOrBlank()) {
            val upper = rawName.uppercase()
            when {
                upper.contains("LDAC") -> return "LDAC"
                upper.contains("LHDC") -> return "LHDC"
                upper.contains("APTX ADAPTIVE") -> return "aptX Adaptive"
                upper.contains("APTX HD") || upper.contains("APTX_HD") -> return "aptX HD"
                upper.contains("APTX") -> return "aptX"
                upper.contains("LC3") -> return "LC3"
                upper.contains("OPUS") -> return "Opus"
                upper.contains("AAC") -> return "AAC"
                upper.contains("SBC") -> return "SBC"
            }
        }

        return when (config.codecType) {
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> "SBC"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> "AAC"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX -> "aptX"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC -> "LDAC"
            5 -> "LC3"
            6 -> "Opus"
            else -> null
        }
    }

    private fun inferCodecFromAudioDeviceInfo(device: AudioDeviceInfo): String? {
        return try {
            val encodings = device.encodings
            when {
                encodings.contains(AudioFormat.ENCODING_AAC_LC) ||
                    encodings.contains(AudioFormat.ENCODING_AAC_HE_V1) ||
                    encodings.contains(AudioFormat.ENCODING_AAC_HE_V2) ||
                    encodings.contains(AudioFormat.ENCODING_AAC_ELD) -> "AAC"
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    encodings.contains(AudioFormat.ENCODING_OPUS) -> "Opus"
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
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
