package com.example

import com.example.ai.GeminiTrackClassifier
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.dsp.AudioDspManager
import com.example.dsp.VolumeLoudnessMonitor
import com.example.service.BassAiEngineHub
import com.example.service.RecentHybridTrackAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
