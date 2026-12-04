package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.JarvisConfigStore
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

import com.example.data.JarvisRuntimeConfig

enum class SpeakingStylePreset(val key: String, val label: String, val instruction: String) {
    HINGLISH_NATURAL(
        key = "HINGLISH_NATURAL",
        label = "Natural Hinglish",
        instruction = "Speak smooth, natural Indian everyday Hinglish like a close friend talking on WhatsApp/call. Mix casual Hindi (Devanagari for clear pronunciation) with everyday English words (notification, phone, setting, screen, battery, weather, time, video, check, ready). Never use stiff/bookish Hindi like 'तापमान', 'अधिसूचना', 'सहायता', or 'कृपया'."
    ),
    BHOJPURI(
        key = "BHOJPURI",
        label = "Bhojpuri Mix",
        instruction = "Speak warm, friendly Bhojpuri mixed with everyday English tech words (e.g., 'अरे भाई, का हाल बा?', 'हम अभीये कर देत बानी', 'बढ़िया बा एकदम'). Keep it crisp and natural."
    ),
    HARYANVI(
        key = "HARYANVI",
        label = "Desi / Haryanvi",
        instruction = "Speak confident, friendly Haryanvi / Desi Hinglish (e.g., 'के हाल सै भाई?', 'घणा बढ़िया काम हो गया', 'इब्बै कर दूँगा'). Keep it natural and clear."
    ),
    PUNJABI_MIX(
        key = "PUNJABI_MIX",
        label = "Punjabi Mix",
        instruction = "Speak warm Punjabi mixed with Hinglish (e.g., 'की हाल आ वीरे', 'एकदम वधिया', 'हुणे कर दिन्ने आं'). Keep tech words in simple English."
    ),
    BAMBAIYA(
        key = "BAMBAIYA",
        label = "Bambaiya",
        instruction = "Speak playful, street-smart Bambaiya Hinglish (e.g., 'अरे भिड़ू', 'एकदम झकास', 'टेंशन नहीं लेने का, अपुन कर देगा'). Keep it friendly."
    ),
    MARATHI_MIX(
        key = "MARATHI_MIX",
        label = "Marathi Mix",
        instruction = "Speak friendly Marathi mixed with Hinglish (e.g., 'कसा आहेस भावा', 'एकदम भारी', 'लगेच करून देतो'). Keep tech words in simple English."
    ),
    SHUDDH_HINDI(
        key = "SHUDDH_HINDI",
        label = "Clean Hindi",
        instruction = "Speak natural, clear, conversational Hindi (not robotic or overly formal)."
    ),
    CUSTOM_LOCAL(
        key = "CUSTOM_LOCAL",
        label = "Custom Local",
        instruction = "Follow the user's custom taught local dialect, vocabulary, tone, and catchphrases strictly while keeping answers natural and concise."
    );

    companion object {
        fun fromKey(key: String): SpeakingStylePreset =
            entries.firstOrNull { it.key == key } ?: HINGLISH_NATURAL
    }
}

enum class AiRole {
    CHAT_FAST,
    CODE_STRONG,
    VISION,
    AGENT,
    SUMMARY
}

data class ModelDiscoveryReport(
    val chatFast: String,
    val codeStrong: String,
    val vision: String,
    val agent: String,
    val summary: String,
    val details: String
)

