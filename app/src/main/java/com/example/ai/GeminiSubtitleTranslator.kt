package com.example.ai

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Translates an entire list of TimedSubtitleCue items in ONE Gemini request via Firebase AI Logic.
 * Only translates into English, Turkish, or Arabic, while passing the full movie/show title for
 * accurate contextual translation and strictly preserving every original microsecond timestamp.
 */
object GeminiSubtitleTranslator {
    private const val TAG = "GeminiSubTranslator"
    private const val PRIMARY_MODEL = "gemini-3.5-flash-lite"
    private const val FALLBACK_MODEL = "gemini-3.8-flash"
    private const val REQUEST_TIMEOUT_MS = 60_000L

    private val translationCache = object : LinkedHashMap<String, List<TimedSubtitleCue>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<TimedSubtitleCue>>?): Boolean {
            return size > 12
        }
    }

    fun getCachedTranslation(streamKey: String, language: AiSubtitleLanguage): List<TimedSubtitleCue>? {
        synchronized(translationCache) {
            return translationCache["$streamKey|${language.isoCode}"]
        }
    }

    fun cacheTranslation(streamKey: String, language: AiSubtitleLanguage, cues: List<TimedSubtitleCue>) {
        synchronized(translationCache) {
            translationCache["$streamKey|${language.isoCode}"] = cues
        }
    }

    suspend fun translateAllInOneRequest(
        streamKey: String,
        movieOrShowTitle: String,
        targetLanguage: AiSubtitleLanguage,
        cues: List<TimedSubtitleCue>
    ): List<TimedSubtitleCue> = withContext(Dispatchers.IO) {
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

        val rawResponse = try {
            executeGeminiCall(PRIMARY_MODEL, promptText)
        } catch (primaryErr: Throwable) {
            Log.w(TAG, "Primary model ($PRIMARY_MODEL) failed (${primaryErr.message}), trying fallback ($FALLBACK_MODEL)")
            executeGeminiCall(FALLBACK_MODEL, promptText)
        }

        val translated = applyTranslatedPayload(reindexed, rawResponse)
        cacheTranslation(streamKey, targetLanguage, translated)
        translated
    }

    private suspend fun executeGeminiCall(modelName: String, promptText: String): String {
        val responseSchema = Schema.obj(
            mapOf(
                "translations" to Schema.array(
                    Schema.obj(
                        mapOf(
                            "id" to Schema.integer("Exact cue id matching the input array"),
                            "text" to Schema.string("Natural translated subtitle text preserving line breaks")
                        )
                    ),
                    description = "All translated cues in exact 1-to-1 id correspondence"
                )
            )
        )

        val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0.2f
                responseMimeType = "application/json"
                this.responseSchema = responseSchema
            },
            systemInstruction = content {
                text(
                    "You are an expert audiovisual subtitle translator for films and TV series. " +
                        "You translate only into English, Turkish, or Arabic. " +
                        "Preserve exact cue IDs 1-to-1, never merge, skip, or reorder cues, " +
                        "and keep natural dialogue flow, character names, and line breaks."
                )
            }
        )

        val response = withTimeout(REQUEST_TIMEOUT_MS) {
            model.generateContent(promptText)
        }
        val text = response.text?.trim()
        if (text.isNullOrEmpty()) {
            throw IllegalStateException("Empty translation response from Gemini")
        }
        return text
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
