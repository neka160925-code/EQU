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
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import com.example.service.AiNetworkDiagnostic
import com.example.service.AiNetworkStatus

private const val TAG = "GeminiTrackClassifier"
private const val HTTP_CONNECT_TIMEOUT_MS = 12_000
private const val HTTP_READ_TIMEOUT_MS = 18_000
private const val PRIMARY_TIMEOUT_MS = 20_000L
private const val FALLBACK_TIMEOUT_MS = 16_000L
private const val QUOTA_COOLDOWN_MS = 30_000L
private const val MIN_BAND_GAIN_DB = -6.0f
private const val MAX_BAND_GAIN_DB = 8.5f

private val QUOTA_HTTP_STATUS_REGEX = Regex("\\b429\\b")
private val NOT_FOUND_HTTP_STATUS_REGEX = Regex("\\b404\\b")
private val AUTH_HTTP_STATUS_REGEX = Regex("\\b(401|403)\\b")
private val GENERIC_HTTP_STATUS_REGEX = Regex("\\bHTTP\\s+(\\d{3})\\b", RegexOption.IGNORE_CASE)
private val TRANSIENT_OVERLOAD_STATUS_REGEX = Regex("\\b(?:503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403|404|429)\\b")
private val QUOTA_ERROR_PHRASES = listOf(
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests"
)
private val OVERLOAD_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "deadline exceeded"
)

/**
 * Señala que el nivel gratuito devolvió HTTP 404 (modelo no disponible) o HTTP 429 (límite de cuota).
 * En ambos casos se evita reintentar agresivamente o cambiar a endpoints de pago, pasando directo
 * al perfil acústico offline del modo híbrido.
 */
