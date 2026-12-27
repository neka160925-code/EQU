package com.example.dsp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.model.EQ_FREQUENCIES_HZ
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sqrt

private const val TAG = "AudioVisualizerEngine"
const val SPECTRUM_BAR_COUNT = 24

enum class LimiterLedZone {
    IDLE,
    BYPASSED,
    SAFE,
    LIMITING,
    CLIP_WARNING
}

data class LimiterMeterSnapshot(
    val peakInDb: Float = -60f,
    val ceilingDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB,
    val gainReductionDb: Float = 0f,
    val peakHoldGrDb: Float = 0f,
    val limiterZone: LimiterLedZone = LimiterLedZone.IDLE,
    val isBypassed: Boolean = false
)

/**
 * Pure, stateful ballistics and transfer-curve evaluator for the DynamicsProcessing Limiter GR meter.
 *
 * Physics:
 * - Uses the real limiter transfer slope `1 - 1 / ratio` (e.g., `0.5f` for 2.0:1) rather than a
 *   hardcoded brickwall factor.
 * - Never sums raw EQ bands or blindly adds static max band boost onto post-DSP peaks.
 * - Computes [peakInDb] from the post-limiter peak inverted through the limiter curve above
 *   [ceilingDb], blending in energy-weighted uncompensated stage gain only when output approaches
 *   0 dBFS digital full-scale (where integer PCM clips measurement headroom).
 * - Applies sustained hold ([CLIP_SUSTAIN_HOLD_MS] = 120 ms) + hysteresis before entering red
 *   [LimiterLedZone.CLIP_WARNING], separating controlled limiting (amber) from sustained saturation.
 * - Immediately zeroes GR, peak-hold, and saturation state when bypassed.
 */
class LimiterMeterEvaluator {
    private var smoothedGrDb: Float = 0f
    private var peakHoldGrDb: Float = 0f
    private var peakHoldUntilMs: Long = 0L
    private var clipSustainStartMs: Long = 0L
    private var clipHoldUntilMs: Long = 0L
    private var lastUpdateMs: Long = 0L
    private var activeZone: LimiterLedZone = LimiterLedZone.IDLE

    fun reset(
        ceilingDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB,
        peakOutDb: Float = -60f,
        isMomentaryBypassed: Boolean = false
    ): LimiterMeterSnapshot {
        smoothedGrDb = 0f
        peakHoldGrDb = 0f
        peakHoldUntilMs = 0L
        clipSustainStartMs = 0L
        clipHoldUntilMs = 0L
        lastUpdateMs = 0L
        activeZone = if (isMomentaryBypassed) LimiterLedZone.BYPASSED else LimiterLedZone.IDLE
        return LimiterMeterSnapshot(
            peakInDb = peakOutDb.coerceIn(-60f, 0f),
            ceilingDb = ceilingDb,
            gainReductionDb = 0f,
            peakHoldGrDb = 0f,
            limiterZone = activeZone,
            isBypassed = isMomentaryBypassed
        )
    }

