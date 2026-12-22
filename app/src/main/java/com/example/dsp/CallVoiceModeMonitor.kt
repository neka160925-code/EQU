package com.example.dsp

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private const val TAG = "CallVoiceModeMonitor"

data class CallAudioModeState(
    val isInCall: Boolean = false,
    val audioMode: Int = AudioManager.MODE_NORMAL,
    val modeLabel: String = "Normal"
)

/**
 * Monitors Android [AudioManager] audio mode changes (`MODE_IN_CALL`, `MODE_IN_COMMUNICATION`,
 * `MODE_NORMAL`) with zero dangerous phone permissions.
 *
 * Uses [AudioManager.OnModeChangedListener] on Android 12+ (API 31+) and a lightweight polling
 * fallback on older API levels so telephone and VoIP calls are detected reliably and musical
 * profiles are restored immediately when returning to [AudioManager.MODE_NORMAL].
 */
class CallVoiceModeMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var started = false
    private var modeListenerExecutor: ExecutorService? = null
    private var api31ModeListener: Any? = null
    private var legacyPollJob: Job? = null

    private val _state = MutableStateFlow(CallAudioModeState())
    val state: StateFlow<CallAudioModeState> = _state.asStateFlow()

    fun start() {
        if (started) {
            checkCurrentModeNow()
            return
        }
        started = true
        checkCurrentModeNow()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            registerApi31ModeListener()
        } else {
            startLegacyModePolling()
        }
    }

    fun checkCurrentModeNow() {
        val currentMode = try {
            audioManager?.mode ?: AudioManager.MODE_NORMAL
        } catch (t: Throwable) {
            Log.w(TAG, "Failed reading AudioManager.mode: ${t.message}")
            AudioManager.MODE_NORMAL
        }
        updateMode(currentMode)
    }

    private fun registerApi31ModeListener() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            val executor = Executors.newSingleThreadExecutor()
            val listener = AudioManager.OnModeChangedListener { newMode ->
                updateMode(newMode)
            }
            am.addOnModeChangedListener(executor, listener)
            modeListenerExecutor = executor
            api31ModeListener = listener
            Log.d(TAG, "Registered AudioManager.OnModeChangedListener (API 31+)")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed registering OnModeChangedListener; falling back to polling: ${t.message}")
            startLegacyModePolling()
        }
    }

    private fun startLegacyModePolling() {
        if (legacyPollJob?.isActive == true) return
        legacyPollJob = scope.launch {
            while (isActive) {
                checkCurrentModeNow()
                delay(1_500L)
            }
        }
    }

    private fun updateMode(mode: Int) {
        val inCall = isActiveCallMode(mode)
        val label = describeMode(mode)
        val prev = _state.value
        if (prev.isInCall != inCall || prev.audioMode != mode) {
            _state.value = CallAudioModeState(
                isInCall = inCall,
                audioMode = mode,
                modeLabel = label
            )
            Log.d(TAG, "AudioManager mode changed -> $label (inCall=$inCall)")
        }
    }

    fun stop() {
        started = false
        legacyPollJob?.cancel()
        legacyPollJob = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = api31ModeListener as? AudioManager.OnModeChangedListener
            api31ModeListener = null
            if (listener != null) {
                try {
                    audioManager?.removeOnModeChangedListener(listener)
                } catch (_: Throwable) {
                    // Safe ignore during teardown
                }
            }
        }
        try {
            modeListenerExecutor?.shutdownNow()
        } catch (_: Throwable) {
            // Safe ignore
        }
        modeListenerExecutor = null
    }

    private fun isActiveCallMode(mode: Int): Boolean {
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING) {
            return true
        }
        return false
    }

    private fun describeMode(mode: Int): String = when (mode) {
        AudioManager.MODE_IN_CALL -> "Llamada telefónica"
        AudioManager.MODE_IN_COMMUNICATION -> "Llamada VoIP"
        AudioManager.MODE_RINGTONE -> "Timbrando"
        AudioManager.MODE_NORMAL -> "Normal"
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING) {
            "Filtro de llamada"
        } else {
            "Audio activo"
        }
    }
}
