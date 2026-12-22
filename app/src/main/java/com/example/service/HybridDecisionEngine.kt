package com.example.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.ai.GeminiTrackClassifier
import com.example.data.local.EqPresetEntity
import com.example.data.local.UserSettings
import com.example.data.model.DecisionSource
import com.example.data.model.EqCategory
import com.example.data.model.parseBandsCsv
import com.example.data.repository.BassAiRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

private const val TAG = "HybridDecisionEngine"

data class HybridDecisionResult(
    val category: EqCategory?,
    val bandsDb: List<Float>,
    val preAmpOffsetDb: Float,
    val mbcRecommended: Boolean,
    val source: DecisionSource,
    val appliedLabel: String,
    val reasonEs: String,
    val aiErrorMessage: String? = null
)

class HybridDecisionEngine(
    private val context: Context,
    private val repository: BassAiRepository,
    private val geminiClassifier: GeminiTrackClassifier
) {
    /**
     * Executes the 5-level Offline-First cascade:
     * 1. Fixed Manual Preset
     * 2. Permanent Song Cache (Room)
     * 3. Artist History (Room)
     * 4. Online AI Classification (Gemini via Firebase AI Logic) -> cached to Room
     * 5. Offline Keyword Fallback -> user's favorite default preset
     */
    suspend fun resolveTrackProfile(
        title: String,
        artist: String,
        settings: UserSettings
    ): HybridDecisionResult {
        // Level 1: Fixed Manual Preset
        val manualId = settings.manualPresetId
        if (manualId != null) {
            val preset = repository.getPresetById(manualId)
            if (preset != null) {
                return HybridDecisionResult(
                    category = null,
                    bandsDb = preset.bandsCsv.parseBandsCsv(),
                    preAmpOffsetDb = preset.preAmpOffsetDb,
                    mbcRecommended = preset.mbcEnabled,
                    source = DecisionSource.MANUAL_PRESET,
                    appliedLabel = preset.name,
                    reasonEs = "Preset manual fijo seleccionado por el usuario."
                )
            }
        }

        // Level 2: Permanent Song Cache (Room)
        val cachedSong = repository.findSong(artist, title)
        if (cachedSong != null) {
            val category = EqCategory.fromNameOrDefault(cachedSong.category)
            return HybridDecisionResult(
                category = category,
                bandsDb = category.curveDb,
                preAmpOffsetDb = 0f,
                mbcRecommended = category != EqCategory.VOCAL_CLEAR,
                source = DecisionSource.ROOM_SONG_CACHE,
                appliedLabel = category.displayName,
                reasonEs = "Cargado al instante desde caché offline: ${cachedSong.reason}"
            )
        }

        // Level 3: Artist History (Room)
        if (artist.isNotBlank()) {
            val cachedArtist = repository.findArtist(artist)
            if (cachedArtist != null) {
                val category = EqCategory.fromNameOrDefault(cachedArtist.dominantCategory)
                return HybridDecisionResult(
                    category = category,
                    bandsDb = category.curveDb,
                    preAmpOffsetDb = 0f,
                    mbcRecommended = category != EqCategory.VOCAL_CLEAR,
                    source = DecisionSource.ROOM_ARTIST_CACHE,
                    appliedLabel = category.displayName,
                    reasonEs = "Perfil predominante de ${cachedArtist.displayName} (${cachedArtist.songCount} pistas en memoria)."
                )
            }
        }

        // Level 4: Online AI Classification (only if online, Strict Offline is OFF, and Firebase AI backend is ready)
        val hasInternet = isInternetAvailable()
        val aiReady = geminiClassifier.isBackendReady(context)
        if (!settings.strictOfflineMode && hasInternet && aiReady) {
            try {
                val aiResult = geminiClassifier.classifyTrack(title = title, artist = artist)
                repository.saveSongAndArtistClassification(
                    title = title,
                    artist = artist,
                    category = aiResult.category,
                    source = DecisionSource.AI_ONLINE,
                    reason = aiResult.reasonEs,
                    confidence = aiResult.confidence
                )
                return HybridDecisionResult(
                    category = aiResult.category,
                    bandsDb = aiResult.category.curveDb,
                    preAmpOffsetDb = 0f,
                    mbcRecommended = aiResult.category != EqCategory.VOCAL_CLEAR,
                    source = DecisionSource.AI_ONLINE,
                    appliedLabel = aiResult.category.displayName,
                    reasonEs = "${aiResult.reasonEs} (guardado offline para futuros usos)."
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI classification timed out", e)
                return buildKeywordFallback(
                    title = title,
                    artist = artist,
                    aiError = "La consulta a IA expiró por tiempo de espera. Se aplicó respaldo offline."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "AI classification failed", t)
                return buildKeywordFallback(
                    title = title,
                    artist = artist,
                    aiError = "IA no disponible (${t.localizedMessage ?: "sin respuesta"}). Se aplicó respaldo offline."
                )
            }
        }

        // Level 5: Offline Keyword Fallback (or Favorite Default Preset)
        val offlineNote = when {
            settings.strictOfflineMode -> "Modo Offline Estricto activo · "
            !hasInternet -> "Sin conexión a internet · "
            else -> "Motor IA sin configurar · Modo 100% Offline · "
        }
        return buildKeywordFallback(
            title = title,
            artist = artist,
            prefixNote = offlineNote,
            aiError = null
        )
    }

    private suspend fun buildKeywordFallback(
        title: String,
        artist: String,
        prefixNote: String = "",
        aiError: String?
    ): HybridDecisionResult {
        val combined = "$title $artist".lowercase()
        val matchedCategory = matchKeywords(combined)

        if (matchedCategory != null) {
            return HybridDecisionResult(
                category = matchedCategory,
                bandsDb = matchedCategory.curveDb,
                preAmpOffsetDb = 0f,
                mbcRecommended = matchedCategory != EqCategory.VOCAL_CLEAR,
                source = DecisionSource.KEYWORD_OFFLINE,
                appliedLabel = matchedCategory.displayName,
                reasonEs = "${prefixNote}Detectado por palabras clave offline (${matchedCategory.shortBadge}).",
                aiErrorMessage = aiError
            )
        }

        val favoritePreset: EqPresetEntity? = repository.getFavoriteDefaultPreset()
        return if (favoritePreset != null) {
            HybridDecisionResult(
                category = null,
                bandsDb = favoritePreset.bandsCsv.parseBandsCsv(),
                preAmpOffsetDb = favoritePreset.preAmpOffsetDb,
                mbcRecommended = favoritePreset.mbcEnabled,
                source = DecisionSource.KEYWORD_OFFLINE,
                appliedLabel = favoritePreset.name,
                reasonEs = "${prefixNote}Sin coincidencias clave; aplicado perfil favorito '${favoritePreset.name}'.",
                aiErrorMessage = aiError
            )
        } else {
            HybridDecisionResult(
                category = EqCategory.BALANCED,
                bandsDb = EqCategory.BALANCED.curveDb,
                preAmpOffsetDb = 0f,
                mbcRecommended = true,
                source = DecisionSource.KEYWORD_OFFLINE,
                appliedLabel = EqCategory.BALANCED.displayName,
                reasonEs = "${prefixNote}Aplicado perfil balanceado por defecto.",
                aiErrorMessage = aiError
            )
        }
    }

    private fun matchKeywords(text: String): EqCategory? {
        val subbassKeywords = listOf(
            "remix", "bass", "trap", "phonk", "dubstep", "808", "subbass",
            "edm", "hardstyle", "drum & bass", "dnb", "rave", "slowed", "club mix"
        )
        if (subbassKeywords.any { text.contains(it) }) {
            return EqCategory.SUBBASS_HEAVY
        }

        val vocalKeywords = listOf(
            "podcast", "entrevista", "noticias", "news", "charla", "interview",
            "audiolibro", "audiobook", "acústico", "acoustic", "unplugged", "documental", "talk"
        )
        if (vocalKeywords.any { text.contains(it) }) {
            return EqCategory.VOCAL_CLEAR
        }

        val punchyKeywords = listOf(
            "reggaeton", "reggaetón", "perreo", "dembow", "house", "techno",
            "hip hop", "hip-hop", "rap", "pop", "rock", "funk", "dance", "corrido"
        )
        if (punchyKeywords.any { text.contains(it) }) {
            return EqCategory.PUNCHY_BASS
        }

        return null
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
