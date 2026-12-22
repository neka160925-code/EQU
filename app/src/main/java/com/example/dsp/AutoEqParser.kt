package com.example.dsp

import com.example.data.local.EqPresetEntity
import com.example.data.local.HardwareProfileEntity
import com.example.data.model.EQ_FREQUENCIES_HZ
import com.example.data.model.toBandsCsv
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class ParsedAutoEqProfile(
    val profileName: String,
    val bands10Db: List<Float>,
    val preAmpDb: Float,
    val parsedPointCount: Int,
    val formatLabel: String
)

private data class ParametricFilter(
    val type: String, // PK, LSC, HSC
    val fcHz: Double,
    val gainDb: Double,
    val q: Double
)

/**
 * Parses standard AutoEQ / Wavelet / EqualizerAPO .txt files and clipboard snippets:
 *  - GraphicEQ: "GraphicEQ: 25 -2.1; 40 -1.5; 63 1.2; ..."
 *  - ParametricEQ: "Preamp: -6.2 dB" + "Filter 1: ON PK Fc 105 Hz Gain 4.5 dB Q 0.70" (PK / LSC / HSC / LSQ / HSQ)
 * Accurately maps curves onto the 10-band DynamicsProcessing PreEQ via biquad magnitude evaluation
 * (for ParametricEQ) or log-frequency interpolation (for GraphicEQ).
 */
