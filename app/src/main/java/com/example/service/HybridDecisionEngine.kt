package com.example.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.ai.GeminiFreeTierQuotaOrNotFoundException
import com.example.ai.GeminiTrackClassifier
import com.example.data.local.ArtistProfileEntity
import com.example.data.local.UserSettings
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.data.model.normalizeSongKey
import com.example.data.model.parseBandsCsv
import com.example.data.repository.BassAiRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlin.math.abs

private const val TAG = "HybridDecisionEngine"

data class HybridDecisionResult(
    val category: EqCategory?,
    val bandsDb: List<Float>,
    val subBassDb: Float = bandsDb.getOrElse(0) { 0f },
    val punchDb: Float = bandsDb.getOrElse(2) { 0f },
    val preAmpOffsetDb: Float,
    val mbcRecommended: Boolean,
    val source: DecisionSource,
    val appliedLabel: String,
    val reasonEs: String,
    val aiErrorMessage: String? = null
)

private data class AcousticStyleMatch(
    val styleNameEs: String,
    val category: EqCategory,
    val bandsDb: List<Float>,
    val reasonEs: String,
    val isExplicitMatch: Boolean
)

class HybridDecisionEngine(
    private val context: Context,
    private val repository: BassAiRepository,
    private val geminiClassifier: GeminiTrackClassifier
) {
    /**
     * Motor Híbrido Real de 3 pasos (respetando Preset Manual si el usuario fijó uno):
     * 0. Preset Manual fijo (si manualPresetId != null)
     * 1. Instantáneo (Room): aplica curva guardada de la canción (o vista previa del artista si la canción es nueva)
     * 2. Online (Gemini JSON): genera curva personalizada de 10 bandas según título, artista y salida conectada -> guarda en Room
     * 3. Offline Inteligente: analiza estilo musical (Electrónica/Urbano/Rock/Pop/Acústico) con curva acústica diferenciada
     */
    suspend fun resolveTrackProfile(
        title: String,
        artist: String,
        settings: UserSettings,
        outputDeviceName: String = "",
        outputProfileName: String = "",
        onInstantPreview: (suspend (HybridDecisionResult) -> Unit)? = null
    ): HybridDecisionResult {
        // Level 0: Fixed Manual Preset
        val manualId = settings.manualPresetId
        if (manualId != null) {
            val preset = repository.getPresetById(manualId)
            if (preset != null) {
                val bands = preset.bandsCsv.parseBandsCsv()
                return HybridDecisionResult(
                    category = null,
                    bandsDb = bands,
                    subBassDb = bands.getOrElse(0) { 0f },
                    punchDb = bands.getOrElse(2) { 0f },
                    preAmpOffsetDb = preset.preAmpOffsetDb,
                    mbcRecommended = preset.mbcEnabled,
                    source = DecisionSource.MANUAL_PRESET,
                    appliedLabel = preset.name,
                    reasonEs = "Preset manual fijo seleccionado por el usuario."
                )
            }
        }

        // Paso 1 (Instantáneo): Curva exacta de canción guardada en Room
        val cachedSong = repository.findSong(artist, title)
        if (cachedSong != null) {
            val category = EqCategory.fromNameOrDefault(cachedSong.category)
            val bands = if (cachedSong.bandsCsv.isNotBlank()) {
                cachedSong.bandsCsv.parseBandsCsv().map { it.coerceIn(-6.0f, 8.5f) }
            } else {
                category.curveDb
            }
            val subBass = if (cachedSong.bandsCsv.isNotBlank()) cachedSong.subBassDb else bands.getOrElse(0) { 0f }
            val punch = if (cachedSong.bandsCsv.isNotBlank()) cachedSong.punchDb else bands.getOrElse(2) { 0f }
            return HybridDecisionResult(
                category = category,
                bandsDb = bands,
                subBassDb = subBass,
                punchDb = punch,
                preAmpOffsetDb = 0f,
                mbcRecommended = category != EqCategory.VOCAL_CLEAR,
                source = DecisionSource.ROOM_SONG_CACHE,
                appliedLabel = category.displayName,
                reasonEs = "Cargado al instante desde Room: ${cachedSong.reason}"
            )
        }

        // Vista previa instantánea por historial del artista mientras Gemini analiza la pista nueva
        val cachedArtist: ArtistProfileEntity? = if (artist.isNotBlank()) {
            repository.findArtist(artist)
        } else {
            null
        }
        if (cachedArtist != null && onInstantPreview != null) {
            val artistCategory = EqCategory.fromNameOrDefault(cachedArtist.dominantCategory)
            val artistBands = if (cachedArtist.bandsCsv.isNotBlank()) {
                cachedArtist.bandsCsv.parseBandsCsv().map { it.coerceIn(-6.0f, 8.5f) }
            } else {
                artistCategory.curveDb
            }
            onInstantPreview(
                HybridDecisionResult(
                    category = artistCategory,
                    bandsDb = artistBands,
                    subBassDb = if (cachedArtist.bandsCsv.isNotBlank()) cachedArtist.subBassDb else artistBands.getOrElse(0) { 0f },
                    punchDb = if (cachedArtist.bandsCsv.isNotBlank()) cachedArtist.punchDb else artistBands.getOrElse(2) { 0f },
                    preAmpOffsetDb = 0f,
                    mbcRecommended = artistCategory != EqCategory.VOCAL_CLEAR,
                    source = DecisionSource.ROOM_ARTIST_CACHE,
                    appliedLabel = artistCategory.displayName,
                    reasonEs = "Aplicando curva previa de ${cachedArtist.displayName} mientras la IA analiza la canción..."
                )
            )
        }

        // Paso 2 (Online con Gemini): Curva personalizada de 10 bandas + SubBass + Punch para esta canción y dispositivo
        val hasInternet = isInternetAvailable()
        val aiReady = geminiClassifier.isBackendReady(context)
        if (!settings.strictOfflineMode && hasInternet && aiReady) {
            try {
                val aiResult = geminiClassifier.classifyTrack(
                    context = context,
                    title = title,
                    artist = artist,
                    outputDeviceName = outputDeviceName,
                    outputProfileName = outputProfileName
                )
                repository.saveSongAndArtistClassification(
                    title = title,
                    artist = artist,
                    category = aiResult.category,
                    source = DecisionSource.AI_ONLINE,
                    reason = aiResult.reasonEs,
                    confidence = aiResult.confidence,
                    bandsDb = aiResult.bandsDb,
                    subBassDb = aiResult.subBassDb,
                    punchDb = aiResult.punchDb
                )
                return HybridDecisionResult(
                    category = aiResult.category,
                    bandsDb = aiResult.bandsDb,
                    subBassDb = aiResult.subBassDb,
                    punchDb = aiResult.punchDb,
                    preAmpOffsetDb = 0f,
                    mbcRecommended = aiResult.category != EqCategory.VOCAL_CLEAR,
                    source = DecisionSource.AI_ONLINE,
                    appliedLabel = "${aiResult.category.displayName} · IA",
                    reasonEs = "${aiResult.reasonEs} (${aiResult.modelUsed}, guardado en caché)."
                )
            } catch (e: GeminiFreeTierQuotaOrNotFoundException) {
                Log.w(TAG, "Gemini free-tier status ${e.statusCode}; switching immediately to offline acoustic profile", e)
                val statusNote = when (e.statusCode) {
                    429 -> "Límite de cuota gratuita Gemini (429); se aplicó perfil acústico offline."
                    404 -> "Modelo Gemini no disponible (404); se aplicó perfil acústico offline."
                    else -> "Gemini no disponible (${e.statusCode}); se aplicó perfil acústico offline."
                }
                return buildSmartOfflineDecision(
                    title = title,
                    artist = artist,
                    cachedArtist = cachedArtist,
                    prefixNote = "",
                    aiError = statusNote
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI classification timed out", e)
                return buildSmartOfflineDecision(
                    title = title,
                    artist = artist,
                    cachedArtist = cachedArtist,
                    prefixNote = "",
                    aiError = "Gemini excedió el tiempo de espera; se aplicó perfil acústico offline."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "AI classification failed", t)
                return buildSmartOfflineDecision(
                    title = title,
                    artist = artist,
                    cachedArtist = cachedArtist,
                    prefixNote = "",
                    aiError = "IA no disponible (${t.localizedMessage ?: "sin respuesta"}). Se aplicó perfil acústico offline."
                )
            }
        }

        // Paso 3 (Respaldo Acústico Offline Inteligente)
        val offlineNote = when {
            settings.strictOfflineMode -> "Modo Offline · "
            !hasInternet -> "Sin internet · "
            else -> "Offline inteligente · "
        }
        return buildSmartOfflineDecision(
            title = title,
            artist = artist,
            cachedArtist = cachedArtist,
            prefixNote = offlineNote,
            aiError = null
        )
    }

    private fun buildSmartOfflineDecision(
        title: String,
        artist: String,
        cachedArtist: ArtistProfileEntity?,
        prefixNote: String,
        aiError: String?
    ): HybridDecisionResult {
        val styleMatch = analyzeAcousticStyleOffline(title, artist)

        // Si el título tiene coincidencia explícita de estilo (ej. Remix, Phonk, Acoustic, Rock), siempre manda la pista actual;
        // si no hay pista de estilo explícita pero el artista ya tiene firma guardada en Room, la combinamos suavemente
        // con micro-variación adaptativa para evitar que toda su discografía suene idéntica.
        if (!styleMatch.isExplicitMatch && cachedArtist != null && cachedArtist.bandsCsv.isNotBlank()) {
            val artistCategory = EqCategory.fromNameOrDefault(cachedArtist.dominantCategory)
            val artistBands = cachedArtist.bandsCsv.parseBandsCsv().map { it.coerceIn(-6.0f, 8.5f) }
            val adaptedBands = List(10) { idx ->
                ((artistBands[idx] * 0.75f) + (styleMatch.bandsDb[idx] * 0.25f)).coerceIn(-6.0f, 8.5f)
            }
            return HybridDecisionResult(
                category = artistCategory,
                bandsDb = adaptedBands,
                subBassDb = adaptedBands[0],
                punchDb = adaptedBands[2],
                preAmpOffsetDb = 0f,
                mbcRecommended = artistCategory != EqCategory.VOCAL_CLEAR,
                source = DecisionSource.ROOM_ARTIST_CACHE,
                appliedLabel = artistCategory.displayName,
                reasonEs = "${prefixNote}Firma acústica de ${cachedArtist.displayName} adaptada a '$title'.",
                aiErrorMessage = aiError
            )
        }

        return HybridDecisionResult(
            category = styleMatch.category,
            bandsDb = styleMatch.bandsDb,
            subBassDb = styleMatch.bandsDb[0],
            punchDb = styleMatch.bandsDb[2],
            preAmpOffsetDb = 0f,
            mbcRecommended = styleMatch.category != EqCategory.VOCAL_CLEAR,
            source = DecisionSource.KEYWORD_OFFLINE,
            appliedLabel = styleMatch.styleNameEs,
            reasonEs = "$prefixNote${styleMatch.reasonEs}",
            aiErrorMessage = aiError
        )
    }

    /**
     * Clasificador acústico offline diferenciado por estilo musical y firma de pista,
     * garantizando transiciones reales entre canciones distintas aún sin internet.
     */
    private fun analyzeAcousticStyleOffline(title: String, artist: String): AcousticStyleMatch {
        val text = "${title.lowercase()} ${artist.lowercase()}".trim()

        // 1. Phonk / Trap / Dubstep / Bass Boosted (Subgraves masivos 31–62 Hz)
        val deepSubKeywords = listOf(
            "phonk", "trap", "dubstep", "808", "subbass", "bass boosted", "bassboost",
            "slowed", "reverb", "drift", "hardstyle", "riddim", "dnb", "drum & bass", "drum and bass"
        )
        if (deepSubKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Subgrave Phonk/Trap",
                category = EqCategory.SUBBASS_HEAVY,
                bandsDb = listOf(7.2f, 6.2f, 2.8f, -0.5f, -1.5f, -0.4f, 1.0f, 2.2f, 1.8f, 1.2f),
                reasonEs = "Subgraves profundos (31–62 Hz) y agudos limpios para Trap/Phonk/EDM.",
                isExplicitMatch = true
            )
        }

        // 2. EDM / Club / Techno / House / Electronic / DJ Remix
        val electronicKeywords = listOf(
            "edm", "techno", "house", "trance", "electro", "electronic", "club mix", "remix",
            "rave", "synth", "future bass", "psy", "tiesto", "tiësto", "david guetta", "calvin harris",
            "skrillex", "bizarrap", "bzrp", "marshmello", "fred again", "deadmau5", "martin garrix"
        )
        if (electronicKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Electrónica Club",
                category = EqCategory.SUBBASS_HEAVY,
                bandsDb = listOf(5.8f, 5.4f, 4.2f, 0.4f, -1.0f, 0.2f, 1.4f, 2.5f, 2.2f, 1.6f),
                reasonEs = "Curva Electrónica/Club con subgrave firme y ataque 125 Hz + aire en 8 kHz.",
                isExplicitMatch = true
            )
        }

        // 3. Urbano / Reggaetón / Dembow / Hip-Hop / Rap / R&B
        val urbanKeywords = listOf(
            "reggaeton", "reggaetón", "perreo", "dembow", "urbano", "hip hop", "hip-hop",
            "rap", "r&b", "drill", "freestyle", "bad bunny", "feid", "karol g", "rauw",
            "myke towers", "daddy yankee", "j balvin", "maluma", "arcangel", "anuel",
            "drake", "kendrick", "travis scott", "eminem", "kanye", "21 savage", "the weeknd",
            "peso pluma", "natanael", "fuerza regida", "corrido", "tumbado"
        )
        if (urbanKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Urbano / Punch 808",
                category = EqCategory.PUNCHY_BASS,
                bandsDb = listOf(4.6f, 5.6f, 4.8f, 1.0f, -0.8f, 0.8f, 2.2f, 1.6f, 0.6f, 0.8f),
                reasonEs = "Pegada en 62–125 Hz con presencia vocal clara (2 kHz) para Urbano/Hip-Hop.",
                isExplicitMatch = true
            )
        }

        // 4. Rock / Metal / Punk / Alternative / Grunge
        val rockKeywords = listOf(
            "rock", "metal", "punk", "grunge", "guitar", "metallica", "nirvana", "queen",
            "linkin park", "ac/dc", "foo fighters", "red hot", "arctic monkeys", "soda stereo",
            "caifanes", "heroes del silencio", "maneskin", "måneskin", "slipknot", "muse", "green day"
        )
        if (rockKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Rock / Guitarras Punch",
                category = EqCategory.PUNCHY_BASS,
                bandsDb = listOf(2.0f, 3.8f, 4.4f, 1.8f, 0.4f, 1.6f, 2.8f, 3.2f, 1.8f, 1.0f),
                reasonEs = "Bombo definido (62–125 Hz) y ataque de guitarras/tarola (1–4 kHz).",
                isExplicitMatch = true
            )
        }

        // 5. Pop / Funk / Disco / Salsa / Cumbia / Dance Pop
        val popFunkKeywords = listOf(
            "pop", "funk", "disco", "cumbia", "salsa", "merengue", "bachata", "dance",
            "dua lipa", "taylor swift", "bruno mars", "daft punk", "michael jackson",
            "shakira", "luis miguel", "rosalia", "rosalía", "billie eilish", "ariana grande"
        )
        if (popFunkKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Pop & Groove",
                category = EqCategory.PUNCHY_BASS,
                bandsDb = listOf(3.2f, 4.2f, 3.6f, 0.8f, -0.2f, 1.0f, 2.0f, 2.4f, 2.0f, 1.5f),
                reasonEs = "Curva Pop/Groove equilibrada con bajo ágil y brillo vocal nítido.",
                isExplicitMatch = true
            )
        }

        // 6. Voz / Podcast / Entrevistas / Audiolibro
        val vocalKeywords = listOf(
            "podcast", "entrevista", "noticias", "news", "charla", "interview",
            "audiolibro", "audiobook", "documental", "talk", "episodio", "episode",
            "debate", "conferencia", "ted", "monólogo", "monologo"
        )
        if (vocalKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Voz & Podcast",
                category = EqCategory.VOCAL_CLEAR,
                bandsDb = listOf(-4.5f, -3.0f, -1.2f, 0.6f, 2.0f, 3.4f, 4.0f, 2.6f, 0.8f, -0.4f),
                reasonEs = "Recorte de retumbo grave (<125 Hz) y máxima inteligibilidad vocal (1–4 kHz).",
                isExplicitMatch = true
            )
        }

        // 7. Acústico / Balada / Jazz / Clásica / Bolero / Folk / Piano / Lo-Fi
        val acousticKeywords = listOf(
            "acústico", "acustico", "acoustic", "unplugged", "balada", "ballad", "jazz",
            "clásica", "clasica", "classical", "piano", "violin", "violín", "guitarra",
            "bolero", "folk", "indie", "lo-fi", "lofi", "ambient", "symphony", "orchestra",
            "live session", "en vivo", "trova", "bossa"
        )
        if (acousticKeywords.any { text.contains(it) }) {
            return AcousticStyleMatch(
                styleNameEs = "Acústico / Hi-Fi Cálido",
                category = EqCategory.BALANCED,
                bandsDb = listOf(0.5f, 1.4f, 1.2f, 1.0f, 0.8f, 1.5f, 2.2f, 1.8f, 1.4f, 1.2f),
                reasonEs = "Cuerpo cálido en medios y agudos naturales para mezcla acústica/Hi-Fi.",
                isExplicitMatch = true
            )
        }

        // 8. Firma Acústica Adaptativa Determinista (cuando no hay género explícito):
        // Evita quedarse estático en el mismo preset entre canciones sin palabras clave.
        val keyHash = abs(normalizeSongKey(artist, title).hashCode())
        val archetypes = listOf(
            AcousticStyleMatch(
                styleNameEs = "Adaptativo Deep-Warm",
                category = EqCategory.SUBBASS_HEAVY,
                bandsDb = listOf(5.2f, 4.6f, 2.6f, 0.2f, -0.8f, 0.4f, 1.4f, 1.8f, 1.4f, 1.0f),
                reasonEs = "Perfil adaptativo offline con subgrave profundo y medios despejados.",
                isExplicitMatch = false
            ),
            AcousticStyleMatch(
                styleNameEs = "Adaptativo Punch & Air",
                category = EqCategory.PUNCHY_BASS,
                bandsDb = listOf(3.0f, 4.8f, 4.2f, 1.0f, -0.4f, 1.2f, 2.2f, 2.0f, 1.6f, 1.2f),
                reasonEs = "Perfil adaptativo offline con pegada 62–125 Hz y presencia vocal.",
                isExplicitMatch = false
            ),
            AcousticStyleMatch(
                styleNameEs = "Adaptativo Studio Hi-Fi",
                category = EqCategory.BALANCED,
                bandsDb = listOf(2.2f, 2.8f, 1.8f, 0.6f, 0.2f, 1.0f, 1.8f, 2.2f, 1.8f, 1.4f),
                reasonEs = "Perfil adaptativo offline equilibrado con detalle en medios y agudos.",
                isExplicitMatch = false
            ),
            AcousticStyleMatch(
                styleNameEs = "Adaptativo Vocal & Bass",
                category = EqCategory.PUNCHY_BASS,
                bandsDb = listOf(4.0f, 4.4f, 2.8f, 0.5f, 0.5f, 1.8f, 2.6f, 2.0f, 1.0f, 0.8f),
                reasonEs = "Perfil adaptativo offline balanceando graves firmes y voz protagonista.",
                isExplicitMatch = false
            )
        )
        return archetypes[keyHash % archetypes.size]
    }

    fun isInternetAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (t: Throwable) {
            Log.w(TAG, "Connectivity check failed; defaulting to offline", t)
            false
        }
    }
}