    fun evaluateFrame(
        peakOutDbfs: Float,
        weightedNetStageGainDb: Float,
        ceilingDb: Float,
        limiterRatio: Float,
        limiterEnabled: Boolean,
        dspEffectiveOn: Boolean,
        isMomentaryBypassed: Boolean,
        nowMs: Long
    ): LimiterMeterSnapshot {
        if (!dspEffectiveOn || isMomentaryBypassed) {
            return reset(
                ceilingDb = ceilingDb,
                peakOutDb = peakOutDbfs,
                isMomentaryBypassed = isMomentaryBypassed
            )
        }

        val safeRatio = limiterRatio.coerceAtLeast(1.01f)
        val grSlope = (1f - (1f / safeRatio)).coerceIn(0f, 1f)
        val dtMs = if (lastUpdateMs > 0L) (nowMs - lastUpdateMs).coerceIn(10L, 250L) else 50L
        lastUpdateMs = nowMs

        val clampedPeakOut = peakOutDbfs.coerceIn(-60f, 0f)
        val residualNetDrive = weightedNetStageGainDb.coerceAtLeast(0f)

        // Only when post-DSP output actually crosses ceilingDb is the limiter actively reducing gain.
        // Near 0 dBFS digital full-scale (> -0.25 dBFS), integer PCM caps peakOut at 0 dBFS, so we
        // smoothly blend in residual energy-weighted net stage drive to estimate true pre-limiter peak.
        val ceilingTouchFactor = ((clampedPeakOut + 0.25f) / 0.25f).coerceIn(0f, 1f)
        val peakInDb = if (clampedPeakOut > ceilingDb) {
            val outputOvershootDb = (clampedPeakOut - ceilingDb) * safeRatio
            (ceilingDb + outputOvershootDb + residualNetDrive * ceilingTouchFactor).coerceIn(-60f, 18f)
        } else {
            clampedPeakOut
        }

        val overshootDb = (peakInDb - ceilingDb).coerceAtLeast(0f)
        val instantGrDb = if (limiterEnabled && overshootDb > 0f) {
            (overshootDb * grSlope).coerceIn(0f, MAX_METER_GR_DB)
        } else {
            0f
        }

        // Coherent time-constant attack/release ballistics
        val attackCoeff = (1f - exp(-dtMs.toFloat() / ATTACK_TAU_MS)).coerceIn(0.20f, 0.90f)
        val releaseCoeff = (1f - exp(-dtMs.toFloat() / RELEASE_TAU_MS)).coerceIn(0.08f, 0.70f)
        smoothedGrDb = if (instantGrDb >= smoothedGrDb) {
            smoothedGrDb + (instantGrDb - smoothedGrDb) * attackCoeff
        } else {
            val decayed = smoothedGrDb + (instantGrDb - smoothedGrDb) * releaseCoeff
            if (decayed < 0.05f) 0f else decayed
        }

        // Time-based peak-hold (120 ms) + smooth release
        if (smoothedGrDb >= peakHoldGrDb) {
            peakHoldGrDb = smoothedGrDb
            peakHoldUntilMs = nowMs + PEAK_HOLD_MS
        } else if (nowMs >= peakHoldUntilMs) {
            val peakReleaseCoeff = (1f - exp(-dtMs.toFloat() / PEAK_RELEASE_TAU_MS)).coerceIn(0.06f, 0.55f)
            val decayed = peakHoldGrDb + (smoothedGrDb - peakHoldGrDb) * peakReleaseCoeff
            peakHoldGrDb = if (decayed < 0.05f) 0f else decayed
        }

        // Saturation alert requires sustained hold (120 ms) + hysteresis to avoid false alarms on brief transients
        val saturationCandidate = if (limiterEnabled) {
            smoothedGrDb >= CLIP_ENTER_GR_DB || (clampedPeakOut >= -0.05f && smoothedGrDb >= CLIP_CEILING_GR_DB)
        } else {
            peakInDb >= 0.0f
        }
        val saturationClear = if (limiterEnabled) {
            smoothedGrDb < CLIP_EXIT_GR_DB
        } else {
            peakInDb < -0.5f
        }

        if (saturationCandidate) {
            if (clipSustainStartMs == 0L) {
                clipSustainStartMs = nowMs
            }
            if ((nowMs - clipSustainStartMs) >= CLIP_SUSTAIN_HOLD_MS) {
                activeZone = LimiterLedZone.CLIP_WARNING
                clipHoldUntilMs = nowMs + CLIP_RELEASE_HOLD_MS
            }
        } else {
            clipSustainStartMs = 0L
        }

        val resolvedZone = when {
            clampedPeakOut <= -54f && smoothedGrDb < 0.05f -> {
                clipHoldUntilMs = 0L
                LimiterLedZone.IDLE
            }
            activeZone == LimiterLedZone.CLIP_WARNING -> {
                if (saturationClear && nowMs >= clipHoldUntilMs) {
                    if (smoothedGrDb >= LIMITING_ENTER_GR_DB) LimiterLedZone.LIMITING else LimiterLedZone.SAFE
                } else {
                    LimiterLedZone.CLIP_WARNING
                }
            }
            activeZone == LimiterLedZone.LIMITING -> {
                if (smoothedGrDb < LIMITING_EXIT_GR_DB) LimiterLedZone.SAFE else LimiterLedZone.LIMITING
            }
            smoothedGrDb >= LIMITING_ENTER_GR_DB -> LimiterLedZone.LIMITING
            else -> LimiterLedZone.SAFE
        }
        activeZone = resolvedZone

        return LimiterMeterSnapshot(
            peakInDb = peakInDb,
            ceilingDb = ceilingDb,
            gainReductionDb = smoothedGrDb,
            peakHoldGrDb = peakHoldGrDb,
            limiterZone = resolvedZone,
            isBypassed = false
        )
    }