class GeminiFreeTierQuotaOrNotFoundException(
    val statusCode: Int,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Señala una respuesta HTTP no exitosa específica (ej. 400, 401, 403, 500, 503) desde Gemini REST API
 * para reportar diagnóstico claro sin reintentos silenciosos infinitos.
 */
class GeminiHttpStatusException(
    val statusCode: Int,
    val modelResource: String,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

data class AiClassificationResult(
    val category: EqCategory,
    val bandsDb: List<Float>,
    val subBassDb: Float,
    val punchDb: Float,
    val reasonEs: String,
    val confidence: Float,
    val modelUsed: String
)

class GeminiTrackClassifier(
    private val configuredModelOverride: String = BuildConfig.GEMINI_MODEL
) {
    @Volatile
    private var quotaCooldownUntilMs: Long = 0L

    fun resetRetryCooldowns() {
        quotaCooldownUntilMs = 0L
    }

    fun hasApiKey(): Boolean = BuildConfig.GEMINI_API_KEY.isNotBlank()

    fun isFirebaseReady(context: Context): Boolean = try {
        FirebaseApp.getApps(context).isNotEmpty()
    } catch (_: Throwable) {
        false
    }

    fun isBackendReady(context: Context): Boolean = hasApiKey() || isFirebaseReady(context)

    fun activeModelResource(): String = normalizeModelResource(configuredModelOverride)

    fun activeSdkModelName(): String = stripModelsPrefix(activeModelResource())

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

    private fun resolveThinkingLevelForModel(sdkModelName: String): ThinkingLevel {
        val lower = sdkModelName.lowercase()
        return if (lower.contains("flash-lite")) {
            ThinkingLevel.MINIMAL
        } else {
            // gemini-4-hydrogen and gemini-3.8-flash reject ThinkingLevel.MINIMAL with HTTP 400
            ThinkingLevel.LOW
        }
    }

    private val primaryFirebaseModel by lazy {
        val modelName = activeSdkModelName()
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = buildConfig(resolveThinkingLevelForModel(modelName)),
            systemInstruction = systemPrompt
        )
    }

    private val secondaryFallbackFirebaseModel by lazy {
        val fallbackName = stripModelsPrefix(FALLBACK_GEMINI_MODEL_RESOURCE)
        Firebase.ai.generativeModel(
            modelName = fallbackName,
            generationConfig = buildConfig(resolveThinkingLevelForModel(fallbackName)),
            systemInstruction = systemPrompt
        )
    }

    private fun isQuotaExceededError(t: Throwable): Boolean {
        if (t is QuotaExceededException) return true
        val msg = t.message.orEmpty().lowercase()
        return QUOTA_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
            QUOTA_ERROR_PHRASES.any { it in msg }
    }

    private fun isNotFoundError(t: Throwable): Boolean {
        val msg = t.message.orEmpty().lowercase()
        return NOT_FOUND_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
            "not found" in msg ||
            "is not supported for generatecontent" in msg
    }

    private fun isTransientOverloadOnly(e: Exception): Boolean {
        if (e is RequestTimeoutException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            if (QUOTA_ERROR_PHRASES.any { it in message }) {
                return false
            }
            return TRANSIENT_OVERLOAD_STATUS_REGEX.containsMatchIn(message) ||
                OVERLOAD_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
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
        val now = System.currentTimeMillis()
        if (now < quotaCooldownUntilMs) {
            throw GeminiFreeTierQuotaOrNotFoundException(
                statusCode = 429,
                message = "Pausa preventiva de cuota gratuita activa (HTTP 429)."
            )
        }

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
            } catch (quotaOrNotFound: GeminiFreeTierQuotaOrNotFoundException) {
                // Respeto estricto al nivel gratuito: 404/429 pasa directo a perfil offline sin reintentar
                if (quotaOrNotFound.statusCode == 429) {
                    quotaCooldownUntilMs = System.currentTimeMillis() + QUOTA_COOLDOWN_MS
                }
                throw quotaOrNotFound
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
        val primaryResource = activeModelResource()
        val fallbackResource = FALLBACK_GEMINI_MODEL_RESOURCE
        val hasDistinctFallback = !primaryResource.equals(fallbackResource, ignoreCase = true)

        return try {
            val output = withTimeout(PRIMARY_TIMEOUT_MS) {
                executeRestRequest(modelResource = primaryResource, apiKey = apiKey, prompt = prompt)
            }
            output to stripModelsPrefix(primaryResource)
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException) throw ce
            currentCoroutineContext().ensureActive()
            if (!hasDistinctFallback) throw ce
            Log.w(TAG, "Gemini REST ($primaryResource) timed out; falling back to $fallbackResource", ce)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                executeRestRequest(modelResource = fallbackResource, apiKey = apiKey, prompt = prompt)
            }
            fallbackOut to stripModelsPrefix(fallbackResource)
        } catch (e: GeminiFreeTierQuotaOrNotFoundException) {
            // Respect 429 quota limit immediately; on 404 model unavailability try gemini-3.8-flash once
            if (e.statusCode == 404 && hasDistinctFallback) {
                Log.w(TAG, "Gemini REST ($primaryResource) returned 404; falling back to $fallbackResource", e)
                val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                    executeRestRequest(modelResource = fallbackResource, apiKey = apiKey, prompt = prompt)
                }
                fallbackOut to stripModelsPrefix(fallbackResource)
            } else {
                throw e
            }
        } catch (e: GeminiHttpStatusException) {
            // Fail fast on 400/401/403 (auth/request errors); only try fallback model once on 503/504 overload
            val isOverload = e.statusCode == 503 || e.statusCode == 504
            if (!isOverload || !hasDistinctFallback) throw e
            Log.w(TAG, "Gemini REST ($primaryResource) returned HTTP ${e.statusCode}; trying $fallbackResource once", e)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                executeRestRequest(modelResource = fallbackResource, apiKey = apiKey, prompt = prompt)
            }
            fallbackOut to stripModelsPrefix(fallbackResource)
        } catch (e: IOException) {
            // On mobile DNS/socket/SSL failures, do NOT silently retry a second model (avoids double delay)
            val isTimeout = e is SocketTimeoutException
            if (!isTimeout || !hasDistinctFallback) throw e
            Log.w(TAG, "Gemini REST ($primaryResource) socket timeout; trying $fallbackResource once", e)
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                executeRestRequest(modelResource = fallbackResource, apiKey = apiKey, prompt = prompt)
            }
            fallbackOut to stripModelsPrefix(fallbackResource)
        }
    }

    private fun executeRestRequest(modelResource: String, apiKey: String, prompt: String): String {
        val normalizedResource = normalizeModelResource(modelResource)
        val endpoint = URL(
            "$GEMINI_API_V1BETA_BASE_URL/$normalizedResource:generateContent"
        )
        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = HTTP_CONNECT_TIMEOUT_MS
            readTimeout = HTTP_READ_TIMEOUT_MS
            useCaches = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            // Prevent hanging on stale keep-alive sockets after Wi-Fi -> 4G/VoLTE IP transitions
            setRequestProperty("Connection", "close")
            setRequestProperty("x-goog-api-key", apiKey)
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
                    put("maxOutputTokens", 2048)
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
            if (code == 404 || code == 429) {
                throw GeminiFreeTierQuotaOrNotFoundException(
                    statusCode = code,
                    message = "HTTP $code en Gemini API ($normalizedResource): ${body.take(180)}"
                )
            }
            if (code !in 200..299) {
                throw GeminiHttpStatusException(
                    statusCode = code,
                    modelResource = normalizedResource,
                    message = "HTTP $code en Gemini API ($normalizedResource): ${body.take(220)}"
                )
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

    private suspend fun runSecondaryFirebaseFallback(
        primaryName: String,
        fallbackName: String,
        prompt: String
    ): Pair<String, String> {
        return try {
            val fallbackOut = withTimeout(FALLBACK_TIMEOUT_MS) {
                streamJson(secondaryFallbackFirebaseModel, prompt)
            }
            fallbackOut to fallbackName
        } catch (ce: CancellationException) {
            throw ce
        } catch (fallbackErr: Exception) {
            if (isQuotaExceededError(fallbackErr)) {
                quotaCooldownUntilMs = System.currentTimeMillis() + QUOTA_COOLDOWN_MS
                throw GeminiFreeTierQuotaOrNotFoundException(
                    statusCode = 429,
                    message = "Límite de cuota gratuita en Firebase AI ($primaryName / $fallbackName).",
                    cause = fallbackErr
                )
            }
            if (isNotFoundError(fallbackErr)) {
                throw GeminiFreeTierQuotaOrNotFoundException(
                    statusCode = 404,
                    message = "Modelos no disponibles (404) en Firebase AI ($primaryName / $fallbackName).",
                    cause = fallbackErr
                )
            }
            throw fallbackErr
        }
    }

    private suspend fun classifyViaFirebaseAi(prompt: String): Pair<String, String> {
        val primaryName = activeSdkModelName()
        val fallbackName = stripModelsPrefix(FALLBACK_GEMINI_MODEL_RESOURCE)
        val hasDistinctFallback = !primaryName.equals(fallbackName, ignoreCase = true)

        return try {
            val output = withTimeout(PRIMARY_TIMEOUT_MS) {
                streamJson(primaryFirebaseModel, prompt)
            }
            output to primaryName
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (!hasDistinctFallback) throw e
            Log.w(TAG, "Firebase AI ($primaryName) timed out; falling back to $fallbackName", e)
            runSecondaryFirebaseFallback(primaryName, fallbackName, prompt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nivel gratuito: ante 429 (cuota), pasar directo a perfil offline sin reintentar agresivamente
            if (isQuotaExceededError(e)) {
                quotaCooldownUntilMs = System.currentTimeMillis() + QUOTA_COOLDOWN_MS
                throw GeminiFreeTierQuotaOrNotFoundException(
                    statusCode = 429,
                    message = "Límite de cuota gratuita en Firebase AI ($primaryName).",
                    cause = e
                )
            }
            if (isNotFoundError(e)) {
                if (hasDistinctFallback) {
                    Log.w(TAG, "Firebase AI ($primaryName) returned 404; falling back to $fallbackName", e)
                    return runSecondaryFirebaseFallback(primaryName, fallbackName, prompt)
                }
                throw GeminiFreeTierQuotaOrNotFoundException(
                    statusCode = 404,
                    message = "Modelo no disponible (404) en Firebase AI ($primaryName).",
                    cause = e
                )
            }
            if (!hasDistinctFallback || !isTransientOverloadOnly(e)) {
                Log.e(TAG, "Firebase AI error ($primaryName)", e)
                throw e
            }
            Log.w(TAG, "Transient Firebase AI overload on $primaryName; falling back to $fallbackName", e)
            runSecondaryFirebaseFallback(primaryName, fallbackName, prompt)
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

    companion object {
        const val GEMINI_API_V1BETA_BASE_URL: String = "https://generativelanguage.googleapis.com/v1beta"
        const val DEFAULT_GEMINI_MODEL_RESOURCE: String = "models/gemini-3.5-flash-lite"
        const val FALLBACK_GEMINI_MODEL_RESOURCE: String = "models/gemini-3.8-flash"

        fun normalizeModelResource(raw: String?): String {
            val cleaned = raw?.trim().orEmpty().trimStart('/')
            if (cleaned.isBlank()) return DEFAULT_GEMINI_MODEL_RESOURCE
            val lower = cleaned.lowercase()
            // Evita modelos retirados o de pago (Pro) para mantener compatibilidad con nivel gratuito
            if (lower.contains("2.5-flash") ||
                lower.contains("2.0-flash") ||
                lower.contains("1.5-") ||
                lower.contains("-pro")
            ) {
                return DEFAULT_GEMINI_MODEL_RESOURCE
            }
            return if (cleaned.startsWith("models/", ignoreCase = true)) {
                "models/${cleaned.substringAfter("/")}"
            } else {
                "models/$cleaned"
            }
        }

        fun stripModelsPrefix(modelResource: String): String =
            modelResource.trim().removePrefix("models/").ifBlank {
                DEFAULT_GEMINI_MODEL_RESOURCE.removePrefix("models/")
            }

        /**
         * Translates any network/API exception into a structured [AiNetworkDiagnostic]
         * separating network timeouts, DNS/socket failures, HTTP 401/403/404/429, and generic API errors.
         */
        fun classifyThrowableToDiagnostic(
            throwable: Throwable,
            nowMs: Long = System.currentTimeMillis()
        ): AiNetworkDiagnostic {
            val rootCause = generateSequence(throwable) { it.cause }.lastOrNull() ?: throwable
            val msg = (throwable.message ?: rootCause.message).orEmpty().trim()
            val lower = msg.lowercase()

            return when {
                throwable is GeminiFreeTierQuotaOrNotFoundException && throwable.statusCode == 429 ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.QUOTA_OR_RATE_LIMIT,
                        httpCode = 429,
                        summaryEs = "HTTP 429 · Límite de cuota gratuita Gemini",
                        detailMessage = msg.take(180).ifBlank { "Demasiadas peticiones (429). Perfil local aplicado sin cortar audio." },
                        updatedAtMs = nowMs
                    )

                throwable is GeminiFreeTierQuotaOrNotFoundException && throwable.statusCode == 404 ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.MODEL_NOT_FOUND,
                        httpCode = 404,
                        summaryEs = "HTTP 404 · Modelo Gemini no disponible",
                        detailMessage = msg.take(180).ifBlank { "El modelo configurado devolvió 404." },
                        updatedAtMs = nowMs
                    )

                throwable is GeminiHttpStatusException && (throwable.statusCode == 401 || throwable.statusCode == 403) ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.AUTH_ERROR,
                        httpCode = throwable.statusCode,
                        summaryEs = "HTTP ${throwable.statusCode} · Clave/permiso API rechazado",
                        detailMessage = msg.take(180),
                        updatedAtMs = nowMs
                    )

                throwable is GeminiHttpStatusException ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.API_ERROR,
                        httpCode = throwable.statusCode,
                        summaryEs = "HTTP ${throwable.statusCode} · Respuesta de error de Gemini API",
                        detailMessage = msg.take(180),
                        updatedAtMs = nowMs
                    )

                throwable is TimeoutCancellationException ||
                    rootCause is SocketTimeoutException ||
                    throwable is RequestTimeoutException ||
                    "timed out" in lower || "timeout" in lower ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.TIMEOUT,
                        httpCode = null,
                        summaryEs = "Timeout en red móvil (sin respuesta a tiempo)",
                        detailMessage = msg.take(180).ifBlank { "La consulta online excedió el tiempo de espera; DSP sigue activo." },
                        updatedAtMs = nowMs
                    )

                rootCause is UnknownHostException || "unable to resolve host" in lower || "dns" in lower ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.DNS_OR_SOCKET_ERROR,
                        httpCode = null,
                        summaryEs = "Error DNS en datos móviles (no se resolvió el servidor)",
                        detailMessage = msg.take(180).ifBlank { rootCause.javaClass.simpleName },
                        updatedAtMs = nowMs
                    )

                rootCause is ConnectException ||
                    rootCause is NoRouteToHostException ||
                    rootCause is SocketException ||
                    rootCause is SSLException ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.DNS_OR_SOCKET_ERROR,
                        httpCode = null,
                        summaryEs = "Error de conexión/TLS en red móvil (${rootCause.javaClass.simpleName})",
                        detailMessage = msg.take(180).ifBlank { "Interrupción temporal de red celular." },
                        updatedAtMs = nowMs
                    )

                AUTH_HTTP_STATUS_REGEX.containsMatchIn(lower) -> {
                    val code = AUTH_HTTP_STATUS_REGEX.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.AUTH_ERROR,
                        httpCode = code,
                        summaryEs = "HTTP ${code ?: 403} · Autorización API rechazada",
                        detailMessage = msg.take(180),
                        updatedAtMs = nowMs
                    )
                }

                QUOTA_HTTP_STATUS_REGEX.containsMatchIn(lower) ->
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.QUOTA_OR_RATE_LIMIT,
                        httpCode = 429,
                        summaryEs = "HTTP 429 · Límite de cuota Gemini",
                        detailMessage = msg.take(180),
                        updatedAtMs = nowMs
                    )

                else -> {
                    val extractedCode = GENERIC_HTTP_STATUS_REGEX.find(msg)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    AiNetworkDiagnostic(
                        status = AiNetworkStatus.API_ERROR,
                        httpCode = extractedCode,
                        summaryEs = if (extractedCode != null) {
                            "HTTP $extractedCode · Error en consulta IA Online"
                        } else {
                            "Error de API/Red (${rootCause.javaClass.simpleName})"
                        },
                        detailMessage = msg.take(180).ifBlank { "Sin respuesta del backend IA." },
                        updatedAtMs = nowMs
                    )
                }
            }
        }
    }
}
