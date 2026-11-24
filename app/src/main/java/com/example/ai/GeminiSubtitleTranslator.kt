package com.example.ai

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import com.example.player.FastDns
import java.util.concurrent.TimeUnit

/**
 * Translates an entire list of TimedSubtitleCue items in ONE Google AI Studio Gemini request
 * using the `gemini-3.1-flash-lite` model and the user's saved Gemini API key from Settings.
 *
 * - Supports ONLY English, Turkish, or Arabic.
 * - Passes the full movie/series title so Gemini understands context, character names, and tone.
 * - Never sends or alters timestamps; maps translated lines back 1-to-1 by cue `id` onto exact original `startUs`/`endUs`.
 */
object GeminiSubtitleTranslator {
    private const val TAG = "GeminiSubTranslator"
    const val MODEL_ID = "gemini-3.1-flash-lite"
    const val DEFAULT_GENERATE_URL =
        "https://generativelanguage.googleapis.com/v1beta/models/$MODEL_ID:generateContent"
    private const val REQUEST_TIMEOUT_MS = 90_000L
    private const val TEST_TIMEOUT_MS = 20_000L
    private const val MAX_OUTPUT_TOKENS = 65_536
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val sharedHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(FastDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val translationCache = object : LinkedHashMap<String, List<TimedSubtitleCue>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<TimedSubtitleCue>>?): Boolean {
            return size > 12
        }
    }

    fun clearCache() {
        synchronized(translationCache) {
            translationCache.clear()
        }
    }

    fun getCachedTranslation(streamKey: String, language: AiSubtitleLanguage): List<TimedSubtitleCue>? {
        synchronized(translationCache) {
            return translationCache["$streamKey|$MODEL_ID|${language.isoCode}"]
        }
    }

    fun cacheTranslation(streamKey: String, language: AiSubtitleLanguage, cues: List<TimedSubtitleCue>) {
        synchronized(translationCache) {
            translationCache["$streamKey|$MODEL_ID|${language.isoCode}"] = cues
        }
    }

    /**
     * Real live connectivity & key validation against Google AI Studio `gemini-3.1-flash-lite`.
     */
    suspend fun testApiKey(
        apiKey: String,
        endpointOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Please enter a Gemini API key first."))
        }

        try {
            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK")))
                        }
                    )
                )
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("temperature", 0.0)
                        put("maxOutputTokens", 12)
                    }
                )
            }

            val endpoint = endpointOverride ?: DEFAULT_GENERATE_URL
            val text = withTimeout(TEST_TIMEOUT_MS) {
                executeRestRequest(
                    endpoint = endpoint,
                    apiKey = cleanKey,
                    bodyJson = payload.toString()
                )
            }
            Result.success("Connected ($MODEL_ID): ${text.take(40)}")
        } catch (t: Throwable) {
            Log.w(TAG, "Gemini API key test failed: ${t.message}")
            Result.failure(t)
        }
    }

    suspend fun translateAllInOneRequest(
        apiKey: String,
        streamKey: String,
        movieOrShowTitle: String,
        targetLanguage: AiSubtitleLanguage,
        cues: List<TimedSubtitleCue>,
        endpointOverride: String? = null
    ): List<TimedSubtitleCue> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("Please add and save your Gemini API key in Settings first.")
        }
        if (cues.isEmpty()) return@withContext emptyList()

        val reindexed = SubtitleExtractor.reindexCues(cues)
        val cached = getCachedTranslation(streamKey, targetLanguage)
        if (cached != null && cached.size == reindexed.size) {
            return@withContext cached
        }

        val promptText = buildSingleRequestPrompt(
            movieOrShowTitle = movieOrShowTitle,
            targetLanguage = targetLanguage,
            cues = reindexed
        )
        val requestBodyJson = buildGenerateRequestBody(promptText)
        val endpoint = endpointOverride ?: DEFAULT_GENERATE_URL

        val rawResponse = withTimeout(REQUEST_TIMEOUT_MS) {
            executeRestRequest(
                endpoint = endpoint,
                apiKey = cleanKey,
                bodyJson = requestBodyJson
            )
        }

        val translated = applyTranslatedPayload(reindexed, rawResponse)
        cacheTranslation(streamKey, targetLanguage, translated)
        translated
    }

    internal fun buildGenerateRequestBody(promptText: String): String {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(
                JSONObject().put(
                    "text",
                    "You are an expert audiovisual subtitle translator for films and TV series. " +
                        "You translate ONLY into English, Turkish, or Arabic. " +
                        "Use your knowledge of the given movie or series title to keep character names, idioms, " +
                        "and tone accurate. Preserve exact cue IDs 1-to-1, never merge, skip, or reorder cues, " +
                        "and preserve natural line breaks."
                )
            )
        )

        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", promptText)))
            }
        )

        val responseSchema = JSONObject().apply {
            put("type", "OBJECT")
            put(
                "properties",
                JSONObject().put(
                    "translations",
                    JSONObject().apply {
                        put("type", "ARRAY")
                        put(
                            "items",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put("id", JSONObject().put("type", "INTEGER"))
                                        put("text", JSONObject().put("type", "STRING"))
                                    }
                                )
                                put("required", JSONArray().put("id").put("text"))
                            }
                        )
                    }
                )
            )
            put("required", JSONArray().put("translations"))
        }

        val generationConfig = JSONObject().apply {
            put("temperature", 0.2)
            put("maxOutputTokens", MAX_OUTPUT_TOKENS)
            put("responseMimeType", "application/json")
            put("responseSchema", responseSchema)
        }

        return JSONObject().apply {
            put("systemInstruction", systemInstruction)
            put("contents", contents)
            put("generationConfig", generationConfig)
        }.toString()
    }

    private fun executeRestRequest(
        endpoint: String,
        apiKey: String,
        bodyJson: String
    ): String {
        val request = Request.Builder()
            .url(endpoint)
            .addHeader("Content-Type", "application/json")
            .addHeader("x-goog-api-key", apiKey)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        sharedHttpClient.newCall(request).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val apiError = parseApiErrorMessage(rawBody, resp.code)
                throw IllegalStateException(apiError)
            }
            return extractCandidateText(rawBody)
        }
    }

    internal fun extractCandidateText(rawBody: String): String {
        val root = JSONObject(rawBody)
        val candidates = root.optJSONArray("candidates")
            ?: throw IllegalStateException("Gemini returned no candidates.")
        if (candidates.length() == 0) {
            throw IllegalStateException("Gemini returned an empty candidate list.")
        }
        val first = candidates.getJSONObject(0)
        val content = first.optJSONObject("content")
        val parts = content?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                if (t.isNotEmpty()) sb.append(t)
            }
        }
        val result = sb.toString().trim()
        if (result.isEmpty()) {
            val finishReason = first.optString("finishReason", "EMPTY")
            throw IllegalStateException("Gemini returned no text ($finishReason).")
        }
        return result
    }

    internal fun parseApiErrorMessage(rawBody: String, httpCode: Int): String {
        val parsedMsg = runCatching {
            val errObj = JSONObject(rawBody).optJSONObject("error")
            errObj?.optString("message", "")?.takeIf { it.isNotBlank() }
        }.getOrNull()
        return parsedMsg ?: "Gemini API error (HTTP $httpCode)"
    }

    fun buildSingleRequestPrompt(
        movieOrShowTitle: String,
        targetLanguage: AiSubtitleLanguage,
        cues: List<TimedSubtitleCue>
    ): String {
        val payloadArray = JSONArray()
        for (cue in cues) {
            payloadArray.put(
                JSONObject().apply {
                    put("id", cue.index)
                    put("text", cue.text)
                }
            )
        }

        val cleanTitle = movieOrShowTitle.trim().ifEmpty { "Unknown Movie or Series" }
        return buildString {
            appendLine("Movie / Series Full Title: \"$cleanTitle\"")
            appendLine("Target Language: ${targetLanguage.displayName}")
            appendLine(
                "Task: Translate EVERY subtitle entry below into natural ${targetLanguage.displayName} " +
                    "appropriate for \"$cleanTitle\". Keep every id exact, do NOT merge or split items, " +
                    "do NOT include timestamps, and return JSON matching {\"translations\":[{\"id\":0,\"text\":\"...\"}]}."
            )
            appendLine("Subtitles JSON:")
            append(payloadArray.toString())
        }
    }

    /**
     * Maps translated strings back onto the exact original startUs and endUs timings.
     * Any cue missing from the model output falls back cleanly to its original text without shifting timings.
     */
    fun applyTranslatedPayload(
        originalCues: List<TimedSubtitleCue>,
        jsonResponseText: String
    ): List<TimedSubtitleCue> {
        val cleanJson = jsonResponseText
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val translatedById = HashMap<Int, String>(originalCues.size)
        val root = JSONObject(cleanJson)
        val arr = root.optJSONArray("translations") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.has("id")) continue
            val id = obj.optInt("id", -1)
            val text = obj.optString("text", "").trim()
            if (id >= 0 && text.isNotEmpty()) {
                translatedById[id] = text
            }
        }

        return originalCues.map { orig ->
            orig.copy(
                text = translatedById[orig.index] ?: orig.text
            )
        }
    }
}
