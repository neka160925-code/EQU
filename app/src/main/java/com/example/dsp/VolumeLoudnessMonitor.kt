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
 * proportional bass compensation on 31 Hz and 62 Hz:
 * - Low volume (< 45%): smoothly boosts up to +2.5 dB over user base
 * - Medium volume (45% - 75%): preserves user setting untouched (0.0 dB)
 * - High volume (> 75%): gradually attenuates excess sub-bass down to -2.5 dB at 100%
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

        val (boost31, boost62) = computeProportionalBassCurve(ratio)

        _state.value = LoudnessState(
            volumePercent = percent,
            boost31HzDb = boost31,
            boost62HzDb = boost62
        )
    }

    companion object {
        const val LOW_VOLUME_MAX_BOOST_DB = 2.5f
        const val HIGH_VOLUME_MAX_ATTENUATION_DB = -2.5f

        /**
         * Maps physical STREAM_MUSIC volume ratio [0f..1f] to (boost31HzDb, boost62HzDb):
         * - < 45% (ratio < 0.45): smooth +2.5 dB reinforcement over user base (full +2.5 dB <= 15%, tapering to 0 dB at 45%)
         * - 45%..75% (0.45 <= ratio <= 0.75): strictly 0.0 dB (user adjustment untouched)
         * - > 75% (ratio > 0.75): smooth attenuation from 0.0 dB down to -2.5 dB at 100%
         */
        fun computeProportionalBassCurve(volumeRatio: Float): Pair<Float, Float> {
            val ratio = volumeRatio.coerceIn(0f, 1f)
            val boost31 = when {
                ratio <= 0.15f -> LOW_VOLUME_MAX_BOOST_DB
                ratio < 0.45f -> {
                    val t = (ratio - 0.15f) / 0.30f
                    LOW_VOLUME_MAX_BOOST_DB * (1f - t)
                }
                ratio <= 0.75f -> 0.0f
                else -> {
                    val t = ((ratio - 0.75f) / 0.25f).coerceIn(0f, 1f)
                    HIGH_VOLUME_MAX_ATTENUATION_DB * t
                }
            }
            val boost62 = if (boost31 >= 0f) {
                (boost31 * 0.80f).coerceIn(0f, LOW_VOLUME_MAX_BOOST_DB)
            } else {
                (boost31 * 0.72f).coerceIn(HIGH_VOLUME_MAX_ATTENUATION_DB, 0f)
            }
            return boost31 to boost62
        }
    }
}