    companion object {
        const val MAX_METER_GR_DB: Float = 12.0f
        const val LIMITING_ENTER_GR_DB: Float = 0.50f
        const val LIMITING_EXIT_GR_DB: Float = 0.25f
        const val CLIP_ENTER_GR_DB: Float = 6.0f
        const val CLIP_CEILING_GR_DB: Float = 5.5f
        const val CLIP_EXIT_GR_DB: Float = 4.8f
        const val CLIP_SUSTAIN_HOLD_MS: Long = 120L
        const val CLIP_RELEASE_HOLD_MS: Long = 220L
        const val PEAK_HOLD_MS: Long = 120L
        private const val ATTACK_TAU_MS: Float = 24f
        private const val RELEASE_TAU_MS: Float = 150f
        private const val PEAK_RELEASE_TAU_MS: Float = 240f
    }
}

/**
 * Snapshot emitted at Visualizer.getMaxCaptureRate()/2 without allocating Lists or FloatArrays per frame.
 * [bars] points to a double-buffered FloatArray owned by [AudioVisualizerEngine], and [frameId]
 * guarantees StateFlow structural updates on every new audio frame.
 */
data class SpectrumMeterState(
    val bars: FloatArray = EMPTY_BARS,
    val bassEnergy: Float = 0f,
    val peakDbfs: Float = -60f,
    val rmsDbfs: Float = -60f,
    val peakInDb: Float = -60f,
    val ceilingDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB,
    val gainReductionDb: Float = 0f,
    val peakHoldGrDb: Float = 0f,
    val limiterZone: LimiterLedZone = LimiterLedZone.IDLE,
    val isBypassed: Boolean = false,
    val isVisualizerActive: Boolean = false,
    val isBatteryEcoPaused: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val attachedSessionId: Int = -1,
    val frameId: Long = 0L
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpectrumMeterState) return false
        return frameId == other.frameId &&
            isVisualizerActive == other.isVisualizerActive &&
            isBatteryEcoPaused == other.isBatteryEcoPaused &&
            hasAudioPermission == other.hasAudioPermission &&
            attachedSessionId == other.attachedSessionId &&
            limiterZone == other.limiterZone &&
            isBypassed == other.isBypassed
    }

    override fun hashCode(): Int {
        var result = frameId.hashCode()
        result = 31 * result + isVisualizerActive.hashCode()
        result = 31 * result + isBatteryEcoPaused.hashCode()
        result = 31 * result + hasAudioPermission.hashCode()
        result = 31 * result + attachedSessionId
        result = 31 * result + limiterZone.hashCode()
        result = 31 * result + isBypassed.hashCode()
        return result
    }

    companion object {
        val EMPTY_BARS = FloatArray(SPECTRUM_BAR_COUNT)
    }
}

/**
 * Real-time FFT Spectrum Analyzer and Limiter Gain-Reduction LED Meter backed by
 * Android's native [android.media.audiofx.Visualizer] at getMaxCaptureRate()/2 with
 * zero-allocation in-memory exponential smoothing.
 */
