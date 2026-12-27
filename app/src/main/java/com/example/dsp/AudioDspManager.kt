package com.example.dsp

import android.media.audiofx.DynamicsProcessing
import android.util.Log
import com.example.data.local.HardwareProfileEntity
import com.example.data.model.EQ_FREQUENCIES_HZ
import com.example.data.model.HardwareProfileIds
import com.example.data.model.parseBandsCsv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max

private const val TAG = "AudioDspManager"

data class FactoryHardwareProfile(
    val id: String,
    val name: String,
    val subtitle: String,
    val matchKeywordsCsv: String,
    val bandsDb: FloatArray,
    val inputGainDb: Float,
    val mbcLowFreqActive: Boolean,
    val mbcThresholdDb: Float,
    val mbcRatio: Float,
    val highPassCut31Hz: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FactoryHardwareProfile) return false
        return id == other.id &&
            name == other.name &&
            bandsDb.contentEquals(other.bandsDb) &&
            inputGainDb == other.inputGainDb
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + bandsDb.contentHashCode()
        result = 31 * result + inputGainDb.hashCode()
        return result
    }
}

data class DspTargetProfile(
    val userBandsDb: List<Float>,
    val hardwareProfile: HardwareProfileEntity?,
    val extraBassDb: Float,
    val preAmpOffsetDb: Float,
    val mbcEnabled: Boolean,
    val limiterEnabled: Boolean,
    val subsonicFilter25HzEnabled: Boolean = true,
    val smartStereoEnabled: Boolean = true,
    val stereoWidthAmount: Float = 0.5f, // 0.0f..1.0f continuous 3D soundstage width (2kHz-8kHz)
    val isHeadphoneProfile: Boolean = true,
    val appGainOffsetDb: Float = 0f,
    val loudnessBoost31HzDb: Float = 0f,
    val loudnessBoost62HzDb: Float = 0f,
    val volumePercent: Int = 50,
    val balanceDb: Float = 0f, // -3.0 dB (Left) .. +3.0 dB (Right) in 0.2 dB steps
    val preGainTrimDb: Float = 0f, // Configurable negative headroom trim (-6.0 dB .. 0.0 dB) before limiter
    val autoHeadroomTrimEnabled: Boolean = true
)

data class DspTelemetry(
    val isEnabled: Boolean = true,
    val isMomentaryBypassed: Boolean = false,
    val isAttachedToHardware: Boolean = false,
    val activeSessionId: Int = -1,
    val isGlobalSession: Boolean = false,
    val appliedBandsDb: List<Float> = List(10) { 0f },
    val inputGainDb: Float = 0f,
    val preGainTrimDb: Float = 0f,
    val autoHeadroomTrimEnabled: Boolean = true,
    val balanceDb: Float = 0f,
    val activeAppGainOffsetDb: Float = 0f,
    val smartStereoActive: Boolean = false,
    val stereoWidthPercent: Int = 50,
    val isHeadphoneOutput: Boolean = true,
    val mbcLowBandActive: Boolean = true,
    val mbcLowThresholdDb: Float = -16.0f,
    val mbcLowRatio: Float = 3.2f,
    val mbcLowPostGainDb: Float = 0f,
    val subsonicFilter25HzActive: Boolean = true,
    val highPassSubsonicActive: Boolean = false,
    val limiterThresholdDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB,
    val limiterCeilingDb: Float = AudioDspManager.LIMITER_THRESHOLD_DB,
    val limiterRatio: Float = AudioDspManager.LIMITER_RATIO,
    val loudnessBoostDb: Float = 0f,
    val volumePercent: Int = 50,
    val reconnectionsCount: Int = 0,
    val isTransitioning: Boolean = false,
    val statusMessage: String = "Listo para sesión de audio"
)

class AudioDspManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var transitionJob: Job? = null

    private var currentBands = FloatArray(10) { 0f }
    private var currentInputGainDb = 0f
    private var currentBalanceDb = 0f
    private var currentMbcPostGainDb = 0f

    // Pre-allocated reusable EqBand handles for zero-glitch live slider updates
    // Band 0 = dedicated <25 Hz infrasonic high-pass cut; Bands 1..10 = 10-band graphic EQ (31 Hz..16 kHz)
    private val reusableSubsonic25HzBand = DynamicsProcessing.EqBand(true, SUBSONIC_CUTOFF_HZ, SUBSONIC_CUT_GAIN_DB)
    private val reusablePreEqBands = Array(10) { idx ->
        DynamicsProcessing.EqBand(true, EQ_FREQUENCIES_HZ[idx], 0f)
    }
    private val reusablePostEqBands = Array(4) { idx ->
        val cutoff = when (idx) {
            0 -> 120f
            1 -> 2000f
            2 -> 4000f
            else -> 8000f
        }
        DynamicsProcessing.EqBand(true, cutoff, 0f)
    }
    private val scratchCombinedBands = FloatArray(10)

    private var lastTarget: DspTargetProfile? = null
    private var currentSessionId: Int = -1
    private var isEnabledFlag: Boolean = true
    private var isMomentaryBypassFlag: Boolean = false

    private val _telemetry = MutableStateFlow(DspTelemetry())
    val telemetry: StateFlow<DspTelemetry> = _telemetry.asStateFlow()

    /**
     * Verifies DynamicsProcessing is still healthy after Spotify/YouTube playback changes
     * (e.g. ads or next video) and seamlessly re-binds if invalidated or detached.
     */
    fun ensureHealthyAttachment(sessionId: Int, isGlobal: Boolean) {
        val needsRebind = synchronized(lock) {
            if (sessionId < 0) return
            val dp = dynamicsProcessing
            if (dp == null || currentSessionId != sessionId) {
                true
            } else {
                try {
                    val active = dp.enabled
                    val desired = isEnabledFlag && !isMomentaryBypassFlag
                    if (active != desired) {
                        dp.enabled = desired
                    }
                    false
                } catch (t: Throwable) {
                    Log.w(TAG, "Detected stale DynamicsProcessing handle on session $sessionId; reconnecting", t)
                    true
                }
            }
        }
        if (needsRebind) {
            attachToSession(sessionId = sessionId, isGlobal = isGlobal, forceReconnect = true)
        } else {
            lastTarget?.let { target ->
                applyProfile(target, smoothTransition = false)
            }
        }
    }

    /**
     * Attaches multi-channel DynamicsProcessing to a specific app audio session (e.g., Spotify or YouTube)
     * or session 0 when Global Mode fallback is active.
     */
    fun attachToSession(sessionId: Int, isGlobal: Boolean, forceReconnect: Boolean = false) {
        synchronized(lock) {
            if (!forceReconnect && currentSessionId == sessionId && dynamicsProcessing != null) {
                return
            }
            releaseInternal()
            currentSessionId = sessionId

            if (sessionId < 0) {
                _telemetry.value = _telemetry.value.copy(
                    isAttachedToHardware = false,
                    activeSessionId = -1,
                    isGlobalSession = false,
                    statusMessage = "Esperando sesión de Spotify o YouTube"
                )
                return
            }

            try {
                val config = buildDefaultConfig()
                val dp = DynamicsProcessing(0, sessionId, config)
                dp.enabled = isEnabledFlag && !isMomentaryBypassFlag
                dynamicsProcessing = dp

                val nextReconnects = if (forceReconnect) _telemetry.value.reconnectionsCount + 1 else _telemetry.value.reconnectionsCount
                _telemetry.value = _telemetry.value.copy(
                    isAttachedToHardware = true,
                    activeSessionId = sessionId,
                    isGlobalSession = isGlobal,
                    reconnectionsCount = nextReconnects,
                    statusMessage = if (isGlobal) {
                        "Vinculado en Modo Global (Sesión 0)"
                    } else {
                        "Vinculado a sesión dedicada #$sessionId"
                    }
                )
                Log.d(TAG, "DynamicsProcessing (2-ch multi-channel) attached to sessionId=$sessionId (global=$isGlobal, reconnect=$forceReconnect)")
            } catch (t: Throwable) {
                Log.w(TAG, "DynamicsProcessing unavailable on session $sessionId: ${t.message}")
                releaseInternal()
                _telemetry.value = _telemetry.value.copy(
                    isAttachedToHardware = false,
                    activeSessionId = sessionId,
                    isGlobalSession = isGlobal,
                    statusMessage = if (isGlobal) {
                        "Perfil listo · Modo Global (emulador/hardware limitado)"
                    } else {
                        "Sesión #$sessionId detectada (DSP hardware restringido)"
                    }
                )
            }
        }

        lastTarget?.let { target ->
            applyProfile(target, smoothTransition = false)
        }
    }

    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            isEnabledFlag = enabled
            val effectiveEnabled = isEnabledFlag && !isMomentaryBypassFlag
            try {
                dynamicsProcessing?.enabled = effectiveEnabled
            } catch (t: Throwable) {
                Log.w(TAG, "Error toggling DynamicsProcessing enabled=$effectiveEnabled; detaching stale handle", t)
                releaseInternal()
                _telemetry.value = _telemetry.value.copy(isAttachedToHardware = false)
            }
            _telemetry.value = _telemetry.value.copy(isEnabled = enabled)
        }
    }

    /**
     * Momentary A/B Bypass: while held down, temporarily disables DynamicsProcessing
     * so the user hears the untouched original audio, restoring EQ immediately on release.
     */
    fun setMomentaryBypass(bypassed: Boolean) {
        synchronized(lock) {
            if (isMomentaryBypassFlag == bypassed) return
            isMomentaryBypassFlag = bypassed
            val effectiveEnabled = isEnabledFlag && !isMomentaryBypassFlag
            try {
                dynamicsProcessing?.enabled = effectiveEnabled
            } catch (t: Throwable) {
                Log.w(TAG, "Error applying momentary A/B bypass=$bypassed; detaching stale handle", t)
                releaseInternal()
                _telemetry.value = _telemetry.value.copy(isAttachedToHardware = false)
            }
            _telemetry.value = _telemetry.value.copy(isMomentaryBypassed = bypassed)
        }
    }

    /**
     * Zero-glitch fast path for interactive EQ faders, Sub-Bass / Punch knobs, and Extra Bass drags.
     * Directly updates only the modified PreEq bands and master input gain on the active
     * [DynamicsProcessing] instance via [DynamicsProcessing.setPreEqBandAllChannelsTo] and
     * [DynamicsProcessing.setInputGainAllChannelsTo], avoiding stage rebuilds or audio dropouts.
     */
    fun updateLiveBandsFast(target: DspTargetProfile, changedIndices: IntArray) {
        lastTarget = target
        transitionJob?.cancel()

        val hwBands = target.hardwareProfile?.baseBandsCsv?.parseBandsCsv()
        var peakBoost = 0f
        for (idx in 0 until 10) {
            val extraBassContribution = when (idx) {
                0 -> if (target.hardwareProfile?.highPassCut31Hz == true) 0f else target.extraBassDb * 0.90f
                1 -> target.extraBassDb * 0.75f
                2 -> target.extraBassDb * 0.35f
                else -> 0f
            }
            val loudnessContribution = when (idx) {
                0 -> if (target.hardwareProfile?.highPassCut31Hz == true && target.loudnessBoost31HzDb > 0f) {
                    0f
                } else {
                    target.loudnessBoost31HzDb
                }
                1 -> target.loudnessBoost62HzDb
                else -> 0f
            }
            val hwGain = if (hwBands != null && idx < hwBands.size) hwBands[idx] else 0f
            val userGain = if (idx < target.userBandsDb.size) target.userBandsDb[idx] else 0f
            val rawBeforeLoudness = hwGain + userGain + extraBassContribution
            var raw = applyLoudnessToBand(rawBeforeLoudness, loudnessContribution)
            if (idx == 0 && target.hardwareProfile?.highPassCut31Hz == true) {
                raw = raw.coerceAtMost(-3.5f)
            }
            val clamped = raw.coerceIn(-12f, 12f)
            scratchCombinedBands[idx] = clamped
            if (clamped > peakBoost) peakBoost = clamped
        }

        // Proportional dynamic Pre-Amp + MBC <120 Hz headroom auto-trim + profile preAmpOffsetDb + user preGainTrimDb
        val mbcActive = target.mbcEnabled && (target.hardwareProfile?.mbcLowFreqActive ?: true)
        val targetMbcPostGain = computeMbcLowPostGainDb(mbcActive, target.extraBassDb)
        val clampedPreGainTrim = snapPreGainTrimDb(target.preGainTrimDb)
        val targetInputGain = computeEffectiveInputGainDb(
            maxPositiveGainDb = peakBoost,
            mbcLowPostGainDb = targetMbcPostGain,
            preAmpOffsetDb = target.preAmpOffsetDb,
            preGainTrimDb = clampedPreGainTrim,
            appGainOffsetDb = target.appGainOffsetDb,
            autoHeadroomTrimEnabled = target.autoHeadroomTrimEnabled
        )

        val snappedBalance = snapBalanceDb(target.balanceDb)
        val (leftInputGain, rightInputGain) = computeChannelInputGains(targetInputGain, snappedBalance)

        synchronized(lock) {
            System.arraycopy(scratchCombinedBands, 0, currentBands, 0, 10)
            currentInputGainDb = targetInputGain
            currentBalanceDb = snappedBalance
            currentMbcPostGainDb = targetMbcPostGain

            val dp = dynamicsProcessing
            if (dp != null) {
                try {
                    dp.setInputGainbyChannel(0, leftInputGain)
                    dp.setInputGainbyChannel(1, rightInputGain)
                    reusableSubsonic25HzBand.gain = if (target.subsonicFilter25HzEnabled) SUBSONIC_CUT_GAIN_DB else 0f
                    dp.setPreEqBandAllChannelsTo(0, reusableSubsonic25HzBand)
                    for (bandIdx in changedIndices) {
                        if (bandIdx in 0..9) {
                            val band = reusablePreEqBands[bandIdx]
                            band.gain = currentBands[bandIdx]
                            // Offset +1 because PreEq Band 0 is reserved for the <25 Hz infrasonic high-pass cut
                            dp.setPreEqBandAllChannelsTo(bandIdx + 1, band)
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "DynamicsProcessing invalidated during fast live update; detaching: ${t.message}")
                    releaseInternal()
                    _telemetry.value = _telemetry.value.copy(
                        isAttachedToHardware = false,
                        statusMessage = "Sesión de audio reiniciada · esperando reconexión"
                    )
                }
            }
        }

        val effectiveLoudnessDisplay = if (target.hardwareProfile?.highPassCut31Hz == true && target.loudnessBoost31HzDb > 0f) {
            target.loudnessBoost62HzDb
        } else {
            target.loudnessBoost31HzDb
        }

        _telemetry.value = _telemetry.value.copy(
            isEnabled = isEnabledFlag,
            isMomentaryBypassed = isMomentaryBypassFlag,
            appliedBandsDb = currentBands.toList(),
            inputGainDb = targetInputGain,
            preGainTrimDb = clampedPreGainTrim,
            autoHeadroomTrimEnabled = target.autoHeadroomTrimEnabled,
            balanceDb = snappedBalance,
            activeAppGainOffsetDb = target.appGainOffsetDb,
            mbcLowBandActive = mbcActive,
            mbcLowPostGainDb = targetMbcPostGain,
            subsonicFilter25HzActive = target.subsonicFilter25HzEnabled,
            limiterThresholdDb = LIMITER_THRESHOLD_DB,
            limiterCeilingDb = LIMITER_THRESHOLD_DB,
            limiterRatio = LIMITER_RATIO,
            loudnessBoostDb = effectiveLoudnessDisplay,
            volumePercent = target.volumePercent,
            isTransitioning = false
        )
    }

    /**
     * Zero-glitch fast path for configurable negative headroom trim ([preGainTrimDb], -6.0..0.0 dB)
     * before PreEq -> MBC -> Limiter so strong bass boosts never pin the limiter in red.
     */
    fun updatePreGainTrimFast(preGainTrimDb: Float, autoHeadroomTrimEnabled: Boolean = lastTarget?.autoHeadroomTrimEnabled ?: true) {
        val clampedTrim = snapPreGainTrimDb(preGainTrimDb)
        val updatedTarget = lastTarget?.copy(
            preGainTrimDb = clampedTrim,
            autoHeadroomTrimEnabled = autoHeadroomTrimEnabled
        )
        if (updatedTarget != null) {
            updateLiveBandsFast(updatedTarget, intArrayOf())
        } else {
            _telemetry.value = _telemetry.value.copy(
                preGainTrimDb = clampedTrim,
                autoHeadroomTrimEnabled = autoHeadroomTrimEnabled
            )
        }
    }

    /**
     * Zero-glitch fast path for fine Left/Right stereo balance (-3.0 dB .. +3.0 dB in 0.2 dB steps).
     * Applies independent attenuation via [DynamicsProcessing.setInputGainbyChannel] on channel 0 (L)
     * and channel 1 (R) so Auto-Headroom is never exceeded on either channel.
     */
    fun updateBalanceFast(balanceDb: Float) {
        val snapped = snapBalanceDb(balanceDb)
        lastTarget = lastTarget?.copy(balanceDb = snapped)
        synchronized(lock) {
            currentBalanceDb = snapped
            val dp = dynamicsProcessing
            if (dp != null) {
                try {
                    val (leftGain, rightGain) = computeChannelInputGains(currentInputGainDb, snapped)
                    dp.setInputGainbyChannel(0, leftGain)
                    dp.setInputGainbyChannel(1, rightGain)
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed fast L/R balance update: ${t.message}")
                }
            }
        }
        _telemetry.value = _telemetry.value.copy(balanceDb = snapped)
    }

    /**
     * Zero-glitch toggle for the <25 Hz intelligent subsonic high-pass cut band (PreEq Band 0).
     */
    fun updateSubsonicFilter25HzFast(enabled: Boolean) {
        lastTarget = lastTarget?.copy(subsonicFilter25HzEnabled = enabled)
        synchronized(lock) {
            val dp = dynamicsProcessing
            if (dp != null) {
                try {
                    reusableSubsonic25HzBand.gain = if (enabled) SUBSONIC_CUT_GAIN_DB else 0f
                    dp.setPreEqBandAllChannelsTo(0, reusableSubsonic25HzBand)
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed fast <25 Hz subsonic filter update: ${t.message}")
                }
            }
        }
        _telemetry.value = _telemetry.value.copy(subsonicFilter25HzActive = enabled)
    }

    /**
     * Zero-glitch fast path for continuous "🎧 Amplitud Estéreo (3D Soundstage)" slider drags.
     * Directly updates ONLY the multi-channel PostEq stage (2 kHz - 8 kHz) while keeping
     * sub-bass (<120 Hz) strictly centered at 0.0 dB on both channels.
     */
    fun updateStereoWidthFast(
        widthAmount: Float,
        smartStereoEnabled: Boolean,
        isHeadphoneProfile: Boolean
    ) {
        val clamped = widthAmount.coerceIn(0f, 1f)
        val effectiveActive = smartStereoEnabled && isHeadphoneProfile && clamped > 0.01f
        lastTarget = lastTarget?.copy(
            stereoWidthAmount = clamped,
            smartStereoEnabled = smartStereoEnabled,
            isHeadphoneProfile = isHeadphoneProfile
        )
        synchronized(lock) {
            val dp = dynamicsProcessing
            if (dp != null) {
                try {
                    dp.setPostEqByChannelIndex(
                        0,
                        buildSmartStereoPostEq(channelIndex = 0, active = effectiveActive, widthAmount = clamped)
                    )
                    dp.setPostEqByChannelIndex(
                        1,
                        buildSmartStereoPostEq(channelIndex = 1, active = effectiveActive, widthAmount = clamped)
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed fast Stereo Width update: ${t.message}")
                }
            }
        }
        _telemetry.value = _telemetry.value.copy(
            smartStereoActive = effectiveActive,
            stereoWidthPercent = (clamped * 100f).toInt().coerceIn(0, 100),
            isHeadphoneOutput = isHeadphoneProfile
        )
    }

    /**
     * Direct PostEq band gain update across channels without re-initializing DynamicsProcessing.
     */
    fun updatePostEqBandFast(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0..3) return
        synchronized(lock) {
            val dp = dynamicsProcessing ?: return
            try {
                val band = reusablePostEqBands[bandIndex]
                band.gain = gainDb.coerceIn(-12f, 12f)
                dp.setPostEqBandAllChannelsTo(bandIndex, band)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed fast PostEq update on band $bandIndex: ${t.message}")
            }
        }
    }

    /**
     * Combines hardware base curve + user/AI EQ curve + Extra Bass + dynamic loudness +
     * per-app Spotify/YouTube gain compensation + Smart Stereo multi-channel shaping.
     *
     * When [fadeInFromMuted] is true (e.g., on Bluetooth headphone connection), performs a clean
     * [transitionDurationMs] (300 ms) fade-in ramp from attenuated neutral gain up to the exact
     * Auto-Headroom (`-maxPositiveBandGain`) with the anti-clipping Limiter engaged from frame 0.
     */
    fun applyProfile(
        target: DspTargetProfile,
        smoothTransition: Boolean,
        transitionDurationMs: Long = DEFAULT_TRANSITION_MS,
        fadeInFromMuted: Boolean = false
    ) {
        lastTarget = target

        val hwBands = target.hardwareProfile?.baseBandsCsv?.parseBandsCsv() ?: List(10) { 0f }
        val combinedBands = FloatArray(10) { idx ->
            val extraBassContribution = when (idx) {
                0 -> if (target.hardwareProfile?.highPassCut31Hz == true) 0f else target.extraBassDb * 0.90f
                1 -> target.extraBassDb * 0.75f
                2 -> target.extraBassDb * 0.35f
                else -> 0f
            }
            val loudnessContribution = when (idx) {
                0 -> if (target.hardwareProfile?.highPassCut31Hz == true && target.loudnessBoost31HzDb > 0f) {
                    0f
                } else {
                    target.loudnessBoost31HzDb
                }
                1 -> target.loudnessBoost62HzDb
                else -> 0f
            }
            val rawBeforeLoudness = hwBands[idx] +
                target.userBandsDb.getOrElse(idx) { 0f } +
                extraBassContribution
            var raw = applyLoudnessToBand(rawBeforeLoudness, loudnessContribution)
            // Protect Bluetooth speakers below 45 Hz against excursion distortion
            if (idx == 0 && target.hardwareProfile?.highPassCut31Hz == true) {
                raw = raw.coerceAtMost(-3.5f)
            }
            raw.coerceIn(-12f, 12f)
        }

        // Proportional dynamic Pre-Amp + MBC <120 Hz headroom auto-trim + profile preAmpOffsetDb + user preGainTrimDb
        val maxPositiveBandGain = combinedBands.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val mbcActive = target.mbcEnabled && (target.hardwareProfile?.mbcLowFreqActive ?: true)
        val mbcThreshold = target.hardwareProfile?.mbcThresholdDb ?: -16.0f
        val mbcRatio = target.hardwareProfile?.mbcRatio ?: 3.2f
        val targetMbcPostGain = computeMbcLowPostGainDb(mbcActive, target.extraBassDb)
        val clampedPreGainTrim = snapPreGainTrimDb(target.preGainTrimDb)
        val targetInputGain = computeEffectiveInputGainDb(
            maxPositiveGainDb = maxPositiveBandGain,
            mbcLowPostGainDb = targetMbcPostGain,
            preAmpOffsetDb = target.preAmpOffsetDb,
            preGainTrimDb = clampedPreGainTrim,
            appGainOffsetDb = target.appGainOffsetDb,
            autoHeadroomTrimEnabled = target.autoHeadroomTrimEnabled
        )

        val clampedStereoWidth = target.stereoWidthAmount.coerceIn(0f, 1f)
        val smartStereoActive = target.smartStereoEnabled && target.isHeadphoneProfile && clampedStereoWidth > 0.01f

        val effectiveLoudnessDisplay = if (target.hardwareProfile?.highPassCut31Hz == true && target.loudnessBoost31HzDb > 0f) {
            target.loudnessBoost62HzDb
        } else {
            target.loudnessBoost31HzDb
        }

        val targetBalanceDb = snapBalanceDb(target.balanceDb)

        transitionJob?.cancel()

        if (!smoothTransition) {
            currentBands = combinedBands.copyOf()
            currentInputGainDb = targetInputGain
            currentBalanceDb = targetBalanceDb
            currentMbcPostGainDb = targetMbcPostGain
            pushParametersToHardware(
                bands = currentBands,
                inputGainDb = currentInputGainDb,
                balanceDb = currentBalanceDb,
                subsonicFilter25HzEnabled = target.subsonicFilter25HzEnabled,
                mbcEnabled = mbcActive,
                mbcThresholdDb = mbcThreshold,
                mbcRatio = mbcRatio,
                mbcLowPostGainDb = currentMbcPostGainDb,
                limiterEnabled = target.limiterEnabled,
                smartStereoActive = smartStereoActive,
                stereoWidthAmount = clampedStereoWidth
            )
            _telemetry.value = _telemetry.value.copy(
                isEnabled = isEnabledFlag,
                isMomentaryBypassed = isMomentaryBypassFlag,
                appliedBandsDb = currentBands.toList(),
                inputGainDb = currentInputGainDb,
                preGainTrimDb = clampedPreGainTrim,
                autoHeadroomTrimEnabled = target.autoHeadroomTrimEnabled,
                balanceDb = currentBalanceDb,
                activeAppGainOffsetDb = target.appGainOffsetDb,
                smartStereoActive = smartStereoActive,
                stereoWidthPercent = (clampedStereoWidth * 100f).toInt().coerceIn(0, 100),
                isHeadphoneOutput = target.isHeadphoneProfile,
                mbcLowBandActive = mbcActive,
                mbcLowThresholdDb = mbcThreshold,
                mbcLowRatio = mbcRatio,
                mbcLowPostGainDb = currentMbcPostGainDb,
                subsonicFilter25HzActive = target.subsonicFilter25HzEnabled,
                highPassSubsonicActive = target.hardwareProfile?.highPassCut31Hz == true,
                limiterThresholdDb = LIMITER_THRESHOLD_DB,
                limiterCeilingDb = LIMITER_THRESHOLD_DB,
                limiterRatio = LIMITER_RATIO,
                loudnessBoostDb = effectiveLoudnessDisplay,
                volumePercent = target.volumePercent,
                isTransitioning = false
            )
            return
        }

        val startBands = if (fadeInFromMuted) FloatArray(10) { 0f } else currentBands.copyOf()
        val startInputGain = if (fadeInFromMuted) {
            (targetInputGain - 12.0f).coerceAtLeast(-24.0f)
        } else {
            currentInputGainDb
        }
        val startBalance = if (fadeInFromMuted) targetBalanceDb else currentBalanceDb
        val startMbcGain = if (fadeInFromMuted) 0f else currentMbcPostGainDb

        val safeDurationMs = transitionDurationMs.coerceIn(120L, 1_500L)
        val stepDelayMs = if (safeDurationMs <= 400L) 20L else 40L
        val steps = (safeDurationMs / stepDelayMs).toInt().coerceAtLeast(6)

        transitionJob = scope.launch {
            _telemetry.value = _telemetry.value.copy(isTransitioning = true)

            if (fadeInFromMuted) {
                // Engage safe attenuated input gain + limiter immediately before ramping up
                pushParametersToHardware(
                    bands = startBands,
                    inputGainDb = startInputGain,
                    balanceDb = startBalance,
                    subsonicFilter25HzEnabled = target.subsonicFilter25HzEnabled,
                    mbcEnabled = mbcActive,
                    mbcThresholdDb = mbcThreshold,
                    mbcRatio = mbcRatio,
                    mbcLowPostGainDb = startMbcGain,
                    limiterEnabled = target.limiterEnabled,
                    smartStereoActive = smartStereoActive,
                    stereoWidthAmount = clampedStereoWidth
                )
            }

            for (step in 1..steps) {
                if (!isActive) break
                val t = step.toFloat() / steps.toFloat()
                val eased = if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f

                val interpBands = FloatArray(10) { idx ->
                    startBands[idx] + (combinedBands[idx] - startBands[idx]) * eased
                }
                val interpInputGain = startInputGain + (targetInputGain - startInputGain) * eased
                val interpBalance = startBalance + (targetBalanceDb - startBalance) * eased
                val interpMbcGain = startMbcGain + (targetMbcPostGain - startMbcGain) * eased

                currentBands = interpBands
                currentInputGainDb = interpInputGain
                currentBalanceDb = interpBalance
                currentMbcPostGainDb = interpMbcGain

                pushParametersToHardware(
                    bands = interpBands,
                    inputGainDb = interpInputGain,
                    balanceDb = interpBalance,
                    subsonicFilter25HzEnabled = target.subsonicFilter25HzEnabled,
                    mbcEnabled = mbcActive,
                    mbcThresholdDb = mbcThreshold,
                    mbcRatio = mbcRatio,
                    mbcLowPostGainDb = interpMbcGain,
                    limiterEnabled = target.limiterEnabled,
                    smartStereoActive = smartStereoActive,
                    stereoWidthAmount = clampedStereoWidth
                )

                _telemetry.value = _telemetry.value.copy(
                    isEnabled = isEnabledFlag,
                    isMomentaryBypassed = isMomentaryBypassFlag,
                    appliedBandsDb = interpBands.toList(),
                    inputGainDb = interpInputGain,
                    preGainTrimDb = clampedPreGainTrim,
                    autoHeadroomTrimEnabled = target.autoHeadroomTrimEnabled,
                    balanceDb = targetBalanceDb,
                    activeAppGainOffsetDb = target.appGainOffsetDb,
                    smartStereoActive = smartStereoActive,
                    stereoWidthPercent = (clampedStereoWidth * 100f).toInt().coerceIn(0, 100),
                    isHeadphoneOutput = target.isHeadphoneProfile,
                    mbcLowBandActive = mbcActive,
                    mbcLowThresholdDb = mbcThreshold,
                    mbcLowRatio = mbcRatio,
                    mbcLowPostGainDb = interpMbcGain,
                    subsonicFilter25HzActive = target.subsonicFilter25HzEnabled,
                    highPassSubsonicActive = target.hardwareProfile?.highPassCut31Hz == true,
                    limiterThresholdDb = LIMITER_THRESHOLD_DB,
                    limiterCeilingDb = LIMITER_THRESHOLD_DB,
                    limiterRatio = LIMITER_RATIO,
                    loudnessBoostDb = effectiveLoudnessDisplay,
                    volumePercent = target.volumePercent,
                    isTransitioning = step < steps
                )
                delay(stepDelayMs)
            }
        }
    }

    private fun buildDefaultConfig(): DynamicsProcessing.Config {
        val builder = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,    // Independent Left (0) & Right (1) channels
            true, // PreEq in use
            11,   // 11-band PreEq: Band 0 = <25 Hz infrasonic high-pass cut; Bands 1..10 = 31 Hz .. 16 kHz
            true, // MBC in use
            3,    // 3-band MBC (Low <120Hz centered, Mid 120-4000Hz, High >4000Hz)
            true, // PostEq in use for Smart Stereo 2 kHz - 8 kHz headphone spatial aperture
            4,    // 4-band PostEq: 120 Hz (locked 0 dB), 2 kHz, 4 kHz, 8 kHz
            true  // Limiter in use
        )

        val preEq = DynamicsProcessing.Eq(true, true, 11)
        // Band 0: Dedicated <25 Hz infrasonic high-pass cut before Sub-Bass boost
        preEq.setBand(0, DynamicsProcessing.EqBand(true, SUBSONIC_CUTOFF_HZ, SUBSONIC_CUT_GAIN_DB))
        for (i in 0 until 10) {
            val cutoffHz = EQ_FREQUENCIES_HZ[i]
            preEq.setBand(i + 1, DynamicsProcessing.EqBand(true, cutoffHz, 0f))
        }
        builder.setPreEqByChannelIndex(0, preEq)
        builder.setPreEqByChannelIndex(1, preEq)

        val mbc = DynamicsProcessing.Mbc(true, true, 3)
        // Band 0: Centered Sub-bass & Bass (<120 Hz) identical across L/R for maximum punch
        mbc.setBand(
            0,
            DynamicsProcessing.MbcBand(
                true,
                120f,
                8f,
                90f,
                3.2f,
                -16.0f,
                4.0f,
                -90.0f,
                1.0f,
                0.0f,
                1.5f
            )
        )
        // Band 1: Midrange (120 Hz - 4000 Hz)
        mbc.setBand(
            1,
            DynamicsProcessing.MbcBand(
                true, 4000f, 15f, 120f, 1.4f, -12f, 6f, -90f, 1f, 0f, 0f
            )
        )
        // Band 2: Highs (>4000 Hz)
        mbc.setBand(
            2,
            DynamicsProcessing.MbcBand(
                true, 20000f, 10f, 80f, 1.5f, -10f, 6f, -90f, 1f, 0f, 0f
            )
        )
        builder.setMbcByChannelIndex(0, mbc)
        builder.setMbcByChannelIndex(1, mbc)

        val flatPostEq = buildSmartStereoPostEq(channelIndex = 0, active = false, widthAmount = 0f)
        builder.setPostEqByChannelIndex(0, flatPostEq)
        builder.setPostEqByChannelIndex(1, flatPostEq)

        val limiter = DynamicsProcessing.Limiter(
            true,                // inUse
            true,                // enabled
            0,                   // linkGroup 0 links L/R limiter gain reduction to preserve stereo image
            LIMITER_ATTACK_MS,   // attackTime 8.0 ms
            LIMITER_RELEASE_MS,  // releaseTime 35.0 ms
            LIMITER_RATIO,       // ratio 2.0:1
            LIMITER_THRESHOLD_DB,// threshold -1.0 dB
            0.0f                 // postGain dB
        )
        builder.setLimiterByChannelIndex(0, limiter)
        builder.setLimiterByChannelIndex(1, limiter)

        return builder.build()
    }

    /**
     * Multi-channel PostEq stage for Smart Stereo / 3D Soundstage:
     * - Band 0 (<=120 Hz): strictly 0.0 dB on BOTH channels so low-end punch stays rock-solid & centered.
     * - Bands 1..3 (2 kHz, 4 kHz, 8 kHz): complementary inter-aural micro-shaping scaled continuously
     *   by [widthAmount] (0.0..1.0) on headphone profiles to open the 3D soundstage without hollowing vocals.
     */
    private fun buildSmartStereoPostEq(
        channelIndex: Int,
        active: Boolean,
        widthAmount: Float
    ): DynamicsProcessing.Eq {
        val scale = if (active) (widthAmount.coerceIn(0f, 1f) * 2.0f) else 0f // 0.5 -> 1.0x, 1.0 -> 2.0x
        val effectiveOn = active && scale > 0.01f
        val postEq = DynamicsProcessing.Eq(true, effectiveOn, 4)
        val isLeft = channelIndex == 0
        val gain120Hz = 0.0f // Always centered <120 Hz for full sub-bass punch
        val gain2kHz = if (!effectiveOn) 0f else if (isLeft) 0.90f * scale else -0.55f * scale
        val gain4kHz = if (!effectiveOn) 0f else if (isLeft) -0.55f * scale else 0.95f * scale
        val gain8kHz = if (!effectiveOn) 0f else if (isLeft) 0.85f * scale else -0.45f * scale

        postEq.setBand(0, DynamicsProcessing.EqBand(true, 120f, gain120Hz))
        postEq.setBand(1, DynamicsProcessing.EqBand(true, 2000f, gain2kHz))
        postEq.setBand(2, DynamicsProcessing.EqBand(true, 4000f, gain4kHz))
        postEq.setBand(3, DynamicsProcessing.EqBand(true, 8000f, gain8kHz))
        return postEq
    }

    private fun computeChannelInputGains(
        baseInputGainDb: Float,
        balanceDb: Float
    ): Pair<Float, Float> {
        val clamped = balanceDb.coerceIn(BALANCE_MIN_DB, BALANCE_MAX_DB)
        // Attenuate the opposite channel so neither L nor R ever exceeds the Auto-Headroom ceiling:
        // balanceDb < 0 -> Left dominates (Right attenuated by |balanceDb|)
        // balanceDb > 0 -> Right dominates (Left attenuated by balanceDb)
        val leftGain = (baseInputGainDb - clamped.coerceAtLeast(0f)).coerceIn(-24.0f, 4.0f)
        val rightGain = (baseInputGainDb + clamped.coerceAtMost(0f)).coerceIn(-24.0f, 4.0f)
        return leftGain to rightGain
    }

    private fun pushParametersToHardware(
        bands: FloatArray,
        inputGainDb: Float,
        balanceDb: Float,
        subsonicFilter25HzEnabled: Boolean,
        mbcEnabled: Boolean,
        mbcThresholdDb: Float,
        mbcRatio: Float,
        mbcLowPostGainDb: Float,
        limiterEnabled: Boolean,
        smartStereoActive: Boolean,
        stereoWidthAmount: Float
    ) {
        synchronized(lock) {
            val dp = dynamicsProcessing ?: return
            try {
                // Independent Left (ch 0) & Right (ch 1) input gain with fine audiophile L/R balance
                val (leftGain, rightGain) = computeChannelInputGains(inputGainDb, balanceDb)
                dp.setInputGainbyChannel(0, leftGain)
                dp.setInputGainbyChannel(1, rightGain)

                val preEqLeft = DynamicsProcessing.Eq(true, true, 11)
                val preEqRight = DynamicsProcessing.Eq(true, true, 11)
                val subsonicGain = if (subsonicFilter25HzEnabled) SUBSONIC_CUT_GAIN_DB else 0f
                preEqLeft.setBand(0, DynamicsProcessing.EqBand(true, SUBSONIC_CUTOFF_HZ, subsonicGain))
                preEqRight.setBand(0, DynamicsProcessing.EqBand(true, SUBSONIC_CUTOFF_HZ, subsonicGain))
                for (i in 0 until 10) {
                    val gain = bands[i]
                    preEqLeft.setBand(i + 1, DynamicsProcessing.EqBand(true, EQ_FREQUENCIES_HZ[i], gain))
                    preEqRight.setBand(i + 1, DynamicsProcessing.EqBand(true, EQ_FREQUENCIES_HZ[i], gain))
                }
                dp.setPreEqByChannelIndex(0, preEqLeft)
                dp.setPreEqByChannelIndex(1, preEqRight)

                val mbc = DynamicsProcessing.Mbc(true, mbcEnabled, 3)
                mbc.setBand(
                    0,
                    DynamicsProcessing.MbcBand(
                        mbcEnabled,
                        120f,
                        8f,
                        90f,
                        mbcRatio,
                        mbcThresholdDb,
                        4.0f,
                        -90.0f,
                        1.0f,
                        0.0f,
                        mbcLowPostGainDb
                    )
                )
                mbc.setBand(
                    1,
                    DynamicsProcessing.MbcBand(
                        mbcEnabled, 4000f, 15f, 120f, 1.3f, -12f, 6f, -90f, 1f, 0f, 0f
                    )
                )
                mbc.setBand(
                    2,
                    DynamicsProcessing.MbcBand(
                        mbcEnabled, 20000f, 10f, 80f, 1.4f, -10f, 6f, -90f, 1f, 0f, 0f
                    )
                )
                dp.setMbcByChannelIndex(0, mbc)
                dp.setMbcByChannelIndex(1, mbc)

                // Multi-channel Smart Stereo 3D aperture (2 kHz - 8 kHz) on headphones only
                dp.setPostEqByChannelIndex(
                    0,
                    buildSmartStereoPostEq(channelIndex = 0, active = smartStereoActive, widthAmount = stereoWidthAmount)
                )
                dp.setPostEqByChannelIndex(
                    1,
                    buildSmartStereoPostEq(channelIndex = 1, active = smartStereoActive, widthAmount = stereoWidthAmount)
                )

                val limiter = DynamicsProcessing.Limiter(
                    true,
                    limiterEnabled,
                    0,
                    LIMITER_ATTACK_MS,
                    LIMITER_RELEASE_MS,
                    LIMITER_RATIO,
                    LIMITER_THRESHOLD_DB,
                    0.0f
                )
                dp.setLimiterByChannelIndex(0, limiter)
                dp.setLimiterByChannelIndex(1, limiter)
            } catch (t: Throwable) {
                Log.w(TAG, "DynamicsProcessing session invalidated during update; safely detaching: ${t.message}")
                releaseInternal()
                _telemetry.value = _telemetry.value.copy(
                    isAttachedToHardware = false,
                    statusMessage = "Sesión de audio reiniciada · esperando reconexión"
                )
            }
        }
    }

    fun release() {
        transitionJob?.cancel()
        synchronized(lock) {
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        val dp = dynamicsProcessing
        dynamicsProcessing = null
        currentSessionId = -1
        if (dp != null) {
            try {
                dp.enabled = false
            } catch (t: Throwable) {
                Log.w(TAG, "Error disabling DynamicsProcessing during release", t)
            }
            try {
                dp.release()
            } catch (t: Throwable) {
                Log.w(TAG, "Error releasing DynamicsProcessing native handle", t)
            }
        }
    }

    companion object {
        const val SUBSONIC_CUTOFF_HZ: Float = 25f
        const val SUBSONIC_CUT_GAIN_DB: Float = -12.0f
        const val LIMITER_THRESHOLD_DB: Float = -1.0f
        const val LIMITER_RATIO: Float = 2.0f
        const val LIMITER_ATTACK_MS: Float = 8.0f
        const val LIMITER_RELEASE_MS: Float = 35.0f
        const val DEFAULT_TRANSITION_MS: Long = 1_000L
        const val AUTO_HYBRID_TRANSITION_MS: Long = 250L
        const val BLUETOOTH_FADE_IN_MS: Long = 300L
        const val BALANCE_MIN_DB: Float = -3.0f
        const val BALANCE_MAX_DB: Float = 3.0f
        const val BALANCE_STEP_DB: Float = 0.2f
        const val PRE_GAIN_TRIM_MIN_DB: Float = -6.0f
        const val PRE_GAIN_TRIM_MAX_DB: Float = 0.0f
        const val PRE_GAIN_TRIM_STEP_DB: Float = 0.5f

        fun computeDynamicPreAmpDb(maxPositiveGainDb: Float): Float =
            -max(0f, maxPositiveGainDb * 0.65f)

        fun computeMbcLowPostGainDb(mbcActive: Boolean, extraBassDb: Float): Float =
            if (mbcActive) (1.2f + extraBassDb * 0.25f).coerceIn(0f, 4.0f) else 0f

        fun snapPreGainTrimDb(value: Float): Float {
            val clamped = value.coerceIn(PRE_GAIN_TRIM_MIN_DB, PRE_GAIN_TRIM_MAX_DB)
            val steps = kotlin.math.round(clamped / PRE_GAIN_TRIM_STEP_DB).toInt()
            val snapped = steps * PRE_GAIN_TRIM_STEP_DB
            return if (kotlin.math.abs(snapped) < 0.05f) 0f else snapped
        }

        /**
         * Computes effective master Pre-Amp / Headroom inputGain before PreEq -> MBC -> Limiter.
         * Integrates:
         * - Proportional dynamic pre-amp (-0.65 * maxPositiveGain)
         * - Optional Auto-Trim headroom absorbing MBC <120 Hz post-gain + strong bass boosts (> +6 dB)
         * - Profile/preset [preAmpOffsetDb] + configurable negative [preGainTrimDb] + [appGainOffsetDb]
         */
        fun computeEffectiveInputGainDb(
            maxPositiveGainDb: Float,
            mbcLowPostGainDb: Float = 0f,
            preAmpOffsetDb: Float = 0f,
            preGainTrimDb: Float = 0f,
            appGainOffsetDb: Float = 0f,
            autoHeadroomTrimEnabled: Boolean = true
        ): Float {
            val dynamicPreAmp = computeDynamicPreAmpDb(maxPositiveGainDb)
            val autoTrimDb = if (autoHeadroomTrimEnabled) {
                val mbcTrim = mbcLowPostGainDb.coerceAtLeast(0f) * 0.55f
                val heavyBoostTrim = (maxPositiveGainDb - 6.0f).coerceAtLeast(0f) * 0.35f
                -(mbcTrim + heavyBoostTrim)
            } else {
                0f
            }
            val clampedTrim = snapPreGainTrimDb(preGainTrimDb)
            return (dynamicPreAmp + autoTrimDb + preAmpOffsetDb + clampedTrim + appGainOffsetDb)
                .coerceIn(-16.0f, 4.0f)
        }

        fun applyLoudnessToBand(rawBeforeLoudnessDb: Float, loudnessContributionDb: Float): Float {
            if (loudnessContributionDb == 0f) return rawBeforeLoudnessDb
            if (loudnessContributionDb > 0f) return rawBeforeLoudnessDb + loudnessContributionDb
            // At high physical volume (>75%), smoothly trim excess sub-bass without over-cutting negative bands
            val effectiveTrim = when {
                rawBeforeLoudnessDb > 0f -> loudnessContributionDb
                rawBeforeLoudnessDb > -4f -> loudnessContributionDb * ((rawBeforeLoudnessDb + 4f) / 4f)
                else -> 0f
            }
            return rawBeforeLoudnessDb + effectiveTrim
        }

        fun snapBalanceDb(value: Float): Float {
            val clamped = value.coerceIn(BALANCE_MIN_DB, BALANCE_MAX_DB)
            val steps = kotlin.math.round(clamped / BALANCE_STEP_DB).toInt()
            val snapped = steps * BALANCE_STEP_DB
            return if (kotlin.math.abs(snapped) < 0.05f) 0f else snapped
        }

        val FACTORY_LIBERTY_4_NC = FactoryHardwareProfile(
            id = HardwareProfileIds.SOUNDCORE_LIBERTY_4_NC,
            name = "Soundcore Liberty 4 NC",
            subtitle = "Auto-activado para Liberty 4 NC · Subgrave profundo y detalle · Pre-amp -6.5 dB",
            matchKeywordsCsv = "liberty 4 nc,liberty 4,soundcore,l4nc,liberty",
            bandsDb = floatArrayOf(4.5f, 3.0f, -4.5f, -1.5f, 0.5f, 1.2f, 2.5f, 5.0f, -3.5f, 4.0f),
            inputGainDb = -6.5f,
            mbcLowFreqActive = true,
            mbcThresholdDb = -16.0f,
            mbcRatio = 3.2f,
            highPassCut31Hz = false
        )

        val FACTORY_BLUETOOTH_SPEAKER_BASS_PUNCH = FactoryHardwareProfile(
            id = HardwareProfileIds.BLUETOOTH_SPEAKER_BASS,
            name = "Bocina Bluetooth Bass Punch",
            subtitle = "Por defecto para bocinas externas · Corte 31 Hz · Pegada 62–125 Hz · Pre-amp -6.5 dB",
            matchKeywordsCsv = "jbl,bose,sony srs,boombox,charge,flip,xtreme,bocina,speaker,tribit,marshall,motion,soundlink",
            bandsDb = floatArrayOf(-6.0f, 5.5f, 3.5f, -2.0f, 0.0f, 0.5f, 1.5f, 2.5f, 2.5f, 1.5f),
            inputGainDb = -6.5f,
            mbcLowFreqActive = true,
            mbcThresholdDb = -14.0f,
            mbcRatio = 4.5f,
            highPassCut31Hz = true
        )

        val FACTORY_NEUTRAL_FLAT = FactoryHardwareProfile(
            id = HardwareProfileIds.NEUTRAL_CUSTOM,
            name = "Neutro / Plano",
            subtitle = "Respuesta plana de referencia (0 dB) para cualquier audífono o salida",
            matchKeywordsCsv = "",
            bandsDb = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            inputGainDb = 0f,
            mbcLowFreqActive = true,
            mbcThresholdDb = -18.0f,
            mbcRatio = 2.5f,
            highPassCut31Hz = false
        )

        val FACTORY_HARDWARE_PROFILES: List<FactoryHardwareProfile> = listOf(
            FACTORY_LIBERTY_4_NC,
            FACTORY_BLUETOOTH_SPEAKER_BASS_PUNCH,
            FACTORY_NEUTRAL_FLAT
        )

        val CINE_Y_SERIES_BANDS_DB: FloatArray =
            floatArrayOf(5.0f, 3.5f, -2.0f, -1.0f, 0.0f, 1.5f, 3.5f, 4.0f, -1.0f, 2.0f)

        const val CINE_Y_SERIES_PREAMP_DB: Float = -6.0f

        fun getFactoryProfile(profileId: String): FactoryHardwareProfile =
            FACTORY_HARDWARE_PROFILES.firstOrNull { it.id == profileId } ?: FACTORY_NEUTRAL_FLAT
    }
}
