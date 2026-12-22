package com.example.dsp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

private const val TAG = "AudioVisualizerEngine"
private const val SPECTRUM_BAR_COUNT = 24

enum class LimiterLedZone {
    IDLE,
    SAFE,
    LIMITING,
    CLIP_WARNING
}

data class SpectrumMeterState(
    val bars: List<Float> = List(SPECTRUM_BAR_COUNT) { 0f },
    val bassEnergy: Float = 0f,
    val peakDbfs: Float = -60f,
    val rmsDbfs: Float = -60f,
    val gainReductionDb: Float = 0f,
    val peakHoldGrDb: Float = 0f,
    val limiterZone: LimiterLedZone = LimiterLedZone.IDLE,
    val isVisualizerActive: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val attachedSessionId: Int = -1
)

/**
 * Real-time FFT Spectrum Analyzer and Limiter Gain-Reduction LED Meter backed by
 * Android's native [android.media.audiofx.Visualizer] bound to the active audio session.
 */
class AudioVisualizerEngine(private val context: Context) {
    private val lock = Any()
    private var visualizer: Visualizer? = null
    private var attachedSessionId: Int = -1
    private var uiActive: Boolean = false

    @Volatile
    private var currentMaxBoostDb: Float = 0f
    @Volatile
    private var currentInputGainDb: Float = 0f
    @Volatile
    private var currentLimiterEnabled: Boolean = true
    @Volatile
    private var currentDspEffectiveOn: Boolean = true

    private val smoothedBars = FloatArray(SPECTRUM_BAR_COUNT) { 0f }
    private var smoothedBassEnergy = 0f
    private var smoothedGrDb = 0f
    private var peakHoldGrDb = 0f
    private var peakHoldTicks = 0
    private val measurement = Visualizer.MeasurementPeakRms()

    private val _state = MutableStateFlow(
        SpectrumMeterState(hasAudioPermission = hasRecordAudioPermission())
    )
    val state: StateFlow<SpectrumMeterState> = _state.asStateFlow()

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun updateDspContext(
        appliedBandsDb: List<Float>,
        inputGainDb: Float,
        limiterEnabled: Boolean,
        dspEffectiveOn: Boolean
    ) {
        currentMaxBoostDb = appliedBandsDb.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        currentInputGainDb = inputGainDb
        currentLimiterEnabled = limiterEnabled
        currentDspEffectiveOn = dspEffectiveOn
    }

    fun setUiActive(active: Boolean, currentSessionId: Int) {
        synchronized(lock) {
            uiActive = active
            if (active) {
                attachInternal(currentSessionId, forceReconnect = false)
            } else {
                pauseVisualizerForBattery()
            }
        }
    }

    /**
     * Explicitly pauses Visualizer (`enabled = false`) when the UI enters ON_PAUSE
     * to immediately stop FFT capture and conserve battery, while avoiding crash if session died.
     */
    private fun pauseVisualizerForBattery() {
        try {
            visualizer?.enabled = false
        } catch (t: Throwable) {
            Log.w(TAG, "Visualizer session died before ON_PAUSE; releasing stale handle", t)
            releaseVisualizerOnly()
        }
        smoothedBars.fill(0f)
        smoothedBassEnergy = 0f
        smoothedGrDb = 0f
        peakHoldGrDb = 0f
        _state.value = _state.value.copy(
            bars = List(SPECTRUM_BAR_COUNT) { 0f },
            bassEnergy = 0f,
            gainReductionDb = 0f,
            peakHoldGrDb = 0f,
            limiterZone = LimiterLedZone.IDLE,
            isVisualizerActive = false
        )
    }

    fun attachToSession(sessionId: Int, forceReconnect: Boolean = false) {
        synchronized(lock) {
            attachedSessionId = sessionId
            if (!uiActive) {
                _state.value = _state.value.copy(
                    hasAudioPermission = hasRecordAudioPermission(),
                    attachedSessionId = sessionId,
                    isVisualizerActive = false
                )
                return
            }
            attachInternal(sessionId, forceReconnect)
        }
    }

    fun onPermissionChanged(currentSessionId: Int) {
        synchronized(lock) {
            val granted = hasRecordAudioPermission()
            _state.value = _state.value.copy(hasAudioPermission = granted)
            if (granted && uiActive) {
                attachInternal(currentSessionId, forceReconnect = true)
            } else if (!granted) {
                releaseVisualizerOnly()
            }
        }
    }

