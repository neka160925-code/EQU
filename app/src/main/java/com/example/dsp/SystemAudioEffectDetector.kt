package com.example.dsp

import android.media.audiofx.AudioEffect
import android.util.Log

private const val TAG = "SystemAudioEffectDetector"

/**
 * Inspects [AudioEffect.queryEffects] to detect competing OEM or system-wide sound enhancers
 * (e.g., Dolby Atmos, Dirac, DTS:X, SoundAlive, Mi Sound, MaxxAudio, Viper/JamesDSP)
 * that may stack extra gain on top of BassAI EQ and cause double-EQ saturation.
 *
 * Filters out standard AOSP/SoC baseline primitives (stock Equalizer, BassBoost, Visualizer,
 * DynamicsProcessing, AEC/NS/AGC) so users only see genuine, actionable alerts.
 */
object SystemAudioEffectDetector {

    private data class KnownEnhancerRule(
        val displayName: String,
        val keywords: List<String>
    )

    private val KNOWN_ENHANCERS: List<KnownEnhancerRule> = listOf(
        KnownEnhancerRule("Dolby Atmos", listOf("dolby", "atmos", "dap")),
        KnownEnhancerRule("Dirac Audio", listOf("dirac")),
        KnownEnhancerRule("DTS:X", listOf("dts", "dtsx", "dts_x")),
        KnownEnhancerRule("Samsung SoundAlive", listOf("soundalive", "adapt sound", "uhq", "samsung eq")),
        KnownEnhancerRule("Mi Sound / AudioFX", listOf("misound", "mi sound", "xiaomi", "audiofx")),
        KnownEnhancerRule("Sony ClearAudio / DSEE", listOf("clearaudio", "dsee", "s-force")),
        KnownEnhancerRule("Waves MaxxAudio", listOf("maxxaudio", "waves")),
        KnownEnhancerRule("Harman / Clari-Fi", listOf("harman", "clarifi", "clari-fi")),
        KnownEnhancerRule("O-Reality / Holo Audio", listOf("oreal", "oreality", "holo audio")),
        KnownEnhancerRule("Nahimic / ICEpower", listOf("nahimic", "icepower")),
        KnownEnhancerRule("ViPER4Android", listOf("viper", "v4a")),
        KnownEnhancerRule("JamesDSP", listOf("jamesdsp")),
        KnownEnhancerRule("Wavelet / SoundID", listOf("wavelet", "soundid", "sonarworks"))
    )

    fun detectPotentialDuplicateEffects(): List<String> {
        val descriptors = try {
            AudioEffect.queryEffects().orEmpty()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioEffect.queryEffects() unavailable on this device: ${t.message}")
            return emptyList()
        }

        val detected = LinkedHashSet<String>()
        for (descriptor in descriptors) {
            val name = descriptor.name.orEmpty()
            val implementor = descriptor.implementor.orEmpty()
            val combined = "$name $implementor".lowercase()
            if (combined.isBlank()) continue

            // Never flag BassAI's own DynamicsProcessing primitive
            if (descriptor.type == AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING &&
                (combined.contains("aosp") || combined.contains("android") || combined.contains("google"))
            ) {
                continue
            }

            for (rule in KNOWN_ENHANCERS) {
                if (rule.keywords.any { kw -> combined.contains(kw) }) {
                    detected.add(rule.displayName)
                }
            }
        }
        return detected.toList()
    }
}
