package com.example.ai

import android.content.Context
import android.util.Log
import com.example.data.model.EqCategory
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiTrackClassifier"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class AiClassificationResult(
    val category: EqCategory,
    val reasonEs: String,
    val confidence: Float,
    val modelUsed: String
)

class GeminiTrackClassifier {
    fun isBackendReady(context: Context): Boolean = try {
        FirebaseApp.getApps(context).isNotEmpty()
    } catch (_: Throwable) {
        false
    }

    private val classificationSchema = Schema.obj(
        properties = mapOf(
            "category" to Schema.enumeration(
                values = listOf("SUBBASS_HEAVY", "PUNCHY_BASS", "VOCAL_CLEAR", "BALANCED"),
                description = "Perfil de ecualización óptimo para esta canción o video"
            ),
            "reasonEs" to Schema.string(
                description = "Explicación breve en español (máximo 14 palabras) de por qué se eligió este perfil DSP"
            ),
            "confidence" to Schema.double(
                description = "Nivel de confianza entre 0.0 y 1.0"
            )
        )
    )

    private val systemPrompt = content {
        text(
            """
            Eres un ingeniero de masterización DSP para BassAI EQ.
            Clasifica cualquier canción, artista o video de Spotify o YouTube exactamente en una categoría:
            - SUBBASS_HEAVY: Trap, Phonk, EDM, Dubstep, Bass Boosted, Remix electrónico, subgraves profundos (35-60 Hz).
            - PUNCHY_BASS: Reggaetón, Hip-Hop, House, Pop rítmico, Rock, Funk, Corridos, música con pegada en 65-125 Hz.
            - VOCAL_CLEAR: Podcasts, entrevistas, noticias, charlas, audiolibros, acústico o voz protagonista.
            - BALANCED: Jazz, clásica, lo-fi suave, indie o estilos balanceados sin énfasis extremo.
            Responde SIEMPRE en español en reasonEs.
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = classificationSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    suspend fun classifyTrack(title: String, artist: String): AiClassificationResult = withContext(Dispatchers.IO) {
        val prompt = buildString {
            append("Clasifica esta pista para ecualización DSP.\n")
            append("Título: ").append(title.trim()).append("\n")
            append("Artista o canal: ").append(artist.ifBlank { "No especificado" }.trim())
        }

        val (jsonString, usedModel) = try {
            val output = withTimeout(PRIMARY_TIMEOUT_MS) {
                streamJson(primaryModel, prompt)
            }
            output to "gemini-4-hydrogen"
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                streamJson(fallbackModel, prompt)
            }
            fallbackOut to "gemini-3.5-flash-lite"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                Log.e(TAG, "Non-transient Firebase AI error", e)
                throw e
            }
            Log.w(TAG, "Transient Firebase AI error; falling back to gemini-3.5-flash-lite", e)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                streamJson(fallbackModel, prompt)
            }
            fallbackOut to "gemini-3.5-flash-lite"
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("La IA devolvió una respuesta vacía.")
        }

        val parsed = JSONObject(jsonString)
        val category = EqCategory.fromNameOrDefault(parsed.optString("category"))
        val reasonEs = parsed.optString("reasonEs")
            .takeIf { it.isNotBlank() }
            ?: "Perfil ${category.displayName} seleccionado por IA."
        val confidence = parsed.optDouble("confidence", 0.9).toFloat().coerceIn(0.1f, 1.0f)

        AiClassificationResult(
            category = category,
            reasonEs = reasonEs,
            confidence = confidence,
            modelUsed = usedModel
        )
    }

    private suspend fun streamJson(model: GenerativeModel, prompt: String): String {
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
            }
        }
        return buffer.toString()
    }
}
