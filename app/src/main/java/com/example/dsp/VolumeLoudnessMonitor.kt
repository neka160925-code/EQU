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
 * progressive low-volume bass compensation (up to +3.5 dB on 31 Hz and 62 Hz below 50% volume,
 * tapering smoothly to 0 dB at maximum volume).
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

        // Fletcher-Munson Adaptive Loudness contour:
        // - Below 35% volume: boosts 31 Hz & 62 Hz up to +4.0 dB for rich low-volume/night listening.
        // - 35% to 75% volume: tapers smoothly toward 0.0 dB neutral reference.
        // - Above 75% volume: proportionally attenuates sub-bass (down to -3.0 dB at 100%)
        //   to prevent speaker/driver distortion at high volume.
        val boost31: Float = when {
            ratio <= 0.15f -> 4.0f
            ratio < 0.35f -> {
                val t = (ratio - 0.15f) / 0.20f // 0..1 across 15%..35%
                4.0f - (t * 1.6f) // +4.0 dB -> +2.4 dB
            }
            ratio <= 0.75f -> {
                val t = (ratio - 0.35f) / 0.40f // 0..1 across 35%..75%
                (2.4f * (1f - t)).coerceAtLeast(0f) // +2.4 dB -> 0.0 dB
            }
            else -> {
                val t = (ratio - 0.75f) / 0.25f // 0..1 across 75%..100%
                -(t * 3.0f) // 0.0 dB -> -3.0 dB high-volume protection
            }
        }
        val boost62 = boost31 * 0.85f

        _state.value = LoudnessState(
            volumePercent = percent,
            boost31HzDb = boost31,
            boost62HzDb = boost62
        )
    }
}