    private fun attachInternal(sessionId: Int, forceReconnect: Boolean) {
        val granted = hasRecordAudioPermission()
        if (!granted) {
            releaseVisualizerOnly()
            _state.value = SpectrumMeterState(
                hasAudioPermission = false,
                attachedSessionId = sessionId,
                isVisualizerActive = false
            )
            return
        }

        if (sessionId < 0) {
            releaseVisualizerOnly()
            _state.value = SpectrumMeterState(
                hasAudioPermission = true,
                attachedSessionId = -1,
                isVisualizerActive = false
            )
            return
        }

        if (!forceReconnect && visualizer != null && attachedSessionId == sessionId) {
            try {
                if (visualizer?.enabled == false) {
                    visualizer?.enabled = true
                }
                _state.value = _state.value.copy(
                    hasAudioPermission = true,
                    attachedSessionId = sessionId,
                    isVisualizerActive = true
                )
                return
            } catch (t: Throwable) {
                Log.w(TAG, "Stale Visualizer handle on session $sessionId; recreating", t)
            }
        }

        releaseVisualizerOnly()
        attachedSessionId = sessionId

        try {
            val vis = Visualizer(sessionId)
            val range = Visualizer.getCaptureSizeRange()
            val targetCaptureSize = range[1].coerceAtMost(1024).coerceAtLeast(range[0])
            vis.captureSize = targetCaptureSize
            vis.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            try {
                vis.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            } catch (_: Throwable) {
                // Some devices ignore PEAK_RMS mode; FFT fallback handles peaks automatically
            }

            val maxRate = Visualizer.getMaxCaptureRate()
            val captureRate = maxRate.coerceAtMost(20_000)

            vis.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) {
                        // Peak & FFT handled in onFftDataCapture to minimize allocations
                    }

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) {
                        if (!uiActive || fft == null || fft.size < 4) return
                        try {
                            processFftFrame(visualizer, fft, samplingRate)
                        } catch (t: Throwable) {
                            Log.w(TAG, "Safe catch in Visualizer FFT callback: ${t.message}")
                        }
                    }
                },
                captureRate,
                false,
                true
            )

            vis.enabled = true
            visualizer = vis
            _state.value = _state.value.copy(
                hasAudioPermission = true,
                attachedSessionId = sessionId,
                isVisualizerActive = true
            )
            Log.d(TAG, "Visualizer attached to audioSession=$sessionId (captureSize=$targetCaptureSize)")
        } catch (t: Throwable) {
            Log.w(TAG, "Visualizer unavailable on session $sessionId: ${t.message}")
            releaseVisualizerOnly()
            _state.value = SpectrumMeterState(
                hasAudioPermission = true,
                attachedSessionId = sessionId,
                isVisualizerActive = false
            )
        }
    }

    private fun processFftFrame(vis: Visualizer?, fft: ByteArray, samplingRateMilliHz: Int) {
        val sampleRateHz = (samplingRateMilliHz / 1000f).coerceAtLeast(44100f)
        val nBins = fft.size / 2
        if (nBins <= 2) return
        val nyquistHz = sampleRateHz / 2f

        val minFreq = 30f
        val maxFreq = 16000f.coerceAtMost(nyquistHz)
        val logMin = ln(minFreq.toDouble())
        val logMax = ln(maxFreq.toDouble())

        var peakLinear = 0f
        var bassAccum = 0f
        var bassBinsCount = 0

        for (barIdx in 0 until SPECTRUM_BAR_COUNT) {
            val f0 = kotlin.math.exp(logMin + (logMax - logMin) * (barIdx.toDouble() / SPECTRUM_BAR_COUNT)).toFloat()
            val f1 = kotlin.math.exp(logMin + (logMax - logMin) * ((barIdx + 1).toDouble() / SPECTRUM_BAR_COUNT)).toFloat()
            val binStart = ((f0 / nyquistHz) * nBins).toInt().coerceIn(1, nBins - 1)
            val binEnd = ((f1 / nyquistHz) * nBins).toInt().coerceIn(binStart, nBins - 1)

            var maxMag = 0f
            for (b in binStart..binEnd) {
                val re = fft[2 * b].toFloat()
                val im = if (2 * b + 1 < fft.size) fft[2 * b + 1].toFloat() else 0f
                val mag = hypot(re.toDouble(), im.toDouble()).toFloat() / 128f
                if (mag > maxMag) maxMag = mag
            }
            if (maxMag > peakLinear) peakLinear = maxMag

            // Convert magnitude to perceptually scaled [0..1] bar height (-48 dB floor)
            val db = if (maxMag > 0.0005f) 20f * log10(maxMag) else -60f
            val targetNorm = ((db + 44f) / 44f).coerceIn(0f, 1f)

            // Fast attack (0.65), smooth studio decay (0.22)
            val prev = smoothedBars[barIdx]
            smoothedBars[barIdx] = if (targetNorm > prev) {
                prev + (targetNorm - prev) * 0.65f
            } else {
                prev + (targetNorm - prev) * 0.22f
            }

            if (barIdx <= 5) {
                bassAccum += smoothedBars[barIdx]
                bassBinsCount++
            }
        }

        val rawBass = if (bassBinsCount > 0) (bassAccum / bassBinsCount).coerceIn(0f, 1f) else 0f
        smoothedBassEnergy = smoothedBassEnergy * 0.55f + rawBass * 0.45f

        // Read hardware Peak/RMS if available, else derive from FFT peak
        var peakDbfs = if (peakLinear > 0.0005f) (20f * log10(peakLinear)).coerceIn(-60f, 0f) else -60f
        var rmsDbfs = (peakDbfs - 4.5f).coerceIn(-60f, 0f)
        try {
            if (vis != null && vis.getMeasurementPeakRms(measurement) == Visualizer.SUCCESS) {
                // mPeak and mRms are in mB (e.g., -1200 mB = -12.0 dBFS, -9600 mB = silence)
                if (measurement.mPeak > -9600) {
                    peakDbfs = (measurement.mPeak / 100f).coerceIn(-60f, 0f)
                }
                if (measurement.mRms > -9600) {
                    rmsDbfs = (measurement.mRms / 100f).coerceIn(-60f, 0f)
                }
            }
        } catch (_: Exception) {
            // Keep FFT-derived peak estimate
        }

        // Compute Limiter Gain Reduction (Master Limiter threshold = -1.0 dBFS, ratio = 10:1)
        val netDriveDb = if (currentDspEffectiveOn) {
            (currentMaxBoostDb + currentInputGainDb).coerceAtLeast(0f)
        } else {
            0f
        }
        val estimatedPreLimiterPeakDbfs = peakDbfs + netDriveDb
        val limiterThresholdDbfs = -1.0f
        val overshootDb = (estimatedPreLimiterPeakDbfs - limiterThresholdDbfs).coerceAtLeast(0f)
        val instantGrDb = if (currentLimiterEnabled && currentDspEffectiveOn && overshootDb > 0f) {
            (overshootDb * (1f - 1f / 10f)).coerceIn(0f, 12f)
        } else if (!currentLimiterEnabled && estimatedPreLimiterPeakDbfs > 0f) {
            estimatedPreLimiterPeakDbfs.coerceIn(0f, 12f)
        } else {
            0f
        }

        smoothedGrDb = if (instantGrDb > smoothedGrDb) {
            smoothedGrDb + (instantGrDb - smoothedGrDb) * 0.72f
        } else {
            (smoothedGrDb * 0.80f).let { if (it < 0.05f) 0f else it }
        }

        if (smoothedGrDb >= peakHoldGrDb) {
            peakHoldGrDb = smoothedGrDb
            peakHoldTicks = 18 // Hold peak LED ~0.9 seconds
        } else if (peakHoldTicks > 0) {
            peakHoldTicks--
        } else {
            peakHoldGrDb = (peakHoldGrDb * 0.88f).let { if (it < 0.05f) 0f else it }
        }

        val zone = when {
            peakDbfs <= -54f -> LimiterLedZone.IDLE
            smoothedGrDb >= 3.2f || (!currentLimiterEnabled && estimatedPreLimiterPeakDbfs >= -0.3f) ->
                LimiterLedZone.CLIP_WARNING
            smoothedGrDb >= 0.45f -> LimiterLedZone.LIMITING
            else -> LimiterLedZone.SAFE
        }

        _state.value = SpectrumMeterState(
            bars = smoothedBars.toList(),
            bassEnergy = smoothedBassEnergy,
            peakDbfs = peakDbfs,
            rmsDbfs = rmsDbfs,
            gainReductionDb = smoothedGrDb,
            peakHoldGrDb = peakHoldGrDb,
            limiterZone = zone,
            isVisualizerActive = true,
            hasAudioPermission = true,
            attachedSessionId = attachedSessionId
        )
    }

    private fun releaseVisualizerOnly() {
        val vis = visualizer
        visualizer = null
        if (vis != null) {
            try {
                vis.enabled = false
            } catch (t: Throwable) {
                Log.w(TAG, "Error disabling Visualizer", t)
            }
            try {
                vis.release()
            } catch (t: Throwable) {
                Log.w(TAG, "Error releasing Visualizer", t)
            }
        }
        smoothedBars.fill(0f)
        smoothedBassEnergy = 0f
        smoothedGrDb = 0f
        peakHoldGrDb = 0f
    }

    fun release() {
        synchronized(lock) {
            uiActive = false
            releaseVisualizerOnly()
        }
    }
}