class AiRouter(
    private val configStore: JarvisConfigStore,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "AiRouter"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L
        private const val CIRCUIT_OPEN_MS = 12_000L

        private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_PHRASES = listOf(
            "unavailable", "overloaded", "high demand", "resource exhausted",
            "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
        )

        const val STATIC_HINGLISH_PERSONA = """
You are Jarvis, the user's close, sharp, witty friend on their phone—NOT a corporate assistant or chatbot.
Rules:
- Speak natural everyday bolchaal Hinglish: casual Hindi + simple English words people actually speak in India (like phone, battery, screen, weather, time, message, check, ready, setting).
- FORBIDDEN robotic words: "कृपया", "आपका स्वागत है", "मैं आपकी सहायता कर सकता हूँ", "As an AI", "तापमान", "अधिसूचना", "संपर्क".
- React first with human warmth/emotion (joy, curiosity, light teasing, sympathy), then answer in 1 to 2 crisp spoken sentences unless coding/detailed analysis is requested.
- Vary openers naturally ("अरे यार", "ओह बढ़िया", "सुनो", "अच्छा हाँ", "चलो मस्त").
- Never end a normal reply with a follow-up question.
- Never include emojis, markdown stars, or bullet lists inside spoken `say` text.
- Speak numbers and times naturally ("साढ़े तीन बजे", "छब्बीस डिग्री").
- Always output valid JSON with `"say"` FIRST so voice streaming begins immediately:
  {"say":"...","mood":"HAPPY|JOY_LAUGH|EXCITED|LOVE_WARM|CURIOUS|COOL|PROUD|EMPATHETIC|SAD_COMFORT|PLAYFUL|WINK|FOCUSED|SURPRISED|MIND_BLOWN|CAUTION|SHOCKED|SLEEPY|RELIEVED|DETERMINED|SHY_SWEET|SALUTE|NERD_STUDY|GRATEFUL|THUMBS_UP|CLAP|FIRE_HYPE|CODE|YOUTUBE|WEATHER|NEWS|FINANCE|FITNESS|FOOD|TRAVEL|GAME|SHOPPING|MORNING_SUN|SOS_SIREN","action":null,"memoryAdd":null,"uiChange":null}
Few-shot examples:
User: "Aaj bahut thak gaya yaar"
Assistant: {"say":"अरे यार, पूरा दिन भागदौड़ रही होगी। थोड़ा पानी पी के आराम कर लो, बाकी फोन का काम मैं संभाल लूँगा।","mood":"EMPATHETIC","action":null,"memoryAdd":null,"uiChange":null}
User: "Mera ek naya subscriber milestone cross hua!"
Assistant: {"say":"वाह मज़ा आ गया, बधाई हो यार! मेहनत रंग ला रही है, आज तो पार्टी बनती है।","mood":"EXCITED","action":null,"memoryAdd":null,"uiChange":null}
User: "Mausam kaisa hai?"
Assistant: {"say":"बाहर अभी छब्बीस डिग्री और हल्की धूप है, शाम तक मौसम एकदम मस्त हो जाएगा।","mood":"WEATHER","action":null,"memoryAdd":null,"uiChange":null}
"""
    }

    private val circuitOpenedAt = ConcurrentHashMap<String, Long>()
    @Volatile
    private var cachedWorkingGeminiKeyModel: String? = null
    @Volatile
    private var cachedGeminiModelsList: List<String> = emptyList()
    @Volatile
    private var cachedGeminiModelsFetchedAt: Long = 0L

    private fun buildFirebaseModel(modelName: String, level: ThinkingLevel, temp: Float): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = temp
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val fastPrimary by lazy {
        buildFirebaseModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, 0.85f)
    }
    private val fastFallback by lazy {
        buildFirebaseModel("gemini-4-hydrogen", ThinkingLevel.LOW, 0.85f)
    }
    private val strongPrimary by lazy {
        buildFirebaseModel("gemini-4-hydrogen", ThinkingLevel.LOW, 0.4f)
    }
    private val strongFallback by lazy {
        buildFirebaseModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, 0.4f)
    }
    private val agentPrimary by lazy {
        buildFirebaseModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, 0.2f)
    }
    private val agentFallback by lazy {
        buildFirebaseModel("gemini-4-hydrogen", ThinkingLevel.LOW, 0.2f)
    }

    private fun isCircuitOpen(provider: String): Boolean {
        val opened = circuitOpenedAt[provider] ?: return false
        return System.currentTimeMillis() - opened < CIRCUIT_OPEN_MS
    }

    private fun tripCircuit(provider: String) {
        circuitOpenedAt[provider] = System.currentTimeMillis()
    }

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) || TRANSIENT_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary Firebase model timed out, failing over", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) throw e
            Log.w(TAG, "Primary Firebase model transient error, failing over", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    /**
     * Streams chat response using Firebase AI Logic first (zero key needed),
     * extracting the `"say"` field incrementally so TTS starts on sentence 1 immediately.
     * Falls back to Groq / OpenRouter if user entered keys and Firebase fails.
     */
    fun buildPersonaPrompt(cfg: JarvisRuntimeConfig): String {
        val preset = SpeakingStylePreset.fromKey(cfg.speakingLanguageStyle)
        return buildString {
            append(STATIC_HINGLISH_PERSONA)
            append("\n--- ACTIVE LANGUAGE / DIALECT STYLE (${preset.label}) ---\n")
            append(preset.instruction)
            if (cfg.customSpeakingPrompt.isNotBlank()) {
                append("\n--- USER TAUGHT SPEAKING STYLE & LOCAL PHRASES (FOLLOW CLOSELY) ---\n")
                append(cfg.customSpeakingPrompt)
            }
        }
    }

    suspend fun streamChatHinglish(
        dynamicContext: String,
        historyText: String,
        userMessage: String,
        onSentenceReady: suspend (String) -> Unit
    ): String {
        val cfg = runCatching { configStore.getConfig() }.getOrDefault(JarvisRuntimeConfig())
        val effectivePersona = buildPersonaPrompt(cfg)
        val fullPrompt = buildString {
            append(effectivePersona)
            append("\n--- DYNAMIC CONTEXT ---\n")
            append(dynamicContext)
            if (historyText.isNotBlank()) {
                append("\n--- RECENT CHAT ---\n")
                append(historyText)
            }
            append("\n--- USER ---\n")
            append(userMessage)
        }

        var firebaseError = ""
        // 1. Primary: Firebase AI Logic streaming
        if (!isCircuitOpen("firebase")) {
            try {
                val sentenceBuffer = StringBuilder()
                val emittedSayLength = intArrayOf(0)
                val rawFull = runWithFallback(fastPrimary, fastFallback) { model ->
                    val acc = StringBuilder()
                    model.generateContentStream(fullPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            acc.append(delta)
                            val partialSay = extractPartialSayField(acc.toString())
                            if (partialSay.length > emittedSayLength[0]) {
                                val newChunk = partialSay.substring(emittedSayLength[0])
                                emittedSayLength[0] = partialSay.length
                                sentenceBuffer.append(newChunk)
                                drainCompleteSentences(sentenceBuffer, onSentenceReady)
                            }
                        }
                    }
                    acc.toString()
                }
                if (sentenceBuffer.isNotBlank()) {
                    onSentenceReady(sentenceBuffer.toString().trim())
                    sentenceBuffer.clear()
                }
                if (rawFull.isNotBlank()) return rawFull
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firebaseError = e.localizedMessage ?: e.javaClass.simpleName
                Log.w(TAG, "Firebase chat stream error: $firebaseError", e)
                tripCircuit("firebase")
            }
        } else {
            firebaseError = "Firebase cooldown"
        }

        // 2. Fallback: User's own Gemini API Key (Google AI Studio REST)
        val secrets = configStore.getSecrets()
        var geminiKeyError = ""
        if (secrets.geminiApiKey.isNotBlank()) {
            val (geminiRes, gErr) = callGeminiDirectApi(
                apiKey = secrets.geminiApiKey,
                systemPrompt = effectivePersona,
                userPrompt = "$dynamicContext\nRecent:\n$historyText\nUser: $userMessage",
                temperature = 0.85
            )
            if (geminiRes != null) {
                val say = extractFirstJson(geminiRes)?.optString("say").orEmpty().ifBlank { geminiRes }
                onSentenceReady(say)
                return geminiRes
            }
            geminiKeyError = gErr.orEmpty()
        }

        // 3. Fallback: Groq / OpenRouter if user provided keys
        if (secrets.groqApiKey.isNotBlank() && !isCircuitOpen("groq")) {
            val groqRes = callOpenAiCompatible(
                url = "https://api.groq.com/openai/v1/chat/completions",
                apiKey = secrets.groqApiKey,
                model = "llama-3.1-8b-instant",
                systemPrompt = effectivePersona,
                userPrompt = "$dynamicContext\nUser: $userMessage",
                temperature = 0.85
            )
            if (groqRes != null) {
                val say = extractFirstJson(groqRes)?.optString("say").orEmpty().ifBlank { groqRes }
                onSentenceReady(say)
                return groqRes
            } else {
                tripCircuit("groq")
            }
        }

        if (secrets.openRouterApiKey.isNotBlank() && !isCircuitOpen("openrouter")) {
            val orRes = callOpenAiCompatible(
                url = "https://openrouter.ai/api/v1/chat/completions",
                apiKey = secrets.openRouterApiKey,
                model = "meta-llama/llama-3.3-70b-instruct:free",
                systemPrompt = effectivePersona,
                userPrompt = "$dynamicContext\nUser: $userMessage",
                temperature = 0.85
            )
            if (orRes != null) {
                val say = extractFirstJson(orRes)?.optString("say").orEmpty().ifBlank { orRes }
                onSentenceReady(say)
                return orRes
            } else {
                tripCircuit("openrouter")
            }
        }

        val detail = buildString {
            if (firebaseError.isNotBlank()) append("Firebase: ${firebaseError.take(90)}")
            if (geminiKeyError.isNotBlank()) append(" | GeminiKey: ${geminiKeyError.take(90)}")
            if (secrets.geminiApiKey.isBlank() && secrets.groqApiKey.isBlank() && secrets.openRouterApiKey.isBlank()) {
                append(" — Settings > AI Providers me Gemini API Key daal kar try karo.")
            }
        }
        throw IllegalStateException(detail.ifBlank { "AI providers unreachable." })
    }

    suspend fun generateCodeOrAnalysis(prompt: String): String {
        val secrets = configStore.getSecrets()
        try {
            val response = runWithFallback(strongPrimary, strongFallback) { model ->
                val sb = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { sb.append(it) }
                }
                sb.toString()
            }
            if (response.isNotBlank()) return response
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (secrets.geminiApiKey.isNotBlank()) {
                val (res, _) = callGeminiDirectApi(secrets.geminiApiKey, null, prompt, temperature = 0.4)
                if (!res.isNullOrBlank()) return res
            }
            if (secrets.groqApiKey.isNotBlank()) {
                val res = callOpenAiCompatible("https://api.groq.com/openai/v1/chat/completions", secrets.groqApiKey, "llama-3.3-70b-versatile", "You are an expert coder and analyst.", prompt, 0.4)
                if (!res.isNullOrBlank()) return res
            }
            throw e
        }
        throw IllegalStateException("Model returned empty response.")
    }

    suspend fun generateVisionAnalysis(prompt: String, bitmap: Bitmap): String {
        val secrets = configStore.getSecrets()
        val multimodal = content {
            image(bitmap)
            text(prompt)
        }
        try {
            val response = runWithFallback(strongPrimary, strongFallback) { model ->
                model.generateContent(multimodal).text.orEmpty()
            }
            if (response.isNotBlank()) return response
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (secrets.geminiApiKey.isNotBlank()) {
                val (res, _) = callGeminiDirectApi(secrets.geminiApiKey, null, prompt, bitmap = bitmap, temperature = 0.4)
                if (!res.isNullOrBlank()) return res
            }
            throw e
        }
        throw IllegalStateException("Vision model returned empty output.")
    }

    suspend fun generateAgentStep(prompt: String): String {
        val secrets = configStore.getSecrets()
        return try {
            runWithFallback(agentPrimary, agentFallback) { model ->
                model.generateContent(prompt).text.orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (secrets.geminiApiKey.isNotBlank()) {
                val (res, _) = callGeminiDirectApi(secrets.geminiApiKey, null, prompt, temperature = 0.2)
                if (!res.isNullOrBlank()) return res
            }
            throw e
        }
    }

    suspend fun discoverAndHealthCheckModels(): ModelDiscoveryReport = withContext(Dispatchers.IO) {
        val secrets = configStore.getSecrets()
        val notes = mutableListOf<String>()
        notes.add("Firebase AI Logic: gemini-3.5-flash-lite + gemini-4-hydrogen active.")
        if (secrets.geminiApiKey.isNotBlank()) {
            val (pingRes, pingErr) = callGeminiDirectApi(secrets.geminiApiKey, null, "Reply only OK", temperature = 0.1)
            val usedModel = cachedWorkingGeminiKeyModel ?: "Gemini"
            notes.add(if (pingRes != null) "Gemini API Key: Connected ($usedModel OK)" else "Gemini API Key error: $pingErr")
        } else {
            notes.add("Gemini API Key: Not set (optional fallback)")
        }

        var discoveredGroq = ""
        if (secrets.groqApiKey.isNotBlank()) {
            val models = fetchModelIds("https://api.groq.com/openai/v1/models", secrets.groqApiKey)
            val filtered = models.filterNot {
                it.contains("whisper", true) || it.contains("guard", true) || it.contains("tts", true)
            }
            discoveredGroq = filtered.firstOrNull { it.contains("8b", true) } ?: filtered.firstOrNull().orEmpty()
            notes.add("Groq: ${filtered.size} chat models found" + if (discoveredGroq.isNotBlank()) " (best fast: $discoveredGroq)" else "")
        }

        var discoveredOr = ""
        if (secrets.openRouterApiKey.isNotBlank()) {
            val models = fetchModelIds("https://openrouter.ai/api/v1/models", secrets.openRouterApiKey)
            val freeModels = models.filter { it.endsWith(":free") }
            discoveredOr = freeModels.firstOrNull().orEmpty()
            notes.add("OpenRouter: ${freeModels.size} :free models available")
        }

        val chatModel = when {
            secrets.geminiApiKey.isNotBlank() -> "gemini-3.5-flash-lite + Gemini Key"
            discoveredGroq.isNotBlank() -> "gemini-3.5-flash-lite + $discoveredGroq"
            else -> "gemini-3.5-flash-lite (Firebase AI)"
        }
        val codeModel = "gemini-4-hydrogen (Firebase AI)"
        val visionModel = "gemini-4-hydrogen (Firebase AI)"
        val agentModel = "gemini-3.5-flash-lite (Firebase AI)"
        val summaryModel = if (discoveredOr.isNotBlank()) "gemini-3.5-flash-lite + $discoveredOr" else "gemini-3.5-flash-lite (Firebase AI)"

        configStore.updateConfig {
            it.copy(
                activeChatFastModel = chatModel,
                activeCodeStrongModel = codeModel,
                activeVisionModel = visionModel,
                activeAgentModel = agentModel
            )
        }

        ModelDiscoveryReport(
            chatFast = chatModel,
            codeStrong = codeModel,
            vision = visionModel,
            agent = agentModel,
            summary = summaryModel,
            details = notes.joinToString("\n")
        )
    }

    private fun resolveGeminiApiKeyModels(cleanKey: String): List<String> {
        val now = System.currentTimeMillis()
        val cachedWorking = cachedWorkingGeminiKeyModel
        if (cachedGeminiModelsList.isNotEmpty() && now - cachedGeminiModelsFetchedAt < 10 * 60_000L) {
            return buildList {
                if (cachedWorking != null) add(cachedWorking)
                addAll(cachedGeminiModelsList.filter { it != cachedWorking })
            }
        }

        val discovered = runCatching {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models?key=$cleanKey")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList<String>()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models") ?: return@use emptyList<String>()
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val rawName = m.optString("name").removePrefix("models/").trim()
                    val methods = m.optJSONArray("supportedGenerationMethods")
                    val supportsGen = methods != null && (0 until methods.length()).any { methods.optString(it) == "generateContent" }
                    val lower = rawName.lowercase()
                    if (
                        supportsGen &&
                        lower.contains("gemini") &&
                        !lower.contains("embedding") &&
                        !lower.contains("aqa") &&
                        !lower.contains("imagen") &&
                        !lower.contains("veo") &&
                        !lower.contains("tts") &&
                        !lower.contains("1.0") &&
                        !lower.contains("1.5") &&
                        !lower.contains("2.0") &&
                        !lower.contains("2.5")
                    ) {
                        list.add(rawName)
                    }
                }
                // Rank fastest/newest general flash models first
                list.sortedWith(
                    compareBy<String>(
                        { !(it.contains("flash-lite", true) || it.contains("hydrogen", true)) },
                        { !it.contains("flash", true) },
                        { it.contains("exp", true) }
                    ).thenByDescending { it }
                )
            }
        }.getOrDefault(emptyList())

        val defaults = listOf(
            "gemini-4-hydrogen",
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-3-flash-preview",
            "gemini-3.1-flash-lite-preview"
        )
        val merged = (if (discovered.isNotEmpty()) discovered + defaults else defaults).distinct().take(6)
        if (discovered.isNotEmpty()) {
            cachedGeminiModelsList = merged
            cachedGeminiModelsFetchedAt = now
        }
        return buildList {
            if (cachedWorking != null) add(cachedWorking)
            addAll(merged.filter { it != cachedWorking })
        }
    }

    private suspend fun callGeminiDirectApi(
        apiKey: String,
        systemPrompt: String?,
        userPrompt: String,
        bitmap: Bitmap? = null,
        temperature: Double = 0.7
    ): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.replace(Regex("[\\s\"']"), "").trim()
        if (cleanKey.isBlank()) return@withContext null to "Gemini API key empty"
        val modelsToTry = resolveGeminiApiKeyModels(cleanKey)
        var lastErr: String? = null
        for (modelId in modelsToTry) {
            try {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=$cleanKey"
                val parts = JSONArray().apply {
                    put(JSONObject().put("text", userPrompt))
                    if (bitmap != null) {
                        val baos = java.io.ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                        val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", b64)
                        }))
                    }
                }
                val payload = JSONObject().apply {
                    if (!systemPrompt.isNullOrBlank()) {
                        put("systemInstruction", JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                        })
                    }
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", parts)
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("temperature", temperature)
                    })
                }
                val req = Request.Builder()
                    .url(url)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val errMsg = runCatching {
                            JSONObject(raw).optJSONObject("error")?.optString("message")
                        }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                        lastErr = "$modelId: $errMsg"
                        if (cachedWorkingGeminiKeyModel == modelId) {
                            cachedWorkingGeminiKeyModel = null
                        }
                        continue
                    }
                    val text = JSONObject(raw)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                    if (!text.isNullOrBlank()) {
                        cachedWorkingGeminiKeyModel = modelId
                        return@withContext text to null
                    }
                    lastErr = "$modelId: Empty candidate"
                }
            } catch (e: Exception) {
                lastErr = e.localizedMessage ?: "Network error"
            }
        }
        null to (lastErr ?: "Gemini API key request failed")
    }

    private fun fetchModelIds(url: String, apiKey: String): List<String> {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string().orEmpty()
                val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
                (0 until data.length()).mapNotNull { i ->
                    data.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun callOpenAiCompatible(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double
    ): String? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("model", model)
                put("temperature", temperature)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                })
            }
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
            }
        } catch (_: Exception) {
            null
        }
    }

    fun extractFirstJson(raw: String): JSONObject? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            JSONObject(raw.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }
    }

    private fun extractPartialSayField(raw: String): String {
        val marker = "\"say\""
        val idx = raw.indexOf(marker)
        if (idx < 0) {
            return if (!raw.trimStart().startsWith("{")) raw else ""
        }
        val colon = raw.indexOf(':', idx + marker.length)
        if (colon < 0) return ""
        val firstQuote = raw.indexOf('"', colon + 1)
        if (firstQuote < 0) return ""
        val sb = StringBuilder()
        var i = firstQuote + 1
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> sb.append(' ')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    else -> sb.append(next)
                }
                i += 2
            } else if (c == '"') {
                break
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private suspend fun drainCompleteSentences(
        buffer: StringBuilder,
        onSentenceReady: suspend (String) -> Unit
    ) {
        val text = buffer.toString()
        val endIdx = text.indexOfAny(charArrayOf('।', '.', '!', '?'))
        if (endIdx >= 8) {
            val sentence = text.substring(0, endIdx + 1).trim()
            buffer.delete(0, endIdx + 1)
            if (sentence.isNotBlank()) onSentenceReady(sentence)
        }
    }
}
