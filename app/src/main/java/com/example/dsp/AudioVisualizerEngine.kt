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
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sqrt

private const val TAG = "AudioVisualizerEngine"
const val SPECTRUM_BAR_COUNT = 24

enum class LimiterLedZone {
    IDLE,
    SAFE,
    LIMITING,
    CLIP_WARNING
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
    val gainReductionDb: Float = 0f,
    val peakHoldGrDb: Float = 0f,
    val limiterZone: LimiterLedZone = LimiterLedZone.IDLE,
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
            limiterZone == other.limiterZone
    }

    override fun hashCode(): Int {
        var result = frameId.hashCode()
        result = 31 * result + isVisualizerActive.hashCode()
        result = 31 * result + isBatteryEcoPaused.hashCode()
        result = 31 * result + hasAudioPermission.hashCode()
        result = 31 * result + attachedSessionId
        result = 31 * result + limiterZone.hashCode()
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

    @Volatile
    private var currentMaxBoostDb: Float = 0f
    @Volatile
    private var currentInputGainDb: Float = 0f
    @Volatile
    private var currentLimiterEnabled: Boolean = true
    @Volatile
    private var currentDspEffectiveOn: Boolean = true

    // Double-buffered reusable bar arrays so neither FFT callback nor Compose onDraw allocates FloatArrays
    private val smoothedBars = FloatArray(SPECTRUM_BAR_COUNT)
    private val frontBufferA = FloatArray(SPECTRUM_BAR_COUNT)
    private val frontBufferB = FloatArray(SPECTRUM_BAR_COUNT)
    private var useBufferA = true

    // Precomputed logarithmic FFT bin ranges (recalculated only if FFT size or sample rate changes)
    private val binStarts = IntArray(SPECTRUM_BAR_COUNT)
    private val binEnds = IntArray(SPECTRUM_BAR_COUNT)
    private var cachedBinFftSize = -1
    private var cachedBinSampleRateMilliHz = -1

    private var smoothedBassEnergy = 0f
    private var smoothedGrDb = 0f
    private var peakHoldGrDb = 0f
    private var peakHoldTicks = 0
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
        dspEffectiveOn: Boolean
    ) {
        var maxBoost = 0f
        for (i in appliedBandsDb.indices) {
            val v = appliedBandsDb[i]
            if (v > maxBoost) maxBoost = v
        }
        currentMaxBoostDb = maxBoost
        currentInputGainDb = inputGainDb
        currentLimiterEnabled = limiterEnabled
        currentDspEffectiveOn = dspEffectiveOn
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
        smoothedGrDb = 0f
        peakHoldGrDb = 0f
        frameCounter++
        _state.value = _state.value.copy(
            bars = SpectrumMeterState.EMPTY_BARS,
            bassEnergy = 0f,
            gainReductionDb = 0f,
            peakHoldGrDb = 0f,
            limiterZone = LimiterLedZone.IDLE,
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
            vis.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            try {
                vis.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            } catch (_: Throwable) {
                // Some devices ignore PEAK_RMS mode; FFT fallback handles peaks automatically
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
            val start = ((f0 / nyquistHz) * nBins).toInt().coerceIn(1, nBins - 1)
            val end = ((f1 / nyquistHz) * nBins).toInt().coerceIn(start, nBins - 1)
            binStarts[barIdx] = start
            binEnds[barIdx] = end
        }
    }

    private fun processFftFrame(vis: Visualizer?, fft: ByteArray, samplingRateMilliHz: Int) {
        val nBins = fft.size / 2
        if (nBins <= 2) return
        ensureLogBinTable(fft.size, samplingRateMilliHz)

        var peakLinear = 0f
        var bassAccum = 0f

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

            // Perceptually scaled [0..1] bar height (-44 dB floor) with in-memory exponential smoothing
            val db = if (maxMag > 0.0005f) 20f * log10(maxMag) else -60f
            val targetNorm = ((db + 44f) / 44f).coerceIn(0f, 1f)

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
            // Keep FFT-derived peak estimate
        }

        val netDriveDb = if (currentDspEffectiveOn) {
            (currentMaxBoostDb + currentInputGainDb).coerceAtLeast(0f)
        } else {
            0f
        }
        val estimatedPreLimiterPeakDbfs = peakDbfs + netDriveDb
        val overshootDb = (estimatedPreLimiterPeakDbfs + 1.0f).coerceAtLeast(0f)
        val instantGrDb = if (currentLimiterEnabled && currentDspEffectiveOn && overshootDb > 0f) {
            (overshootDb * 0.9f).coerceIn(0f, 12f)
        } else if (!currentLimiterEnabled && estimatedPreLimiterPeakDbfs > 0f) {
            estimatedPreLimiterPeakDbfs.coerceIn(0f, 12f)
        } else {
            0f
        }

        smoothedGrDb = if (instantGrDb > smoothedGrDb) {
            smoothedGrDb + (instantGrDb - smoothedGrDb) * 0.70f
        } else {
            val decayed = smoothedGrDb * 0.80f
            if (decayed < 0.05f) 0f else decayed
        }

        if (smoothedGrDb >= peakHoldGrDb) {
            peakHoldGrDb = smoothedGrDb
            peakHoldTicks = 12
        } else if (peakHoldTicks > 0) {
            peakHoldTicks--
        } else {
            val decayed = peakHoldGrDb * 0.88f
            peakHoldGrDb = if (decayed < 0.05f) 0f else decayed
        }

        val zone = when {
            peakDbfs <= -54f -> LimiterLedZone.IDLE
            smoothedGrDb >= 3.2f || (!currentLimiterEnabled && estimatedPreLimiterPeakDbfs >= -0.3f) ->
                LimiterLedZone.CLIP_WARNING
            smoothedGrDb >= 0.45f -> LimiterLedZone.LIMITING
            else -> LimiterLedZone.SAFE
        }

        // Flip between pre-allocated double buffers (zero heap array allocation)
        val targetFront = if (useBufferA) frontBufferA else frontBufferB
        useBufferA = !useBufferA
        System.arraycopy(smoothedBars, 0, targetFront, 0, SPECTRUM_BAR_COUNT)
        frameCounter++

        _state.value = SpectrumMeterState(
            bars = targetFront,
            bassEnergy = smoothedBassEnergy,
            peakDbfs = peakDbfs,
            rmsDbfs = rmsDbfs,
            gainReductionDb = smoothedGrDb,
            peakHoldGrDb = peakHoldGrDb,
            limiterZone = zone,
            isVisualizerActive = true,
            hasAudioPermission = true,
            attachedSessionId = attachedSessionId,
            frameId = frameCounter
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
