package com.example.service

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.example.data.local.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "BassAiTileService"

/**
 * Android Quick Settings Tile allowing 1-tap DSP toggle or preset cycling directly
 * from the system notification shade without opening the app.
 */
class BassAiTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        BassAiEngineHub.ensureInitialized(applicationContext)
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        BassAiEngineHub.ensureInitialized(applicationContext)
        scope.launch {
            try {
                val settings = BassAiEngineHub.preferencesRepository.settingsFlow.first()
                if (settings.tileActionMode == UserSettings.TILE_MODE_CYCLE_PRESET) {
                    if (!settings.dspEnabled) {
                        BassAiEngineHub.preferencesRepository.setDspEnabled(true)
                    } else {
                        BassAiEngineHub.cycleNextPresetFromTile()
                    }
                } else {
                    BassAiEngineHub.preferencesRepository.setDspEnabled(!settings.dspEnabled)
                }
                updateTileState()
            } catch (e: Exception) {
                Log.w(TAG, "Error handling Quick Settings tile click", e)
            }
        }
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val live = BassAiEngineHub.liveState.value
        val dspOn = BassAiEngineHub.latestSettings.dspEnabled
        val cycleMode = BassAiEngineHub.latestSettings.tileActionMode == UserSettings.TILE_MODE_CYCLE_PRESET

        tile.state = if (dspOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "BassAI EQ"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !dspOn -> "Bypass (Apagado)"
                cycleMode -> live.activeProfileLabel
                else -> "DSP · ${live.activeProfileLabel}"
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, BassAiTileService::class.java)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not request Quick Settings tile refresh", e)
            }
        }
    }
}
