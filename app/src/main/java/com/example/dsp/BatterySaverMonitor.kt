package com.example.dsp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "BatterySaverMonitor"

data class BatteryPowerState(
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val isBelowThreshold: Boolean = false
)

/**
 * Monitors battery percentage via ACTION_BATTERY_CHANGED (zero runtime permissions)
 * to automatically trigger Smart Battery Saver (< 20%), pausing RTA Visualizer animations
 * and secondary analyses while keeping the native DynamicsProcessing DSP engine active.
 */
class BatterySaverMonitor(private val context: Context) {
    private val _state = MutableStateFlow(BatteryPowerState())
    val state: StateFlow<BatteryPowerState> = _state.asStateFlow()

    private var registered = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                parseAndEmit(intent)
            }
        }
    }

    fun start() {
        if (registered) return
        try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val stickyIntent = ContextCompat.registerReceiver(
                context,
                batteryReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            registered = true
            if (stickyIntent != null) {
                parseAndEmit(stickyIntent)
            } else {
                readFallbackBatteryManager()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error registering BatterySaverMonitor", e)
            readFallbackBatteryManager()
        }
    }

    fun stop() {
        if (!registered) return
        try {
            context.unregisterReceiver(batteryReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering BatterySaverMonitor", e)
        } finally {
            registered = false
        }
    }

    private fun parseAndEmit(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = if (level >= 0) {
            ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
        } else {
            queryBatteryManagerCapacity()
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val below20 = percent in 0 until LOW_BATTERY_THRESHOLD_PERCENT

        val next = BatteryPowerState(
            batteryPercent = percent,
            isCharging = charging,
            isBelowThreshold = below20
        )
        if (_state.value != next) {
            _state.value = next
        }
    }

    private fun readFallbackBatteryManager() {
        val percent = queryBatteryManagerCapacity()
        _state.value = BatteryPowerState(
            batteryPercent = percent,
            isCharging = false,
            isBelowThreshold = percent in 0 until LOW_BATTERY_THRESHOLD_PERCENT
        )
    }

    private fun queryBatteryManagerCapacity(): Int {
        return try {
            val bm = context.getSystemService(BatteryManager::class.java)
            val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
            if (cap in 0..100) cap else 100
        } catch (_: Exception) {
            100
        }
    }

    companion object {
        const val LOW_BATTERY_THRESHOLD_PERCENT = 20
    }
}
