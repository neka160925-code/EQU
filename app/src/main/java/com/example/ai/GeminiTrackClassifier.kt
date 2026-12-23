package com.example.ai

import android.content.Context
import android.util.Log
import com.example.BuildConfig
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
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val TAG = "GeminiTrackClassifier"
private const val PRIMARY_TIMEOUT_MS = 18_000L
private const val FALLBACK_TIMEOUT_MS = 22_000L
private const val MIN_BAND_GAIN_DB = -6.0f
private const val MAX_BAND_GAIN_DB = 8.5f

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
    val bandsDb: List<Float>,
    val subBassDb: Float,
    val punchDb: Float,
    val reasonEs: String,
    val confidence: Float,
    val modelUsed: String
)

class GeminiTrackClassifier {
    fun hasApiKey(): Boolean = BuildConfig.GEMINI_API_KEY.isNotBlank()

    fun isFirebaseReady(context: Context): Boolean = try {
        FirebaseApp.getApps(context).isNotEmpty()
    } catch (_: Throwable) {
        false
    }

    fun isBackendReady(context: Context): Boolean = hasApiKey() || isFirebaseReady(context)

    private val classificationSchema = Schema.obj(
        properties = mapOf(
            "category" to Schema.enumeration(
                values = listOf("SUBBASS_HEAVY", "PUNCHY_BASS", "VOCAL_CLEAR", "BALANCED"),
                description = "Categoría acústica principal para esta canción o video"
            ),
            "bands" to Schema.array(
                items = Schema.double(description = "Ganancia en dB (-6.0 a +8.5)"),
                description = "Curva exacta de 10 bandas en dB para 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz"
            ),
            "subBass" to Schema.double(
                description = "Nivel de perilla Sub-Bass (31-62 Hz) en dB entre -6.0 y +8.5"
            ),
            "punch" to Schema.double(
                description = "Nivel de perilla Punch (125 Hz) en dB entre -6.0 y +8.5"
            ),
            "reasonEs" to Schema.string(
                description = "Explicación breve en español (máximo 16 palabras) de la ecualización elegida"
            ),
            "confidence" to Schema.double(
                description = "Nivel de confianza entre 0.0 y 1.0"
            )
        )
    )

    private val systemPromptText = """
        Eres un ingeniero acústico de masterización DSP para BassAI EQ.
        Tu tarea es generar una curva de ecualización de 10 bandas adaptada exactamente a la canción, su artista/género y al dispositivo de audio conectado.
        Las 10 bandas son exactamente en este orden:
        [31 Hz, 62 Hz, 125 Hz, 250 Hz, 500 Hz, 1 kHz, 2 kHz, 4 kHz, 8 kHz, 16 kHz].
        Reglas estrictas:
        - Cada ganancia en 'bands', 'subBass' y 'punch' debe estar entre -6.0 y +8.5 dB.
        - Adapta dinámicamente la curva al estilo real de la pista (ej. Trap/Phonk/EDM -> subgraves profundos 31-62 Hz; Reggaetón/Hip-Hop -> pegada firme 62-125 Hz y voz clara 2-4 kHz; Rock/Metal/Funk -> punch 125 Hz + guitarras 1-4 kHz; Balada/Acústico/Jazz/Clásica -> medios naturales, voces limpias y sin exceso de subgraves).
        - Si el dispositivo es una bocina externa Bluetooth, cuida los 31 Hz (sin saturar excursión) y refuerza 62-125 Hz. Si son audífonos in-ear o diadema, puedes aprovechar el subgrave limpio.
        - Responde SIEMPRE en JSON válido y con 'reasonEs' redactado en español natural.
    """.trimIndent()

    private val systemPrompt = content {
        text(systemPromptText)
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = classificationSchema
        maxOutputTokens = 2048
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

    suspend fun classifyTrack(
        context: Context,
        title: String,
        artist: String,
        outputDeviceName: String = "",
        outputProfileName: String = ""
    ): AiClassificationResult = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.ifBlank { "No especificado" }.trim()
        val cleanDevice = buildString {
            if (outputDeviceName.isNotBlank()) append(outputDeviceName.trim())
            if (outputProfileName.isNotBlank() && !outputProfileName.equals(outputDeviceName, ignoreCase = true)) {
                if (isNotEmpty()) append(" · Perfil: ")
                append(outputProfileName.trim())
            }
            if (isEmpty()) append("Salida estándar / Audífonos")
        }

        val prompt = buildString {
            append("Analiza y genera la ecualización óptima de 10 bandas.\n")
            append("Canción / Título: ").append(cleanTitle).append("\n")
            append("Artista / Canal: ").append(cleanArtist).append("\n")
            append("Dispositivo conectado: ").append(cleanDevice)
        }

        var restError: Throwable? = null
        if (hasApiKey()) {
            try {
                val (jsonString, usedModel) = classifyViaGeminiRest(prompt)
                return@withContext parseAiResult(jsonString, usedModel)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                restError = t
                Log.w(TAG, "Direct Gemini REST call failed (${t.message}); checking Firebase AI fallback", t)
            }
        }

        if (isFirebaseReady(context)) {
            val (jsonString, usedModel) = classifyViaFirebaseAi(prompt)
            return@withContext parseAiResult(jsonString, usedModel)
        }

        throw restError ?: IllegalStateException("Backend Gemini no disponible.")
    }

