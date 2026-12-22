package com.example.dsp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "VolumeLoudnessMonitor"
private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"

data class LoudnessState(
    val volumePercent: Int = 50,
    val boost31HzDb: Float = 0f,
    val boost62HzDb: Float = 0f
)

/**
 * Monitors STREAM_MUSIC volume changes via VOLUME_CHANGED_ACTION and calculates
 * real-time Fletcher-Munson loudness compensation on 31 Hz and 62 Hz:
 * - Boosts smoothly up to +4.5 dB when volume is below 40%
 * - Tapers smoothly down to 0.0 dB at and above 75% volume to prevent saturation with the active limiter.
 */
class VolumeLoudnessMonitor(private val context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(LoudnessState())
    val state: StateFlow<LoudnessState> = _state.asStateFlow()

    private var registered = false

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VOLUME_CHANGED) return
            val streamType = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, AudioManager.STREAM_MUSIC)
            if (streamType == AudioManager.STREAM_MUSIC) {
                refreshVolume()
            }
        }
    }

    fun start() {
        if (registered) return
        try {
            val filter = IntentFilter(ACTION_VOLUME_CHANGED)
            ContextCompat.registerReceiver(
                context,
                volumeReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            registered = true
            refreshVolume()
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering VolumeLoudnessMonitor", e)
        }
    }

    fun stop() {
        if (!registered) return
        try {
            context.unregisterReceiver(volumeReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering VolumeLoudnessMonitor", e)
        } finally {
            registered = false
        }
    }

    fun refreshVolume() {
        val am = audioManager ?: return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        val ratio = curVol.toFloat() / maxVol.toFloat()
        val percent = (ratio * 100f).toInt().coerceIn(0, 100)

        // Fletcher-Munson Adaptive Loudness contour for STREAM_MUSIC:
        // - <= 12% volume: maximum +4.5 dB sub-bass reinforcement on 31 Hz (+3.9 dB on 62 Hz).
        // - 12% to 40% volume: smooth ease from +4.5 dB down to +2.8 dB.
        // - 40% to 75% volume: smooth progressive taper from +2.8 dB down to 0.0 dB.
        // - >= 75% volume: strictly 0.0 dB so the active master limiter never saturates.
        val boost31: Float = when {
            ratio <= 0.12f -> 4.5f
            ratio <= 0.40f -> {
                val t = (ratio - 0.12f) / 0.28f
                4.5f - (t * 1.7f) // +4.5 dB -> +2.8 dB
            }
            ratio < 0.75f -> {
                val t = (ratio - 0.40f) / 0.35f
                (2.8f * (1f - t)).coerceAtLeast(0f) // +2.8 dB -> 0.0 dB
            }
            else -> 0.0f
        }
        val boost62 = (boost31 * 0.86f).coerceIn(0f, 4.5f)

        _state.value = LoudnessState(
            volumePercent = percent,
            boost31HzDb = boost31,
            boost62HzDb = boost62
        )
    }
}
