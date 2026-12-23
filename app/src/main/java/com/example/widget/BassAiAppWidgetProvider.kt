package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.util.Log
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.service.BassAiEngineHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

private const val TAG = "BassAiAppWidget"

/**
 * Resizable (4x1 / 2x2) Dark Studio OLED Home Screen Widget allowing instant preset cycling,
 * Bass Boost toggle, and DSP master power control directly from the Android launcher.
 */
class BassAiAppWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        BassAiEngineHub.ensureInitialized(context.applicationContext)
        updateWidgets(context.applicationContext, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        BassAiEngineHub.ensureInitialized(appCtx)

        widgetScope.launch {
            try {
                when (action) {
                    ACTION_CYCLE_PRESET -> {
                        val settings = BassAiEngineHub.preferencesRepository.settingsFlow.first()
                        if (!settings.dspEnabled) {
                            BassAiEngineHub.preferencesRepository.setDspEnabled(true)
                        }
                        BassAiEngineHub.cycleNextPresetFromTile()
                    }
                    ACTION_TOGGLE_BASS -> {
                        BassAiEngineHub.toggleBassBoostFromWidget()
                    }
                    ACTION_TOGGLE_DSP -> {
                        val current = BassAiEngineHub.preferencesRepository.settingsFlow.first()
                        BassAiEngineHub.preferencesRepository.setDspEnabled(!current.dspEnabled)
                    }
                }
                requestWidgetUpdate(appCtx)
            } catch (e: Exception) {
                Log.w(TAG, "Error handling widget action $action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_CYCLE_PRESET = "com.example.widget.ACTION_CYCLE_PRESET"
        const val ACTION_TOGGLE_BASS = "com.example.widget.ACTION_TOGGLE_BASS"
        const val ACTION_TOGGLE_DSP = "com.example.widget.ACTION_TOGGLE_DSP"

        private val SUPPORTED_ACTIONS = setOf(
            ACTION_CYCLE_PRESET,
            ACTION_TOGGLE_BASS,
            ACTION_TOGGLE_DSP
        )

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun requestWidgetUpdate(context: Context) {
            try {
                val appCtx = context.applicationContext
                val manager = AppWidgetManager.getInstance(appCtx)
                val component = ComponentName(appCtx, BassAiAppWidgetProvider::class.java)
                val ids = manager.getAppWidgetIds(component)
                if (ids.isNotEmpty()) {
                    updateWidgets(appCtx, manager, ids)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed updating BassAI EQ widgets", e)
            }
        }

        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            val live = BassAiEngineHub.liveState.value
            val settings = BassAiEngineHub.latestSettings
            val dspOn = settings.dspEnabled
            val bassActive = dspOn && settings.extraBassDb >= 1.5f
            val profileName = live.activeProfileLabel.ifBlank { "Auto Híbrido" }
            val trackLine = if (live.currentTrackTitle.isNotBlank()) {
                "${live.currentTrackTitle} · ${live.detectedAppLabel}"
            } else if (dspOn) {
                String.format(Locale.US, "DSP Activo · Bajos +%.1f dB", settings.extraBassDb)
            } else {
                "Motor DSP en Bypass"
            }

            val views = RemoteViews(context.packageName, R.layout.widget_bassai_eq).apply {
                setTextViewText(R.id.widget_profile_title, "BassAI · $profileName")
                setTextViewText(R.id.widget_subtitle, trackLine)

                // DSP Power pill styling
                setTextViewText(R.id.widget_dsp_toggle_btn, if (dspOn) "DSP ON" else "BYPASS")
                setInt(
                    R.id.widget_dsp_toggle_btn,
                    "setBackgroundResource",
                    if (dspOn) R.drawable.widget_btn_neon_bg else R.drawable.widget_btn_muted_bg
                )
                setTextColor(
                    R.id.widget_dsp_toggle_btn,
                    if (dspOn) Color.parseColor("#00E676") else Color.parseColor("#8D99AE")
                )

                // Bass Boost button styling
                val bassText = if (bassActive) {
                    String.format(Locale.US, "Bajos +%.1f dB", settings.extraBassDb)
                } else {
                    "Bajos OFF"
                }
                setTextViewText(R.id.widget_toggle_bass_btn, bassText)
                setInt(
                    R.id.widget_toggle_bass_btn,
                    "setBackgroundResource",
                    if (bassActive) R.drawable.widget_btn_neon_bg else R.drawable.widget_btn_muted_bg
                )
                setTextColor(
                    R.id.widget_toggle_bass_btn,
                    if (bassActive) Color.parseColor("#00E676") else Color.parseColor("#9AA6B8")
                )

                // Preset button label
                val modeTag = when {
                    settings.manualPresetId != null -> "Preset"
                    settings.hasManualEqOverride -> "Manual"
                    else -> "Auto"
                }
                setTextViewText(R.id.widget_cycle_preset_btn, "Cambiar ($modeTag)")

                // PendingIntents
                setOnClickPendingIntent(
                    R.id.widget_header_open_app,
                    createOpenAppPendingIntent(context)
                )
                setOnClickPendingIntent(
                    R.id.widget_dsp_toggle_btn,
                    createActionPendingIntent(context, ACTION_TOGGLE_DSP, 101)
                )
                setOnClickPendingIntent(
                    R.id.widget_cycle_preset_btn,
                    createActionPendingIntent(context, ACTION_CYCLE_PRESET, 102)
                )
                setOnClickPendingIntent(
                    R.id.widget_toggle_bass_btn,
                    createActionPendingIntent(context, ACTION_TOGGLE_BASS, 103)
                )
            }

            appWidgetIds.forEach { id ->
                manager.updateAppWidget(id, views)
            }
        }

        private fun createOpenAppPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                100,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createActionPendingIntent(
            context: Context,
            action: String,
            requestCode: Int
        ): PendingIntent {
            val intent = Intent(context, BassAiAppWidgetProvider::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
