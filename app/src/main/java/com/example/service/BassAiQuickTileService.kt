package com.example.service

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.example.R
import com.example.data.local.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "BassAiQuickTileService"

/**
 * Android Quick Settings TileService allowing 1-tap toggle between Active / Bypass
 * or cycling through saved BassAI EQ profiles directly from the notification shade
 * without opening the app.
 */
class BassAiQuickTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onTileAdded() {
        super.onTileAdded()
        BassAiEngineHub.ensureInitialized(applicationContext)
        updateTileState()
    }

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
                    if (!settings.dspEnabled || BassAiEngineHub.dspTelemetry.value.isMomentaryBypassed) {
                        BassAiEngineHub.setMomentaryBypass(false)
                        BassAiEngineHub.preferencesRepository.setDspEnabled(true)
                        updateTileState(dspOnOverride = true)
                    } else {
                        val appliedName = BassAiEngineHub.cycleNextPresetFromTile()
                        updateTileState(dspOnOverride = true, profileLabelOverride = appliedName)
                    }
                } else {
                    val currentlyBypassed = !settings.dspEnabled || BassAiEngineHub.dspTelemetry.value.isMomentaryBypassed
                    if (currentlyBypassed) {
                        BassAiEngineHub.setMomentaryBypass(false)
                        BassAiEngineHub.preferencesRepository.setDspEnabled(true)
                        updateTileState(dspOnOverride = true)
                    } else {
                        BassAiEngineHub.preferencesRepository.setDspEnabled(false)
                        updateTileState(dspOnOverride = false)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error handling Quick Settings tile click", e)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun updateTileState(
        dspOnOverride: Boolean? = null,
        profileLabelOverride: String? = null
    ) {
        val tile = qsTile ?: return
        val live = BassAiEngineHub.liveState.value
        val telemetry = BassAiEngineHub.dspTelemetry.value
        val settings = BassAiEngineHub.latestSettings
        val dspActive = dspOnOverride ?: (settings.dspEnabled && !telemetry.isMomentaryBypassed)
        val cycleMode = settings.tileActionMode == UserSettings.TILE_MODE_CYCLE_PRESET
        val profileLabel = profileLabelOverride?.takeIf { it.isNotBlank() } ?: live.activeProfileLabel

        tile.state = if (dspActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "BassAI EQ"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !dspActive -> "Bypass (Sin EQ)"
                cycleMode -> "Perfil · $profileLabel"
                else -> "Activo · $profileLabel"
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = if (dspActive) {
                "Activo: $profileLabel"
            } else {
                "Bypass desactivado"
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, BassAiQuickTileService::class.java)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Could not request Quick Settings tile refresh", e)
            }
        }

        /**
         * Prompts Android 13+ (API 33+) system dialog to pin BassAI EQ directly
         * into the Quick Settings notification shade with 1 tap.
         */
        fun requestPinTile(
            context: Context,
            onResultMessage: (String) -> Unit
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                onResultMessage("Desliza el Panel Rápido de Android, toca Editar y arrastra 'BassAI EQ'")
                return
            }
            try {
                val statusBarManager = context.getSystemService(StatusBarManager::class.java)
                if (statusBarManager == null) {
                    onResultMessage("Añade 'BassAI EQ' manualmente desde Editar en el Panel Rápido")
                    return
                }
                statusBarManager.requestAddTileService(
                    ComponentName(context.applicationContext, BassAiQuickTileService::class.java),
                    "BassAI EQ",
                    Icon.createWithResource(context, R.drawable.ic_tile_bassai),
                    context.mainExecutor
                ) { resultCode ->
                    val message = when (resultCode) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                            "Mosaico BassAI EQ añadido al Panel Rápido de Android"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                            "BassAI EQ ya está añadido en tu Panel Rápido"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED ->
                            "No se añadió el mosaico; puedes agregarlo editando el Panel Rápido"
                        else ->
                            "Abre el Panel Rápido y toca Editar para añadir 'BassAI EQ'"
                    }
                    onResultMessage(message)
                }
            } catch (e: Exception) {
                Log.w(TAG, "requestAddTileService failed", e)
                onResultMessage("Desliza el Panel Rápido, toca Editar y arrastra el mosaico 'BassAI EQ'")
            }
        }
    }
}