class AudioVisualizerEngine(private val context: Context) {
    private val lock = Any()
    private var visualizer: Visualizer? = null
    private var attachedSessionId: Int = -1
    private var uiActive: Boolean = false
    private var batteryEcoSuspended: Boolean = false

    // Active DSP parameters mirrored without per-frame heap allocation
    private val currentAppliedBandsDb = FloatArray(10) { 0f }
    @Volatile
    private var currentInputGainDb: Float = 0f
    @Volatile
    private var currentMbcLowPostGainDb: Float = 0f
    @Volatile
    private var currentLimiterThresholdDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB
    @Volatile
    private var currentLimiterRatio: Float = AudioDspManager.LIMITER_RATIO
    @Volatile
    private var currentLimiterEnabled: Boolean = true
    @Volatile
    private var currentDspEffectiveOn: Boolean = true
    @Volatile
    private var currentMomentaryBypassed: Boolean = false

    // Double-buffered reusable bar arrays so neither FFT callback nor Compose onDraw allocates FloatArrays
    private val smoothedBars = FloatArray(SPECTRUM_BAR_COUNT)
    private val frontBufferA = FloatArray(SPECTRUM_BAR_COUNT)
    private val frontBufferB = FloatArray(SPECTRUM_BAR_COUNT)
    private var useBufferA = true

    // Precomputed logarithmic FFT bin ranges and nearest 10-band EQ mapping
    private val binStarts = IntArray(SPECTRUM_BAR_COUNT)
    private val binEnds = IntArray(SPECTRUM_BAR_COUNT)
    private val barToEqBandIndex = IntArray(SPECTRUM_BAR_COUNT)
    private val barIsLowMbcBand = BooleanArray(SPECTRUM_BAR_COUNT)
    private var cachedBinFftSize = -1
    private var cachedBinSampleRateMilliHz = -1