object AutoEqParser {
    private const val SAMPLE_RATE = 48000.0
    private val graphicPairRegex = Regex("""(\d+(?:\.\d+)?)\s+([+-]?\d+(?:\.\d+)?)""")
    private val preampRegex = Regex("""Preamp\s*:\s*([+-]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val parametricRegex = Regex(
        """Filter\s+\d+\s*:\s*ON\s+(PK|LSC|HSC|LSQ|HSQ|LS|HS)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s+Gain\s+([+-]?\d+(?:\.\d+)?)\s*dB(?:\s+Q\s+(\d+(?:\.\d+)?))?""",
        RegexOption.IGNORE_CASE
    )

    fun parse(rawText: String, fileNameHint: String?): ParsedAutoEqProfile {
        val text = rawText.trim()
        require(text.isNotEmpty()) { "El texto AutoEQ está vacío." }

        val resolvedNameHint = fileNameHint?.takeIf { it.isNotBlank() } ?: inferHeaderName(text)
        val explicitPreamp = preampRegex.find(text)?.groupValues?.getOrNull(1)?.toFloatOrNull()

        // 1. Check GraphicEQ format
        val graphicLine = text.lineSequence().firstOrNull {
            it.trimStart().startsWith("GraphicEQ:", ignoreCase = true)
        }

        if (graphicLine != null) {
            val points = mutableListOf<Pair<Float, Float>>()
            val payload = graphicLine.substringAfter(":", "")
            payload.split(";").forEach { entry ->
                val match = graphicPairRegex.find(entry.trim())
                if (match != null) {
                    val freq = match.groupValues[1].toFloatOrNull()
                    val gain = match.groupValues[2].toFloatOrNull()
                    if (freq != null && gain != null && freq > 0f) {
                        points.add(freq to gain)
                    }
                }
            }
            require(points.isNotEmpty()) {
                "La línea GraphicEQ no contiene pares de frecuencia/ganancia válidos."
            }
            val sorted = points
                .groupBy { it.first }
                .map { (f, list) -> f to list.map { it.second }.average().toFloat() }
                .sortedBy { it.first }

            val interpolated = EQ_FREQUENCIES_HZ.map { targetHz ->
                interpolateLogFrequency(sorted, targetHz).coerceIn(-12f, 12f)
            }
            val peakPositive = interpolated.maxOrNull()?.coerceAtLeast(0f) ?: 0f
            val computedPreamp = (explicitPreamp ?: -(peakPositive + 0.5f)).coerceIn(-12f, 0f)

            return ParsedAutoEqProfile(
                profileName = sanitizeDisplayName(resolvedNameHint),
                bands10Db = interpolated,
                preAmpDb = computedPreamp,
                parsedPointCount = sorted.size,
                formatLabel = "GraphicEQ"
            )
        }

        // 2. Parse ParametricEQ / EqualizerAPO filters (PK, LSC, HSC, LSQ, HSQ)
        val filters = parametricRegex.findAll(text).mapNotNull { match ->
            val type = match.groupValues[1].uppercase(Locale.US)
            val fc = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            val gain = match.groupValues[3].toDoubleOrNull() ?: return@mapNotNull null
            val q = match.groupValues.getOrNull(4)?.toDoubleOrNull()?.coerceIn(0.1, 20.0) ?: 1.41
            if (fc <= 0.0) null else ParametricFilter(type, fc, gain, q)
        }.toList()

        require(filters.isNotEmpty()) {
            "Formato AutoEQ no reconocido. Copia líneas con 'Preamp:' y 'Filter 1: ON PK Fc ... Hz Gain ... dB Q ...' o 'GraphicEQ:'."
        }

        // Evaluate cumulative biquad magnitude response at each of the 10 EQ center frequencies
        val evaluatedBands = EQ_FREQUENCIES_HZ.map { targetHz ->
            val totalDb = filters.sumOf { filter ->
                evaluateBiquadGainDb(filter, targetHz.toDouble())
            }
            totalDb.toFloat().coerceIn(-12f, 12f)
        }

        val peakPositive = evaluatedBands.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val computedPreamp = (explicitPreamp ?: -(peakPositive + 0.5f)).coerceIn(-12f, 0f)

        return ParsedAutoEqProfile(
            profileName = sanitizeDisplayName(resolvedNameHint),
            bands10Db = evaluatedBands,
            preAmpDb = computedPreamp,
            parsedPointCount = filters.size,
            formatLabel = "ParametricEQ"
        )
    }

    /**
     * Evaluates standard RBJ Audio EQ Cookbook biquad frequency response in dB at [freqHz].
     */
    private fun evaluateBiquadGainDb(filter: ParametricFilter, freqHz: Double): Double {
        val a = 10.0.pow(filter.gainDb / 40.0)
        val w0 = 2.0 * PI * filter.fcHz / SAMPLE_RATE
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * filter.q)

        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double

        when (filter.type) {
            "LSC", "LS", "LSQ" -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            "HSC", "HS", "HSQ" -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            else -> { // PK (Peaking)
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW0
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha / a
            }
        }

        val w = 2.0 * PI * freqHz / SAMPLE_RATE
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = b0 + b1 * cosW + b2 * cos2W
        val numIm = -(b1 * sinW + b2 * sin2W)
        val denRe = a0 + a1 * cosW + a2 * cos2W
        val denIm = -(a1 * sinW + a2 * sin2W)

        val numMagSq = numRe * numRe + numIm * numIm
        val denMagSq = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-12)
        return 10.0 * log10((numMagSq / denMagSq).coerceAtLeast(1e-12))
    }

    fun toHardwareProfileEntity(parsed: ParsedAutoEqProfile): HardwareProfileEntity {
        val slug = parsed.profileName
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(28)
            .ifBlank { System.currentTimeMillis().toString() }

        val matchKeywords = parsed.profileName
            .replace("AutoEQ", "", ignoreCase = true)
            .replace("GraphicEQ", "", ignoreCase = true)
            .replace("ParametricEQ", "", ignoreCase = true)
            .split(Regex("[\\s\\-_()]+"))
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.length >= 3 }
            .distinct()
            .take(5)
            .joinToString(",")

        return HardwareProfileEntity(
            id = "AUTOEQ_$slug",
            name = parsed.profileName,
            subtitle = String.format(
                Locale.US,
                "AutoEQ (%s · %d filtros) · Pre-amp %.1f dB",
                parsed.formatLabel,
                parsed.parsedPointCount,
                parsed.preAmpDb
            ),
            matchKeywordsCsv = matchKeywords,
            baseBandsCsv = parsed.bands10Db.toBandsCsv(),
            basePreAmpDb = parsed.preAmpDb,
            mbcLowFreqActive = true,
            mbcThresholdDb = -16.0f,
            mbcRatio = 3.0f,
            highPassCut31Hz = false
        )
    }

    fun toEqPresetEntity(parsed: ParsedAutoEqProfile): EqPresetEntity {
        return EqPresetEntity(
            name = parsed.profileName,
            description = String.format(
                Locale.US,
                "AutoEQ (%s · %d filtros) · Pre-amp %.1f dB",
                parsed.formatLabel,
                parsed.parsedPointCount,
                parsed.preAmpDb
            ),
            bandsCsv = parsed.bands10Db.toBandsCsv(),
            extraBassDb = 0f,
            preAmpOffsetDb = parsed.preAmpDb.coerceIn(-12f, 0f),
            mbcEnabled = true,
            isSystemPreset = false,
            isFavoriteDefault = false
        )
    }

    private fun inferHeaderName(text: String): String? {
        val firstLine = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null

        val lower = firstLine.lowercase(Locale.US)
        if (lower.startsWith("preamp") ||
            lower.startsWith("filter") ||
            lower.startsWith("graphiceq") ||
            lower.startsWith("channel")
        ) {
            return null
        }

        val cleaned = firstLine
            .removePrefix("#")
            .removePrefix("//")
            .trim()
            .take(40)
        return cleaned.takeIf { it.length >= 2 }
    }

    private fun interpolateLogFrequency(
        sortedPoints: List<Pair<Float, Float>>,
        targetHz: Float
    ): Float {
        if (sortedPoints.size == 1) return sortedPoints.first().second
        if (targetHz <= sortedPoints.first().first) return sortedPoints.first().second
        if (targetHz >= sortedPoints.last().first) return sortedPoints.last().second

        val targetLog = log10(targetHz.toDouble())
        for (i in 0 until sortedPoints.lastIndex) {
            val (f0, g0) = sortedPoints[i]
            val (f1, g1) = sortedPoints[i + 1]
            if (targetHz in f0..f1) {
                val log0 = log10(f0.toDouble())
                val log1 = log10(f1.toDouble())
                val denom = (log1 - log0).takeIf { it > 0.0001 } ?: return g0
                val fraction = ((targetLog - log0) / denom).toFloat().coerceIn(0f, 1f)
                return g0 + (g1 - g0) * fraction
            }
        }
        return sortedPoints.last().second
    }

    private fun sanitizeDisplayName(fileNameHint: String?): String {
        val base = fileNameHint
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.')
            ?.replace('_', ' ')
            ?.replace("GraphicEQ", "", ignoreCase = true)
            ?.replace("ParametricEQ", "", ignoreCase = true)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
        return if (base.isNotBlank()) "$base (AutoEQ)" else "Curva AutoEQ"
    }
}

/**
 * Compact text codec for sharing & importing BassAI EQ presets via clipboard:
 * Format: BASSAI_V1|<Nombre>|<Preamp>|<b1,b2,b3,b4,b5,b6,b7,b8,b9,b10>
 */
object PresetShareCodec {
    const val PREFIX = "BASSAI_V1"

    fun encode(preset: EqPresetEntity): String {
        val safeName = preset.name
            .replace("|", "-")
            .replace("\n", " ")
            .trim()
            .ifBlank { "Preset BassAI" }
        val preampStr = String.format(Locale.US, "%.1f", preset.preAmpOffsetDb)
        val rawBands = preset.bandsCsv
            .split(",")
            .mapNotNull { it.trim().toFloatOrNull() }
        val normalized10 = List(10) { idx ->
            rawBands.getOrElse(idx) { 0f }.coerceIn(-12f, 12f)
        }
        val bandsStr = normalized10.joinToString(",") { String.format(Locale.US, "%.1f", it) }
        return "$PREFIX|$safeName|$preampStr|$bandsStr"
    }

    fun tryDecode(rawText: String): EqPresetEntity? {
        val candidateLine = rawText
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("$PREFIX|", ignoreCase = true) }
            ?: return null

        val parts = candidateLine.split("|")
        if (parts.size < 4) return null

        val name = parts[1].trim().ifBlank { "Preset Importado" }.take(48)
        val preamp = parts[2].trim().replace("dB", "", ignoreCase = true).trim().toFloatOrNull()
            ?.coerceIn(-12f, 0f) ?: 0f
        val bands = parts[3]
            .split(",")
            .mapNotNull { it.trim().toFloatOrNull()?.coerceIn(-12f, 12f) }
        if (bands.size != 10) return null

        return EqPresetEntity(
            name = name,
            description = String.format(
                Locale.US,
                "Importado desde código %s · Pre-amp %.1f dB",
                PREFIX,
                preamp
            ),
            bandsCsv = bands.toBandsCsv(),
            extraBassDb = 0f,
            preAmpOffsetDb = preamp,
            mbcEnabled = true,
            isSystemPreset = false,
            isFavoriteDefault = false
        )
    }
}
