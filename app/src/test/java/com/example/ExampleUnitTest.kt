package com.example

import com.example.ai.GeminiFreeTierQuotaOrNotFoundException
import com.example.ai.GeminiHttpStatusException
import com.example.ai.GeminiTrackClassifier
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.dsp.AudioDspManager
import com.example.dsp.LimiterLedZone
import com.example.dsp.LimiterMeterEvaluator
import com.example.dsp.VolumeLoudnessMonitor
import com.example.service.AiNetworkStatus
import com.example.service.BassAiEngineHub
import com.example.service.NetworkConnectivityMonitor
import com.example.service.NetworkTransportKind
import com.example.service.RecentHybridTrackAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ExampleUnitTest {
  @Test
  fun dynamicPreAmp_scalesProportionallyAndNeverLocksAtMinusTwelveWhenBassLowered() {
    assertEquals(0.0f, AudioDspManager.computeDynamicPreAmpDb(0.0f), 0.001f)
    assertEquals(0.0f, AudioDspManager.computeDynamicPreAmpDb(-5.0f), 0.001f)
    assertEquals(-3.25f, AudioDspManager.computeDynamicPreAmpDb(5.0f), 0.001f)
    assertEquals(-6.5f, AudioDspManager.computeDynamicPreAmpDb(10.0f), 0.001f)
  }

  @Test
  fun limiterConstants_useSmoothNonPumpingSettings() {
    assertEquals(-1.0f, AudioDspManager.LIMITER_THRESHOLD_DB, 0.001f)
    assertEquals(2.0f, AudioDspManager.LIMITER_RATIO, 0.001f)
    assertEquals(8.0f, AudioDspManager.LIMITER_ATTACK_MS, 0.001f)
    assertEquals(35.0f, AudioDspManager.LIMITER_RELEASE_MS, 0.001f)
  }

  @Test
  fun proportionalVolumeBassCurve_boostsLowLeavesMediumUntouchedAndAttenuatesHigh() {
    // Low volume (< 45%): boosts smoothly up to +2.5 dB
    val (low10, low62) = VolumeLoudnessMonitor.computeProportionalBassCurve(0.10f)
    assertEquals(2.5f, low10, 0.001f)
    assertEquals(2.0f, low62, 0.001f)

    val (low30, _) = VolumeLoudnessMonitor.computeProportionalBassCurve(0.30f)
    assertEquals(1.25f, low30, 0.01f)

    // Medium volume (45% - 75%): strictly 0.0 dB untouched
    for (pct in listOf(0.45f, 0.55f, 0.65f, 0.75f)) {
      val (b31, b62) = VolumeLoudnessMonitor.computeProportionalBassCurve(pct)
      assertEquals(0.0f, b31, 0.001f)
      assertEquals(0.0f, b62, 0.001f)
    }

    // High volume (> 75%): gradually attenuates excess sub-bass down to -2.5 dB at 100%
    val (high85, _) = VolumeLoudnessMonitor.computeProportionalBassCurve(0.85f)
    assertTrue("Expected attenuation at 85% volume", high85 < -0.9f && high85 > -1.1f)

    val (high100, high100Band62) = VolumeLoudnessMonitor.computeProportionalBassCurve(1.00f)
    assertEquals(-2.5f, high100, 0.001f)
    assertEquals(-1.8f, high100Band62, 0.001f)
  }

  @Test
  fun applyLoudnessToBand_trimsExcessPositiveBassAtHighVolumeWithoutOverCuttingNegativeBands() {
    assertEquals(3.5f, AudioDspManager.applyLoudnessToBand(6.0f, -2.5f), 0.001f)
    assertEquals(-6.0f, AudioDspManager.applyLoudnessToBand(-6.0f, -2.5f), 0.001f)
    assertEquals(4.5f, AudioDspManager.applyLoudnessToBand(2.0f, 2.5f), 0.001f)
  }

  @Test
  fun mergeRecentHybridAnalyses_deduplicatesAndKeepsLatestThree() {
    fun item(key: String, title: String) = RecentHybridTrackAnalysis(
      songKey = key,
      title = title,
      artist = "Artista",
      appliedLabel = "Subgraves Profundos",
      source = DecisionSource.AI_ONLINE,
      category = EqCategory.SUBBASS_HEAVY,
      bandsDb = List(10) { 0f },
      subBassDb = 5.0f,
      punchDb = 2.5f,
      reasonEs = "Prueba"
    )

    var list = emptyList<RecentHybridTrackAnalysis>()
    list = BassAiEngineHub.mergeRecentHybridAnalyses(list, item("k1", "Song 1"))
    list = BassAiEngineHub.mergeRecentHybridAnalyses(list, item("k2", "Song 2"))
    list = BassAiEngineHub.mergeRecentHybridAnalyses(list, item("k3", "Song 3"))
    list = BassAiEngineHub.mergeRecentHybridAnalyses(list, item("k4", "Song 4"))
    assertEquals(listOf("k4", "k3", "k2"), list.map { it.songKey })

    // Re-detecting k2 moves it back to the top without duplicating
    list = BassAiEngineHub.mergeRecentHybridAnalyses(list, item("k2", "Song 2"))
    assertEquals(listOf("k2", "k4", "k3"), list.map { it.songKey })
  }

  @Test
  fun geminiModelsAndTrackDebounce_matchCurrentStandardFreeTierAndTiming() {
    assertEquals("models/gemini-3.5-flash-lite", GeminiTrackClassifier.DEFAULT_GEMINI_MODEL_RESOURCE)
    assertEquals("models/gemini-3.8-flash", GeminiTrackClassifier.FALLBACK_GEMINI_MODEL_RESOURCE)
    assertEquals(
      "models/gemini-3.8-flash",
      GeminiTrackClassifier.normalizeModelResource("gemini-3.8-flash")
    )
    assertEquals(
      "models/gemini-3.5-flash-lite",
      GeminiTrackClassifier.normalizeModelResource("models/gemini-2.5-pro")
    )
    assertEquals(1_500L, BassAiEngineHub.TRACK_METADATA_DEBOUNCE_MS)
  }

  @Test
  fun limiterMeterEvaluator_respectsTwoToOneSlopeAndAvoidsFalseRedBelowCeiling() {
    val evaluator = LimiterMeterEvaluator()

    // Output below ceiling (-1.0 dB) must produce 0.0 dB GR even with strong bass EQ profile
    val belowCeiling = evaluator.evaluateFrame(
      peakOutDbfs = -3.5f,
      weightedNetStageGainDb = 4.5f,
      ceilingDb = AudioDspManager.LIMITER_THRESHOLD_DB,
      limiterRatio = AudioDspManager.LIMITER_RATIO,
      limiterEnabled = true,
      dspEffectiveOn = true,
      isMomentaryBypassed = false,
      nowMs = 1_000L
    )
    assertEquals(0.0f, belowCeiling.gainReductionDb, 0.001f)
    assertEquals(LimiterLedZone.SAFE, belowCeiling.limiterZone)

    // Controlled bass peak at -0.4 dBFS -> overshoot = (0.6 * 2.0) = 1.2 dB -> 2:1 GR = 0.6 dB (LIMITING, NOT CLIP_WARNING)
    var snap = belowCeiling
    var t = 1_050L
    repeat(6) {
      snap = evaluator.evaluateFrame(
        peakOutDbfs = -0.4f,
        weightedNetStageGainDb = 2.0f,
        ceilingDb = AudioDspManager.LIMITER_THRESHOLD_DB,
        limiterRatio = AudioDspManager.LIMITER_RATIO,
        limiterEnabled = true,
        dspEffectiveOn = true,
        isMomentaryBypassed = false,
        nowMs = t
      )
      t += 50L
    }
    assertTrue("Expected gentle 2:1 GR around 0.6 dB, got ${snap.gainReductionDb}", snap.gainReductionDb in 0.45f..0.75f)
    assertEquals(LimiterLedZone.LIMITING, snap.limiterZone)
  }

  @Test
  fun limiterMeterEvaluator_requiresSustainedHoldBeforeRedAndResetsImmediatelyOnBypass() {
    val evaluator = LimiterMeterEvaluator()

    // Single isolated extreme spike (< 120 ms) must NOT jump straight to red CLIP_WARNING
    val isolatedSpike = evaluator.evaluateFrame(
      peakOutDbfs = 0.0f,
      weightedNetStageGainDb = 13.0f,
      ceilingDb = AudioDspManager.LIMITER_THRESHOLD_DB,
      limiterRatio = AudioDspManager.LIMITER_RATIO,
      limiterEnabled = true,
      dspEffectiveOn = true,
      isMomentaryBypassed = false,
      nowMs = 2_000L
    )
    assertNotEquals(LimiterLedZone.CLIP_WARNING, isolatedSpike.limiterZone)

    // Sustained > 6 dB GR beyond 120 ms hold enters CLIP_WARNING
    var sustained = isolatedSpike
    var now = 2_050L
    repeat(6) {
      sustained = evaluator.evaluateFrame(
        peakOutDbfs = 0.0f,
        weightedNetStageGainDb = 13.0f,
        ceilingDb = AudioDspManager.LIMITER_THRESHOLD_DB,
        limiterRatio = AudioDspManager.LIMITER_RATIO,
        limiterEnabled = true,
        dspEffectiveOn = true,
        isMomentaryBypassed = false,
        nowMs = now
      )
      now += 50L
    }
    assertTrue("Expected GR >= 6.0 dB, got ${sustained.gainReductionDb}", sustained.gainReductionDb >= 6.0f)
    assertEquals(LimiterLedZone.CLIP_WARNING, sustained.limiterZone)

    // Engaging A/B Bypass immediately resets GR, peak-hold, and saturation state to 0.0 dB
    val bypassed = evaluator.evaluateFrame(
      peakOutDbfs = 0.0f,
      weightedNetStageGainDb = 13.0f,
      ceilingDb = AudioDspManager.LIMITER_THRESHOLD_DB,
      limiterRatio = AudioDspManager.LIMITER_RATIO,
      limiterEnabled = true,
      dspEffectiveOn = false,
      isMomentaryBypassed = true,
      nowMs = now + 10L
    )
    assertEquals(0.0f, bypassed.gainReductionDb, 0.001f)
    assertEquals(0.0f, bypassed.peakHoldGrDb, 0.001f)
    assertEquals(LimiterLedZone.BYPASSED, bypassed.limiterZone)
    assertTrue(bypassed.isBypassed)
  }

  @Test
  fun effectiveInputGain_integratesPreAmpOffsetPreGainTrimAndMbcAutoTrim() {
    val withAutoTrim = AudioDspManager.computeEffectiveInputGainDb(
      maxPositiveGainDb = 8.0f,
      mbcLowPostGainDb = 2.0f,
      preAmpOffsetDb = -1.0f,
      preGainTrimDb = -1.5f,
      appGainOffsetDb = 0.0f,
      autoHeadroomTrimEnabled = true
    )
    // dynamic(-5.2) + autoTrim(-(2.0*0.55 + 2.0*0.35) = -1.8) + preAmpOffset(-1.0) + preGainTrim(-1.5) = -9.5 dB
    assertEquals(-9.5f, withAutoTrim, 0.01f)

    val withoutAutoTrim = AudioDspManager.computeEffectiveInputGainDb(
      maxPositiveGainDb = 8.0f,
      mbcLowPostGainDb = 2.0f,
      preAmpOffsetDb = -1.0f,
      preGainTrimDb = -1.5f,
      appGainOffsetDb = 0.0f,
      autoHeadroomTrimEnabled = false
    )
    // dynamic(-5.2) + preAmpOffset(-1.0) + preGainTrim(-1.5) = -7.7 dB
    assertEquals(-7.7f, withoutAutoTrim, 0.01f)
    assertFalse(withAutoTrim == withoutAutoTrim)
  }

  @Test
  fun networkConnectivityEvaluator_treatsCellular4gVolteAsOnlineEvenWhenOsValidationIsPending() {
    val cellularUnvalidated = NetworkConnectivityMonitor.evaluateCapabilities(
      hasInternet = true,
      isValidated = false,
      isCaptivePortal = false,
      isNotSuspended = true,
      isMetered = true,
      transport = NetworkTransportKind.CELLULAR
    )
    assertTrue("4G/VoLTE cellular with NET_CAPABILITY_INTERNET must be treated as online", cellularUnvalidated.isOnline)
    assertEquals(NetworkTransportKind.CELLULAR, cellularUnvalidated.transport)

    val captivePortal = NetworkConnectivityMonitor.evaluateCapabilities(
      hasInternet = true,
      isValidated = false,
      isCaptivePortal = true,
      isNotSuspended = true,
      isMetered = false,
      transport = NetworkTransportKind.WIFI
    )
    assertFalse("Captive portal must not be treated as usable online", captivePortal.isOnline)

    val suspendedCellular = NetworkConnectivityMonitor.evaluateCapabilities(
      hasInternet = true,
      isValidated = true,
      isCaptivePortal = false,
      isNotSuspended = false,
      isMetered = true,
      transport = NetworkTransportKind.CELLULAR
    )
    assertFalse("Suspended cellular link must be offline until resumed", suspendedCellular.isOnline)
  }

  @Test
  fun geminiErrorDiagnostics_separateTimeoutDnsAuthAndQuotaClearly() {
    val authDiag = GeminiTrackClassifier.classifyThrowableToDiagnostic(
      GeminiHttpStatusException(403, "models/gemini-3.5-flash-lite", "HTTP 403 API key invalid")
    )
    assertEquals(AiNetworkStatus.AUTH_ERROR, authDiag.status)
    assertEquals(403, authDiag.httpCode)

    val quotaDiag = GeminiTrackClassifier.classifyThrowableToDiagnostic(
      GeminiFreeTierQuotaOrNotFoundException(429, "HTTP 429 quota exceeded")
    )
    assertEquals(AiNetworkStatus.QUOTA_OR_RATE_LIMIT, quotaDiag.status)
    assertEquals(429, quotaDiag.httpCode)

    val timeoutDiag = GeminiTrackClassifier.classifyThrowableToDiagnostic(
      SocketTimeoutException("Read timed out")
    )
    assertEquals(AiNetworkStatus.TIMEOUT, timeoutDiag.status)

    val dnsDiag = GeminiTrackClassifier.classifyThrowableToDiagnostic(
      UnknownHostException("Unable to resolve host generativelanguage.googleapis.com")
    )
    assertEquals(AiNetworkStatus.DNS_OR_SOCKET_ERROR, dnsDiag.status)
  }
}