    private var smoothedBassEnergy = 0f
    private val limiterEvaluator = LimiterMeterEvaluator()
    private var frameCounter = 0L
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
        dspEffectiveOn: Boolean,
        mbcLowPostGainDb: Float = 0f,
        limiterThresholdDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB,
        limiterRatio: Float = AudioDspManager.LIMITER_RATIO,
        isMomentaryBypassed: Boolean = false
    ) {
        synchronized(lock) {
            for (i in 0 until 10) {
                currentAppliedBandsDb[i] = appliedBandsDb.getOrElse(i) { 0f }
            }
            currentInputGainDb = inputGainDb
            currentMbcLowPostGainDb = mbcLowPostGainDb.coerceAtLeast(0f)
            currentLimiterThresholdDb = limiterThresholdDb
            currentLimiterRatio = limiterRatio.coerceAtLeast(1.01f)
            currentLimiterEnabled = limiterEnabled
            currentDspEffectiveOn = dspEffectiveOn
            currentMomentaryBypassed = isMomentaryBypassed

            // Immediate hard reset on A/B Bypass or DSP OFF: zero GR, peak-hold, and saturation state immediately
            if (!dspEffectiveOn || isMomentaryBypassed) {
                val prev = _state.value
                val resetSnap = limiterEvaluator.reset(
                    ceilingDb = currentLimiterThresholdDb,
                    peakOutDb = if (prev.isVisualizerActive) prev.peakDbfs else -60f,
                    isMomentaryBypassed = isMomentaryBypassed
                )
                frameCounter++
                _state.value = prev.copy(
                    peakInDb = resetSnap.peakInDb,
                    ceilingDb = resetSnap.ceilingDb,
                    gainReductionDb = 0f,
                    peakHoldGrDb = 0f,
                    limiterZone = resetSnap.limiterZone,
                    isBypassed = isMomentaryBypassed || !dspEffectiveOn,
                    frameId = frameCounter
                )
            } else if (_state.value.isBypassed) {
                // Exiting bypass: clear bypass flag immediately so UI returns cleanly to live metering
                val prev = _state.value
                frameCounter++
                _state.value = prev.copy(
                    ceilingDb = currentLimiterThresholdDb,
                    isBypassed = false,
                    limiterZone = if (prev.isVisualizerActive && prev.peakDbfs > -54f) {
                        LimiterLedZone.SAFE
                    } else {
                        LimiterLedZone.IDLE
                    },
                    frameId = frameCounter
                )
            }
        }
    }

    fun setUiActive(active: Boolean, currentSessionId: Int) {
        synchronized(lock) {
            if (uiActive == active && (active && !batteryEcoSuspended && visualizer?.enabled == true)) return
            uiActive = active
            if (active && !batteryEcoSuspended) {
                attachInternal(currentSessionId, forceReconnect = false)
            } else {
                pauseVisualizerForBattery()
            }
        }
    }

    /**
     * Suspends native FFT Visualizer capture when Smart Battery Saver (< 20%) is active,
     * keeping CPU & GPU draw overhead at zero while DynamicsProcessing DSP stays active.
     */
    fun setBatteryEcoSuspended(suspended: Boolean, currentSessionId: Int) {
        synchronized(lock) {
            if (batteryEcoSuspended == suspended) return
            batteryEcoSuspended = suspended
            if (suspended) {
                pauseVisualizerForBattery()
            } else if (uiActive) {
                attachInternal(currentSessionId, forceReconnect = false)
            } else {
                frameCounter++
                _state.value = _state.value.copy(
                    isBatteryEcoPaused = false,
                    frameId = frameCounter
                )
            }
        }
    }

    /**
     * Pauses Visualizer capture (`enabled = false`) immediately on Lifecycle.Event.ON_STOP
     * or Smart Battery Saver (<20%) to save CPU and battery while keeping safe anti-crash error handling.
     */
    private fun pauseVisualizerForBattery() {
        try {
            visualizer?.enabled = false
        } catch (t: Throwable) {
            Log.w(TAG, "Visualizer session died before pause; releasing stale handle", t)
            releaseVisualizerOnly()
        }
        smoothedBars.fill(0f)
        frontBufferA.fill(0f)
        frontBufferB.fill(0f)
        smoothedBassEnergy = 0f
        val resetSnap = limiterEvaluator.reset(
            ceilingDb = currentLimiterThresholdDb,
            peakOutDb = -60f,
            isMomentaryBypassed = currentMomentaryBypassed
        )
        frameCounter++
        _state.value = _state.value.copy(
            bars = SpectrumMeterState.EMPTY_BARS,
            bassEnergy = 0f,
            peakDbfs = -60f,
            rmsDbfs = -60f,
            peakInDb = resetSnap.peakInDb,
            ceilingDb = resetSnap.ceilingDb,
            gainReductionDb = 0f,
            peakHoldGrDb = 0f,
            limiterZone = resetSnap.limiterZone,
            isBypassed = currentMomentaryBypassed || !currentDspEffectiveOn,
            isVisualizerActive = false,
            isBatteryEcoPaused = batteryEcoSuspended,
            frameId = frameCounter
        )
    }

    fun attachToSession(sessionId: Int, forceReconnect: Boolean = false) {
        synchronized(lock) {
            attachedSessionId = sessionId
            if (!uiActive || batteryEcoSuspended) {
                if (batteryEcoSuspended) {
                    pauseVisualizerForBattery()
                } else {
                    frameCounter++
                    _state.value = _state.value.copy(
                        hasAudioPermission = hasRecordAudioPermission(),
                        attachedSessionId = sessionId,
                        isVisualizerActive = false,
                        isBatteryEcoPaused = false,
                        frameId = frameCounter
                    )
                }
                return
            }
            attachInternal(sessionId, forceReconnect)
        }
    }

    fun onPermissionChanged(currentSessionId: Int) {
        synchronized(lock) {
            val granted = hasRecordAudioPermission()
            frameCounter++
            _state.value = _state.value.copy(
                hasAudioPermission = granted,
                isBatteryEcoPaused = batteryEcoSuspended,
                frameId = frameCounter
            )
            if (granted && uiActive && !batteryEcoSuspended) {
                attachInternal(currentSessionId, forceReconnect = true)
            } else if (!granted) {
                releaseVisualizerOnly()
            }
        }
    }

    private fun attachInternal(sessionId: Int, forceReconnect: Boolean) {
        if (batteryEcoSuspended) {
            pauseVisualizerForBattery()
            return
        }
        val granted = hasRecordAudioPermission()
        if (!granted) {
            releaseVisualizerOnly()
            frameCounter++
            _state.value = SpectrumMeterState(
                hasAudioPermission = false,
                attachedSessionId = sessionId,
                ceilingDb = currentLimiterThresholdDb,
                isBypassed = currentMomentaryBypassed || !currentDspEffectiveOn,
                isVisualizerActive = false,
                isBatteryEcoPaused = false,
                frameId = frameCounter
            )
            return
        }

        if (sessionId < 0) {
            releaseVisualizerOnly()
            frameCounter++
            _state.value = SpectrumMeterState(
                hasAudioPermission = true,
                attachedSessionId = -1,
                ceilingDb = currentLimiterThresholdDb,
                isBypassed = currentMomentaryBypassed || !currentDspEffectiveOn,
                isVisualizerActive = false,
                isBatteryEcoPaused = false,
                frameId = frameCounter
            )
            return
        }

        if (!forceReconnect && visualizer != null && attachedSessionId == sessionId) {
            try {
                if (visualizer?.enabled == false) {
                    visualizer?.enabled = true
                }
                frameCounter++
                _state.value = _state.value.copy(
                    hasAudioPermission = true,
                    attachedSessionId = sessionId,
                    isVisualizerActive = true,
                    frameId = frameCounter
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
            // SCALING_MODE_AS_PLAYED avoids artificial 0 dBFS auto-normalization of quiet frames
            vis.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
            try {
                vis.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            } catch (_: Throwable) {
                // Some devices ignore PEAK_RMS mode; FFT fallback handles peaks cleanly
            }

            // Capture at half the hardware max rate (Visualizer.getMaxCaptureRate() / 2)
            // for smooth, low-CPU visual rendering without starving audio/UI threads.
            val captureRate = (Visualizer.getMaxCaptureRate() / 2).coerceAtLeast(1_000)

            vis.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) {
                        // Waveform disabled; FFT callback computes bars + RMS/Peak
                    }

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) {
                        if (!uiActive || batteryEcoSuspended || fft == null || fft.size < 4) return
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
            frameCounter++
            _state.value = _state.value.copy(
                hasAudioPermission = true,
                attachedSessionId = sessionId,
                ceilingDb = currentLimiterThresholdDb,
                isBypassed = currentMomentaryBypassed || !currentDspEffectiveOn,
                isVisualizerActive = true,
                frameId = frameCounter
            )
            Log.d(TAG, "Visualizer attached to session=$sessionId (captureSize=$targetCaptureSize, rate=$captureRate mHz)")
        } catch (t: Throwable) {
            Log.w(TAG, "Visualizer unavailable on session $sessionId: ${t.message}")
            releaseVisualizerOnly()
            frameCounter++
            _state.value = SpectrumMeterState(
                hasAudioPermission = true,
                attachedSessionId = sessionId,
                ceilingDb = currentLimiterThresholdDb,
                isBypassed = currentMomentaryBypassed || !currentDspEffectiveOn,
                isVisualizerActive = false,
                frameId = frameCounter
            )
        }
    }

    private fun ensureLogBinTable(fftSize: Int, samplingRateMilliHz: Int) {
        if (cachedBinFftSize == fftSize && cachedBinSampleRateMilliHz == samplingRateMilliHz) return
        cachedBinFftSize = fftSize
        cachedBinSampleRateMilliHz = samplingRateMilliHz

        val sampleRateHz = (samplingRateMilliHz / 1000f).coerceAtLeast(44100f)
        val nBins = (fftSize / 2).coerceAtLeast(3)
        val nyquistHz = sampleRateHz / 2f
        val minFreq = 30.0
        val maxFreq = 16000.0.coerceAtMost(nyquistHz.toDouble())
        val logMin = ln(minFreq)
        val logSpan = ln(maxFreq) - logMin

        for (barIdx in 0 until SPECTRUM_BAR_COUNT) {
            val f0 = exp(logMin + logSpan * (barIdx.toDouble() / SPECTRUM_BAR_COUNT)).toFloat()
            val f1 = exp(logMin + logSpan * ((barIdx + 1).toDouble() / SPECTRUM_BAR_COUNT)).toFloat()
            val centerFreq = sqrt(f0 * f1)
            val start = ((f0 / nyquistHz) * nBins).toInt().coerceIn(1, nBins - 1)
            val end = ((f1 / nyquistHz) * nBins).toInt().coerceIn(start, nBins - 1)
            binStarts[barIdx] = start
            binEnds[barIdx] = end
            barIsLowMbcBand[barIdx] = centerFreq <= 125f

            // Map each logarithmic RTA bar to its closest 10-band EQ frequency (31 Hz .. 16 kHz)
            var nearestIdx = 0
            var minLogDist = Float.MAX_VALUE
            val logCenter = ln(centerFreq.toDouble()).toFloat()
            for (bandIdx in EQ_FREQUENCIES_HZ.indices) {
                val dist = abs(logCenter - ln(EQ_FREQUENCIES_HZ[bandIdx].toDouble()).toFloat())
                if (dist < minLogDist) {
                    minLogDist = dist
                    nearestIdx = bandIdx
                }
            }
            barToEqBandIndex[barIdx] = nearestIdx
        }
    }

    private fun processFftFrame(vis: Visualizer?, fft: ByteArray, samplingRateMilliHz: Int) {
        val nBins = fft.size / 2
        if (nBins <= 2) return
        ensureLogBinTable(fft.size, samplingRateMilliHz)

        var peakLinear = 0f
        var bassAccum = 0f
        var weightedEqGainAccum = 0f
        var lowMbcEnergyAccum = 0f
        var totalEnergyAccum = 0f

        for (barIdx in 0 until SPECTRUM_BAR_COUNT) {
            val binStart = binStarts[barIdx]
            val binEnd = binEnds[barIdx]

            var maxMagSq = 0f
            for (b in binStart..binEnd) {
                val idx = b shl 1
                val re = fft[idx].toFloat()
                val im = if (idx + 1 < fft.size) fft[idx + 1].toFloat() else 0f
                val magSq = re * re + im * im
                if (magSq > maxMagSq) maxMagSq = magSq
            }
            val maxMag = sqrt(maxMagSq) / 128f
            if (maxMag > peakLinear) peakLinear = maxMag

            val eqBandIdx = barToEqBandIndex[barIdx]
            val bandGainDb = currentAppliedBandsDb[eqBandIdx]
            val energyWeight = maxMagSq / (128f * 128f)
            weightedEqGainAccum += energyWeight * bandGainDb
            if (barIsLowMbcBand[barIdx]) {
                lowMbcEnergyAccum += energyWeight
            }
            totalEnergyAccum += energyWeight

            // Perceptually scaled [0..1] bar height (-50 dB floor with AS_PLAYED scaling)
            val db = if (maxMag > 0.0005f) 20f * log10(maxMag) else -60f
            val targetNorm = ((db + 50f) / 50f).coerceIn(0f, 1f)

            val prev = smoothedBars[barIdx]
            val smoothed = if (targetNorm > prev) {
                prev + (targetNorm - prev) * 0.60f
            } else {
                prev + (targetNorm - prev) * 0.24f
            }
            smoothedBars[barIdx] = smoothed

            if (barIdx <= 5) {
                bassAccum += smoothed
            }
        }

        val rawBass = (bassAccum / 6f).coerceIn(0f, 1f)
        smoothedBassEnergy = smoothedBassEnergy * 0.60f + rawBass * 0.40f

        // Real un-normalized output peak/RMS from Android Visualizer Peak/RMS measurement when available
        var peakDbfs = if (peakLinear > 0.0005f) (20f * log10(peakLinear)).coerceIn(-60f, 0f) else -60f
        var rmsDbfs = (peakDbfs - 4.5f).coerceIn(-60f, 0f)
        try {
            if (vis != null && vis.getMeasurementPeakRms(measurement) == Visualizer.SUCCESS) {
                if (measurement.mPeak > -9600) {
                    peakDbfs = (measurement.mPeak / 100f).coerceIn(-60f, 0f)
                }
                if (measurement.mRms > -9600) {
                    rmsDbfs = (measurement.mRms / 100f).coerceIn(-60f, 0f)
                }
            }
        } catch (_: Exception) {
            // Keep AS_PLAYED FFT-derived peak estimate
        }

        // Energy-weighted net stage drive (PreEq weighted by active spectral energy + MBC <120 Hz + negative inputGain)
        val weightedEqGainDb = if (totalEnergyAccum > 1e-6f) weightedEqGainAccum / totalEnergyAccum else 0f
        val lowEnergyShare = if (totalEnergyAccum > 1e-6f) (lowMbcEnergyAccum / totalEnergyAccum).coerceIn(0f, 1f) else 0f
        val weightedNetStageGainDb = (
            weightedEqGainDb +
                (currentMbcLowPostGainDb * lowEnergyShare) +
                currentInputGainDb
            ).coerceAtLeast(0f)

        val nowMs = SystemClock.elapsedRealtime()
        val meterSnap: LimiterMeterSnapshot
        val targetFront: FloatArray
        val nextFrameId: Long

        synchronized(lock) {
            meterSnap = limiterEvaluator.evaluateFrame(
                peakOutDbfs = peakDbfs,
                weightedNetStageGainDb = weightedNetStageGainDb,
                ceilingDb = currentLimiterThresholdDb,
                limiterRatio = currentLimiterRatio,
                limiterEnabled = currentLimiterEnabled,
                dspEffectiveOn = currentDspEffectiveOn,
                isMomentaryBypassed = currentMomentaryBypassed,
                nowMs = nowMs
            )

            // Flip between pre-allocated double buffers (zero heap array allocation)
            targetFront = if (useBufferA) frontBufferA else frontBufferB
            useBufferA = !useBufferA
            System.arraycopy(smoothedBars, 0, targetFront, 0, SPECTRUM_BAR_COUNT)
            frameCounter++
            nextFrameId = frameCounter
        }

        _state.value = SpectrumMeterState(
            bars = targetFront,
            bassEnergy = smoothedBassEnergy,
            peakDbfs = peakDbfs,
            rmsDbfs = rmsDbfs,
            peakInDb = meterSnap.peakInDb,
            ceilingDb = meterSnap.ceilingDb,
            gainReductionDb = meterSnap.gainReductionDb,
            peakHoldGrDb = meterSnap.peakHoldGrDb,
            limiterZone = meterSnap.limiterZone,
            isBypassed = meterSnap.isBypassed,
            isVisualizerActive = true,
            hasAudioPermission = true,
            attachedSessionId = attachedSessionId,
            frameId = nextFrameId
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
        frontBufferA.fill(0f)
        frontBufferB.fill(0f)
        smoothedBassEnergy = 0f
        limiterEvaluator.reset(
            ceilingDb = currentLimiterThresholdDb,
            peakOutDb = -60f,
            isMomentaryBypassed = currentMomentaryBypassed
        )
    }

    fun release() {
        synchronized(lock) {
            uiActive = false
            releaseVisualizerOnly()
        }
    }
}
