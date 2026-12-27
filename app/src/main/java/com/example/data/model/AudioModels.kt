package com.example.data.model

val EQ_FREQUENCIES_HZ = listOf(
    31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f
)

val EQ_FREQUENCY_LABELS = listOf(
    "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"
)

enum class EqCategory(
    val displayName: String,
    val shortBadge: String,
    val description: String,
    val curveDb: List<Float>,
    val recommendedMbcLowGainDb: Float
) {
    SUBBASS_HEAVY(
        displayName = "Subgraves Profundos",
        shortBadge = "SUB-BASS",
        description = "Refuerzo 31–62 Hz para Phonk, Trap, EDM y Remix con subbajo masivo.",
        curveDb = listOf(6.0f, 5.2f, 2.4f, 0.0f, -1.2f, -0.5f, 0.6f, 1.4f, 1.2f, 1.0f),
        recommendedMbcLowGainDb = 2.5f
    ),
    PUNCHY_BASS(
        displayName = "Graves con Pegada",
        shortBadge = "PUNCHY",
        description = "Golpe firme en 62–125 Hz ideal para Reggaetón, House, Pop y Hip-Hop.",
        curveDb = listOf(2.5f, 5.0f, 4.4f, 1.2f, -0.6f, 0.4f, 1.5f, 1.8f, 1.2f, 0.8f),
        recommendedMbcLowGainDb = 2.0f
    ),
    VOCAL_CLEAR(
        displayName = "Voz Cristalina",
        shortBadge = "VOCAL",
        description = "Presencia limpia en 1–4 kHz y recorte de retumbo para Podcasts y Acústico.",
        curveDb = listOf(-3.5f, -2.0f, -0.8f, 0.5f, 1.8f, 3.2f, 3.8f, 2.2f, 0.8f, 0.0f),
        recommendedMbcLowGainDb = 0.0f
    ),
    BALANCED(
        displayName = "Balanceado Hi-Fi",
        shortBadge = "HI-FI",
        description = "Respuesta cálida y equilibrada respetando la mezcla original de estudio.",
        curveDb = listOf(1.2f, 1.5f, 0.8f, 0.0f, 0.0f, 0.3f, 0.8f, 1.0f, 0.8f, 0.6f),
        recommendedMbcLowGainDb = 1.0f
    );

    companion object {
        fun fromNameOrDefault(raw: String?): EqCategory {
            if (raw.isNullOrBlank()) return BALANCED
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: BALANCED
        }
    }
}

enum class DecisionSource(val labelEs: String) {
    MANUAL_PRESET("Fijado"),
    ROOM_SONG_CACHE("Caché Offline"),
    ROOM_ARTIST_CACHE("Caché Offline"),
    AI_ONLINE("IA Online"),
    KEYWORD_OFFLINE("Caché Offline"),
    AI_FALLBACK_OFFLINE("Fallback IA · Local");

    companion object {
        fun fromNameOrDefault(raw: String?): DecisionSource {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: KEYWORD_OFFLINE
        }
    }
}

object HardwareProfileIds {
    const val AUTO = "AUTO"
    const val SOUNDCORE_LIBERTY_4_NC = "SOUNDCORE_LIBERTY_4_NC"
    const val BLUETOOTH_SPEAKER_BASS = "BLUETOOTH_SPEAKER_BASS"
    const val NEUTRAL_CUSTOM = "NEUTRAL_CUSTOM"
}

fun List<Float>.toBandsCsv(): String =
    take(10).let { list ->
        if (list.size == 10) list else list + List(10 - list.size) { 0f }
    }.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }

fun String.parseBandsCsv(): List<Float> {
    val parsed = split(",").mapNotNull { it.trim().toFloatOrNull() }
    return if (parsed.size == 10) {
        parsed.map { it.coerceIn(-12f, 12f) }
    } else {
        List(10) { idx -> parsed.getOrElse(idx) { 0f }.coerceIn(-12f, 12f) }
    }
}

fun normalizeSongKey(artist: String, title: String): String {
    val cleanArtist = artist.trim().lowercase().replace(Regex("\\s+"), " ")
    val cleanTitle = title.trim().lowercase().replace(Regex("\\s+"), " ")
    return "$cleanArtist::$cleanTitle"
}

fun normalizeArtistKey(artist: String): String =
    artist.trim().lowercase().replace(Regex("\\s+"), " ")