    private suspend fun classifyViaGeminiRest(prompt: String): Pair<String, String> {
        val apiKey = BuildConfig.GEMINI_API_KEY.trim()
        return try {
            val output = withTimeout(PRIMARY_TIMEOUT_MS) {
                executeRestRequest(modelName = "gemini-2.5-flash", apiKey = apiKey, prompt = prompt)
            }
            output to "gemini-2.5-flash"
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "REST gemini-2.5-flash timed out; trying gemini-2.5-flash-lite", e)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                executeRestRequest(modelName = "gemini-2.5-flash-lite", apiKey = apiKey, prompt = prompt)
            }
            fallbackOut to "gemini-2.5-flash-lite"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message.orEmpty().lowercase()
            val transient = TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg } ||
                msg.contains("404") ||
                msg.contains("not found")
            if (!transient) throw e
            Log.w(TAG, "REST gemini-2.5-flash failed transiently; falling back to gemini-2.5-flash-lite", e)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                executeRestRequest(modelName = "gemini-2.5-flash-lite", apiKey = apiKey, prompt = prompt)
            }
            fallbackOut to "gemini-2.5-flash-lite"
        }
    }

    private fun executeRestRequest(modelName: String, apiKey: String, prompt: String): String {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val endpoint = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent?key=$encodedKey"
        )
        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }

        val requestPayload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPromptText))
                )
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.35)
                    put("maxOutputTokens", 1024)
                    put("responseMimeType", "application/json")
                    put(
                        "responseSchema",
                        JSONObject().apply {
                            put("type", "OBJECT")
                            put(
                                "properties",
                                JSONObject().apply {
                                    put(
                                        "category",
                                        JSONObject()
                                            .put("type", "STRING")
                                            .put(
                                                "enum",
                                                JSONArray(listOf("SUBBASS_HEAVY", "PUNCHY_BASS", "VOCAL_CLEAR", "BALANCED"))
                                            )
                                    )
                                    put(
                                        "bands",
                                        JSONObject()
                                            .put("type", "ARRAY")
                                            .put("items", JSONObject().put("type", "NUMBER"))
                                    )
                                    put("subBass", JSONObject().put("type", "NUMBER"))
                                    put("punch", JSONObject().put("type", "NUMBER"))
                                    put("reasonEs", JSONObject().put("type", "STRING"))
                                    put("confidence", JSONObject().put("type", "NUMBER"))
                                }
                            )
                            put(
                                "required",
                                JSONArray(listOf("category", "bands", "subBass", "punch", "reasonEs", "confidence"))
                            )
                        }
                    )
                }
            )
        }

        return try {
            conn.outputStream.use { os ->
                os.write(requestPayload.toString().toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code en Gemini API: ${body.take(220)}")
            }
            val root = JSONObject(body)
            val candidates = root.optJSONArray("candidates")
                ?: throw IllegalStateException("Gemini API no devolvió candidatos.")
            val first = candidates.optJSONObject(0)
                ?: throw IllegalStateException("Respuesta vacía de Gemini API.")
            val parts = first.optJSONObject("content")?.optJSONArray("parts")
                ?: throw IllegalStateException("Contenido vacío de Gemini API.")
            val text = buildString {
                for (i in 0 until parts.length()) {
                    val partText = parts.optJSONObject(i)?.optString("text").orEmpty()
                    if (partText.isNotBlank()) append(partText)
                }
            }
            if (text.isBlank()) {
                throw IllegalStateException("Gemini API devolvió JSON vacío.")
            }
            text
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun classifyViaFirebaseAi(prompt: String): Pair<String, String> {
        return try {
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
    }

    private fun parseAiResult(rawJson: String, usedModel: String): AiClassificationResult {
        val cleanedJson = rawJson.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (cleanedJson.isBlank()) {
            throw IllegalStateException("La IA devolvió una respuesta vacía.")
        }

        val parsed = JSONObject(cleanedJson)
        val category = EqCategory.fromNameOrDefault(parsed.optString("category"))
        val fallbackCurve = category.curveDb

        val bandsArray = parsed.optJSONArray("bands")
        val rawBands = MutableList(10) { idx ->
            val v = if (bandsArray != null && idx < bandsArray.length()) {
                bandsArray.optDouble(idx, fallbackCurve[idx].toDouble()).toFloat()
            } else {
                fallbackCurve[idx]
            }
            if (v.isNaN() || v.isInfinite()) fallbackCurve[idx] else v.coerceIn(MIN_BAND_GAIN_DB, MAX_BAND_GAIN_DB)
        }

        val parsedSubBass = parsed.optDouble("subBass", rawBands[0].toDouble()).toFloat()
            .let { if (it.isNaN() || it.isInfinite()) rawBands[0] else it }
            .coerceIn(MIN_BAND_GAIN_DB, MAX_BAND_GAIN_DB)
        val parsedPunch = parsed.optDouble("punch", rawBands[2].toDouble()).toFloat()
            .let { if (it.isNaN() || it.isInfinite()) rawBands[2] else it }
            .coerceIn(MIN_BAND_GAIN_DB, MAX_BAND_GAIN_DB)

        // Synchronize low-end sliders (31 Hz, 62 Hz, 125 Hz) smoothly with Gemini's subBass & punch targets
        rawBands[0] = parsedSubBass
        rawBands[1] = ((rawBands[1] * 0.65f) + (parsedSubBass * 0.90f * 0.35f))
            .coerceIn(MIN_BAND_GAIN_DB, MAX_BAND_GAIN_DB)
        rawBands[2] = parsedPunch

        val reasonEs = parsed.optString("reasonEs")
            .takeIf { it.isNotBlank() }
            ?: "Curva IA (${category.displayName}) adaptada a tu dispositivo."
        val confidence = parsed.optDouble("confidence", 0.92).toFloat().coerceIn(0.1f, 1.0f)

        return AiClassificationResult(
            category = category,
            bandsDb = rawBands,
            subBassDb = parsedSubBass,
            punchDb = parsedPunch,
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
