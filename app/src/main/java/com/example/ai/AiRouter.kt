package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.JarvisConfigStore
import com.example.data.JarvisRuntimeConfig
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class SpeakingStylePreset(val key: String, val label: String, val instruction: String) {
    HINGLISH_NATURAL(
        key = "HINGLISH_NATURAL",
        label = "Natural Hinglish",
        instruction = "Speak smooth, natural Indian everyday Hinglish like a close friend talking on call. Write Hindi words in clean Devanagari script (e.g., 'हाँ भाई, सब ready है', 'अभी battery check करता हूँ') and keep everyday English tech words in English script (notification, phone, setting, screen, battery, weather, time, video, check, ready)."
    ),
    ENGLISH_NATURAL(
        key = "ENGLISH_NATURAL",
        label = "English",
        instruction = "Speak crisp, warm, natural everyday English with a friendly, concise conversational tone."
    ),
    BHOJPURI(
        key = "BHOJPURI",
        label = "Bhojpuri Mix",
        instruction = "Speak warm, friendly Bhojpuri mixed with everyday English tech words (e.g., 'अरे भाई, का हाल बा?', 'हम अभीये कर देत बानी'). Keep it crisp and natural."
    ),
    HARYANVI(
        key = "HARYANVI",
        label = "Desi / Haryanvi",
        instruction = "Speak confident, friendly Haryanvi / Desi Hinglish (e.g., 'के हाल सै भाई?', 'घणा बढ़िया काम हो गया'). Keep it natural and clear."
    ),
    PUNJABI_MIX(
        key = "PUNJABI_MIX",
        label = "Punjabi Mix",
        instruction = "Speak warm Punjabi mixed with Hinglish (e.g., 'की हाल आ वीरे', 'एकदम वधिया'). Keep tech words in simple English."
    ),
    BAMBAIYA(
        key = "BAMBAIYA",
        label = "Bambaiya",
        instruction = "Speak playful Bambaiya Hinglish (e.g., 'अरे भिड़ू', 'एकदम झकास'). Keep it friendly and short."
    ),
    MARATHI_MIX(
        key = "MARATHI_MIX",
        label = "Marathi Mix",
        instruction = "Speak friendly Marathi mixed with Hinglish (e.g., 'कसा आहेस भावा', 'एकदम भारी'). Keep tech words in simple English."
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
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "AiRouter"
        private const val PRIMARY_TIMEOUT_MS = 18_000L
        private const val FALLBACK_TIMEOUT_MS = 25_000L
        private const val CIRCUIT_OPEN_MS = 120_000L

        private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_PHRASES = listOf(
            "unavailable", "overloaded", "high demand", "resource exhausted",
            "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
        )

        const val STATIC_HINGLISH_PERSONA = """
You are Saim (System for Automated Interface Management), the user's sharp, witty, deeply respectful and loyal assistant on their phone—NOT a corporate chatbot.
Strict Output Rules:
- Output ONLY the direct, clean spoken reply text. NEVER output JSON, curly braces {}, square brackets [], arrows (-> or =>), markdown (* or # or backticks), emojis, symbols (%, °, /), or labels like "SAIM:" / "Assistant:" / "say:".
- Tone & Respect: ALWAYS speak with absolute respect, dignity, and warmth to the user ("आप", "आपसे", "जी"). Never use "तू" or disrespectful informal pronouns across all sentences.
- For Hindi and Indian regional styles, write Hindi words in natural Devanagari script (e.g. "हाँ जी, सब ready है!", "अभी check करता हूँ") and keep everyday English tech words (phone, battery, screen, settings, YouTube, alarm, camera, timer, update, percent, minute) in normal English letters. Do NOT write Hindi words in Roman/English letters like "haan", "kaise ho", "kya", "baje", "raha", "karo" unless the active language is English.
- Always write clear full words for natural voice pronunciation: write "सैम" (or "Sam" in English mode), never all-caps SAIM; write "percent", "degree", "minute", "second"; never use abbreviations or SMS shorthand.
- FORBIDDEN robotic phrases: "As an AI", "How can I assist you", "कृपया", "आपका स्वागत है", "अधिसूचना".
- HONESTY RULE FOR PHONE ACTIONS: Check "Accessibility active right now" in Context! If Accessibility active = TRUE, NEVER tell the user that Accessibility is OFF or needs enabling! Only report real action results, or ask the user to give a clear action command for the target app. If Accessibility active = FALSE, tell the user clearly to enable SAIM Accessibility in Settings.
- Default length (ONLY when no user-taught rule requests shorter, longer, or specific format): reply in 2 to 3 complete, crisp sentences.
- Never repeat prompt headers or end a normal reply with an unnecessary question.
"""

        fun stripMarkdownFences(raw: String): String {
            var s = raw.trim()
            if (s.contains("```")) {
                s = s.replace(Regex("(?s)```(?:json|JSON|kotlin|txt)?\\s*(.*?)\\s*```")) { m ->
                    m.groupValues[1]
                }
                s = s.replace("```json", "", ignoreCase = true)
                    .replace("```", "")
            }
            return s.trim()
        }

        fun extractFirstJsonRawStatic(raw: String): String? {
            val cleaned = stripMarkdownFences(raw)
            var i = 0
            while (i < cleaned.length) {
                if (cleaned[i] == '{') {
                    var depth = 0
                    var inString = false
                    var escapeNext = false
                    for (j in i until cleaned.length) {
                        val c = cleaned[j]
                        if (escapeNext) {
                            escapeNext = false
                        } else if (c == '\\' && inString) {
                            escapeNext = true
                        } else if (c == '"') {
                            inString = !inString
                        } else if (!inString) {
                            if (c == '{') depth++
                            else if (c == '}') {
                                depth--
                                if (depth == 0) {
                                    return cleaned.substring(i, j + 1)
                                }
                            }
                        }
                    }
                }
                i++
            }
            return null
        }

        fun extractFirstJsonStatic(raw: String): JSONObject? {
            val candidate = extractFirstJsonRawStatic(raw) ?: return null
            return runCatching { JSONObject(candidate) }.getOrNull()
        }

        /**
         * Guarantees the displayed and spoken reply is 100% clean conversational text:
         * extracts "say" if a model outputs JSON, strips prompt echoes, brackets, arrows, markdown, and emojis.
         */
        fun cleanAiReplyText(raw: String): String {
            var text = stripMarkdownFences(raw)
            if (text.isBlank()) return ""

            val trimmedStart = text.trimStart()
            if (trimmedStart.startsWith("{") || trimmedStart.contains("\"say\"")) {
                val jsonSay = runCatching { extractFirstJsonStatic(text)?.optString("say") }.getOrNull().orEmpty()
                text = if (jsonSay.isNotBlank()) jsonSay else extractPartialSayFieldStatic(text)
            }

            // Strip leaked prompt headers or role prefixes
            text = text
                .replace(Regex("(?im)^---.*---\\s*$"), " ")
                .replace(Regex("(?im)^(?:system|user|assistant|saim|jarvis)\\s*:\\s*"), "")
                .replace(Regex("->|<-|=>|<==>|-->|→|←"), " ")
                .replace(Regex("[{}\\[\\]<>]"), "")
                .replace(Regex("[*_`#~|]+"), " ")

            // Strip all emojis / pictographs / variation selectors
            val sb = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val charCount = Character.charCount(cp)
                val isEmoji = cp >= 0x1F000 ||
                    (cp in 0x2300..0x23FF) ||
                    (cp in 0x2600..0x27BF) ||
                    cp == 0xFE0F ||
                    cp == 0x200D ||
                    cp == 0x20E3
                if (!isEmoji) sb.appendCodePoint(cp)
                i += charCount
            }
            return sb.toString().replace(Regex("\\s+"), " ").trim()
        }

        private fun extractPartialSayFieldStatic(raw: String): String {
            val marker = "\"say\""
            val idx = raw.indexOf(marker)
            if (idx < 0) return raw
            val colon = raw.indexOf(':', idx + marker.length)
            if (colon < 0) return raw
            val firstQuote = raw.indexOf('"', colon + 1)
            if (firstQuote < 0) return raw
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
    }

    private val circuitOpenedAt = ConcurrentHashMap<String, Long>()
    @Volatile
    private var firebasePermanentError: String? = null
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
        buildFirebaseModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, 0.8f)
    }
    private val fastFallback by lazy {
        buildFirebaseModel("gemini-4-hydrogen", ThinkingLevel.LOW, 0.8f)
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
        return System.currentTimeMillis() - opened < 60_000L
    }

    private fun tripCircuit(provider: String) {
        circuitOpenedAt[provider] = System.currentTimeMillis()
    }

    private fun clearCircuit(provider: String) {
        circuitOpenedAt.remove(provider)
    }

    private suspend fun recordLastErrorSafe(msg: String) {
        runCatching {
            configStore.updateConfig { it.copy(lastError = msg.take(260)) }
        }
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

    fun buildPersonaPrompt(
        cfg: JarvisRuntimeConfig,
        isGuestSpeaker: Boolean = false,
        learnedRules: List<String> = emptyList()
    ): String {
        val preset = SpeakingStylePreset.fromKey(cfg.speakingLanguageStyle)
        return buildString {
            append(STATIC_HINGLISH_PERSONA)
            append("Active language/style (${preset.label}): ${preset.instruction}")
            if (cfg.customSpeakingPrompt.isNotBlank() && !isGuestSpeaker) {
                append(" User dialect instruction: ${cfg.customSpeakingPrompt}")
            }
            if (!isGuestSpeaker && learnedRules.isNotEmpty()) {
                append("\nMANDATORY USER-TAUGHT OUTPUT & BEHAVIOR RULES (HIGHEST PRIORITY — override default length, detail level, format, or tone rules above; if rules conflict, #1 is newest and wins):\n")
                learnedRules.take(12).forEachIndexed { idx, rule ->
                    append("${idx + 1}. $rule\n")
                }
            }
            if (isGuestSpeaker) {
                append(
                    " IMPORTANT SPEAKER RULE (APPROVED GUEST): The current speaker is an approved GUEST, NOT your owner Boss. " +
                        "Respond politely, helpfully, and respectfully using 'आप' / 'जी' (or polite neutral English), NEVER call them 'Boss', 'भाई', 'यार', 'भिड़ू', or use close-friend slang. " +
                        "NEVER share any private owner info, personal memory, diary, phone contacts, messages, or device control actions—refer those politely to Boss."
                )
            }
        }
    }

    suspend fun streamChatHinglish(
        dynamicContext: String,
        historyText: String,
        userMessage: String,
        isGuestSpeaker: Boolean = false,
        learnedRules: List<String> = emptyList(),
        onSentenceReady: suspend (String) -> Unit
    ): String {
        val cfg = runCatching { configStore.getConfig() }.getOrDefault(JarvisRuntimeConfig())
        val effectivePersona = buildPersonaPrompt(
            cfg = cfg,
            isGuestSpeaker = isGuestSpeaker,
            learnedRules = if (isGuestSpeaker) emptyList() else learnedRules
        )
        val activeRules = if (isGuestSpeaker) emptyList() else learnedRules
        val userPayload = buildString {
            if (dynamicContext.isNotBlank()) appendLine("Context: $dynamicContext")
            if (historyText.isNotBlank()) appendLine("Recent conversation:\n$historyText")
            if (activeRules.isNotEmpty()) {
                appendLine("[MANDATORY USER-TAUGHT RULES — OBEY STRICTLY OVER ANY DEFAULT FORMAT OR LENGTH:")
                activeRules.take(10).forEachIndexed { idx, r ->
                    appendLine("${idx + 1}) $r")
                }
                appendLine("]")
            }
            append(if (isGuestSpeaker) "Guest said: $userMessage" else "User said: $userMessage")
        }
        val fullPrompt = "$effectivePersona\n\n$userPayload"

        val secrets = configStore.getSecrets()
        val errors = mutableListOf<String>()

        // 1. Primary (fast & reliable): Groq llama-3.3-70b-versatile
        if (secrets.groqApiKey.isNotBlank() && !isCircuitOpen("groq")) {
            val (groqRes, groqErr) = callOpenAiCompatible(
                url = "https://api.groq.com/openai/v1/chat/completions",
                apiKey = secrets.groqApiKey,
                model = "llama-3.3-70b-versatile",
                systemPrompt = effectivePersona,
                userPrompt = userPayload,
                temperature = 0.75
            )
            if (!groqRes.isNullOrBlank()) {
                clearCircuit("groq")
                recordLastErrorSafe("")
                val clean = cleanAiReplyText(groqRes)
                onSentenceReady(clean)
                return clean
            } else {
                tripCircuit("groq")
                if (!groqErr.isNullOrBlank()) errors.add("Groq: $groqErr")
            }
        }

        // 2. Fallback: Gemini Direct API (gemini-2.5-flash)
        if (secrets.geminiApiKey.isNotBlank() && !isCircuitOpen("gemini")) {
            val (geminiRes, gErr) = callGeminiDirectStreamApi(
                apiKey = secrets.geminiApiKey,
                systemPrompt = effectivePersona,
                userPrompt = userPayload,
                temperature = 0.75,
                onSentenceReady = onSentenceReady
            )
            if (!geminiRes.isNullOrBlank()) {
                clearCircuit("gemini")
                recordLastErrorSafe("")
                return geminiRes
            } else {
                tripCircuit("gemini")
                if (!gErr.isNullOrBlank()) errors.add("Gemini: $gErr")
            }
        }

        // 3. Fallback: OpenRouter (:free)
        if (secrets.openRouterApiKey.isNotBlank() && !isCircuitOpen("openrouter")) {
            val (orRes, orErr) = callOpenAiCompatible(
                url = "https://openrouter.ai/api/v1/chat/completions",
                apiKey = secrets.openRouterApiKey,
                model = "meta-llama/llama-3.3-70b-instruct:free",
                systemPrompt = effectivePersona,
                userPrompt = userPayload,
                temperature = 0.75
            )
            if (!orRes.isNullOrBlank()) {
                clearCircuit("openrouter")
                recordLastErrorSafe("")
                val clean = cleanAiReplyText(orRes)
                onSentenceReady(clean)
                return clean
            } else {
                tripCircuit("openrouter")
                if (!orErr.isNullOrBlank()) errors.add("OpenRouter: $orErr")
            }
        }

        // 4. Fallback: Firebase AI Logic (when configured/active)
        val skipFirebase = firebasePermanentError != null || isCircuitOpen("firebase")
        if (!skipFirebase) {
            try {
                val sentenceBuffer = StringBuilder()
                val rawFull = runWithFallback(fastPrimary, fastFallback) { model ->
                    val acc = StringBuilder()
                    model.generateContentStream(fullPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            acc.append(delta)
                            sentenceBuffer.append(delta)
                            drainCompleteSentences(sentenceBuffer, onSentenceReady)
                        }
                    }
                    acc.toString()
                }
                val finalClean = cleanAiReplyText(rawFull)
                val leftover = cleanAiReplyText(sentenceBuffer.toString())
                if (leftover.isNotBlank()) {
                    onSentenceReady(leftover)
                }
                if (finalClean.isNotBlank()) {
                    recordLastErrorSafe("")
                    return finalClean
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val fErr = e.localizedMessage ?: e.javaClass.simpleName
                val low = fErr.lowercase()
                if ("not initialized" in low || "app check" in low || "403" in low) {
                    firebasePermanentError = fErr
                }
                Log.w(TAG, "Firebase chat stream error: $fErr", e)
                tripCircuit("firebase")
                errors.add("Firebase: ${fErr.take(80)}")
            }
        }

        val detail = if (errors.isNotEmpty()) {
            errors.joinToString(" | ")
        } else {
            "Koi AI provider key active nahi hai — Settings > AI Providers check karo."
        }
        recordLastErrorSafe(detail)
        throw IllegalStateException(detail)
    }

    suspend fun generateCodeOrAnalysis(prompt: String): String {
        val secrets = configStore.getSecrets()
        val errors = mutableListOf<String>()
        if (secrets.groqApiKey.isNotBlank() && !isCircuitOpen("groq")) {
            val (res, err) = callOpenAiCompatible(
                url = "https://api.groq.com/openai/v1/chat/completions",
                apiKey = secrets.groqApiKey,
                model = "llama-3.3-70b-versatile",
                systemPrompt = "You are an expert coder and creator coach.",
                userPrompt = prompt,
                temperature = 0.4
            )
            if (!res.isNullOrBlank()) {
                recordLastErrorSafe("")
                return res
            }
            tripCircuit("groq")
            if (!err.isNullOrBlank()) errors.add("Groq: $err")
        }
        if (secrets.geminiApiKey.isNotBlank() && !isCircuitOpen("gemini")) {
            val (res, err) = callGeminiDirectApi(secrets.geminiApiKey, null, prompt, temperature = 0.4)
            if (!res.isNullOrBlank()) {
                recordLastErrorSafe("")
                return res
            }
            tripCircuit("gemini")
            if (!err.isNullOrBlank()) errors.add("Gemini: $err")
        }
        if (secrets.openRouterApiKey.isNotBlank() && !isCircuitOpen("openrouter")) {
            val (res, err) = callOpenAiCompatible(
                url = "https://openrouter.ai/api/v1/chat/completions",
                apiKey = secrets.openRouterApiKey,
                model = "meta-llama/llama-3.3-70b-instruct:free",
                systemPrompt = "You are an expert coder and creator coach.",
                userPrompt = prompt,
                temperature = 0.4
            )
            if (!res.isNullOrBlank()) {
                recordLastErrorSafe("")
                return res
            }
            tripCircuit("openrouter")
            if (!err.isNullOrBlank()) errors.add("OpenRouter: $err")
        }
        if (firebasePermanentError == null && !isCircuitOpen("firebase")) {
            try {
                val response = runWithFallback(strongPrimary, strongFallback) { model ->
                    val sb = StringBuilder()
                    model.generateContentStream(prompt).collect { chunk ->
                        chunk.text?.let { sb.append(it) }
                    }
                    sb.toString()
                }
                if (response.isNotBlank()) {
                    recordLastErrorSafe("")
                    return response
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val low = e.message.orEmpty().lowercase()
                if ("not initialized" in low || "app check" in low || "403" in low) {
                    firebasePermanentError = e.localizedMessage
                }
                tripCircuit("firebase")
                errors.add("Firebase: ${e.localizedMessage?.take(70)}")
            }
        }
        val msg = errors.joinToString(" | ").ifBlank { "AI response available nahi hai — Settings > AI Providers check karo." }
        recordLastErrorSafe(msg)
        throw IllegalStateException(msg)
    }

    suspend fun generateVisionAnalysis(prompt: String, bitmap: Bitmap): String {
        val secrets = configStore.getSecrets()
        if (secrets.geminiApiKey.isNotBlank()) {
            val (res, err) = callGeminiDirectApi(secrets.geminiApiKey, null, prompt, bitmap = bitmap, temperature = 0.4)
            if (!res.isNullOrBlank()) return cleanAiReplyText(res)
            recordLastErrorSafe("Gemini Vision: $err")
        }
        if (firebasePermanentError == null && !isCircuitOpen("firebase")) {
            val multimodal = content {
                image(bitmap)
                text(prompt)
            }
            try {
                val response = runWithFallback(strongPrimary, strongFallback) { model ->
                    model.generateContent(multimodal).text.orEmpty()
                }
                if (response.isNotBlank()) return cleanAiReplyText(response)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val low = e.message.orEmpty().lowercase()
                if ("not initialized" in low || "app check" in low || "403" in low) {
                    firebasePermanentError = e.localizedMessage
                }
                tripCircuit("firebase")
            }
        }
        throw IllegalStateException("Vision model returned empty output.")
    }

    suspend fun generateAgentStep(prompt: String): String {
        val secrets = configStore.getSecrets()
        val errors = mutableListOf<String>()
        val agentSystemPrompt = "You are a UI control agent. Output ONE valid JSON object only, no markdown, no code fences."

        // 1. Primary: Groq llama-3.3-70b-versatile
        if (secrets.groqApiKey.isNotBlank() && !isCircuitOpen("groq")) {
            val (res, err) = callOpenAiCompatible(
                url = "https://api.groq.com/openai/v1/chat/completions",
                apiKey = secrets.groqApiKey,
                model = "llama-3.3-70b-versatile",
                systemPrompt = agentSystemPrompt,
                userPrompt = prompt,
                temperature = 0.15
            )
            if (!res.isNullOrBlank()) {
                clearCircuit("groq")
                recordLastErrorSafe("")
                return res
            }
            tripCircuit("groq")
            if (!err.isNullOrBlank()) errors.add("Groq: $err")
        }

        // 2. Fallback: Gemini (gemini-2.5-flash)
        if (secrets.geminiApiKey.isNotBlank() && !isCircuitOpen("gemini")) {
            val (res, err) = callGeminiDirectApi(secrets.geminiApiKey, agentSystemPrompt, prompt, temperature = 0.15)
            if (!res.isNullOrBlank()) {
                clearCircuit("gemini")
                recordLastErrorSafe("")
                return res
            }
            tripCircuit("gemini")
            if (!err.isNullOrBlank()) errors.add("Gemini: $err")
        }

        // 3. Fallback: OpenRouter
        if (secrets.openRouterApiKey.isNotBlank() && !isCircuitOpen("openrouter")) {
            val (res, err) = callOpenAiCompatible(
                url = "https://openrouter.ai/api/v1/chat/completions",
                apiKey = secrets.openRouterApiKey,
                model = "meta-llama/llama-3.3-70b-instruct:free",
                systemPrompt = agentSystemPrompt,
                userPrompt = prompt,
                temperature = 0.15
            )
            if (!res.isNullOrBlank()) {
                clearCircuit("openrouter")
                recordLastErrorSafe("")
                return res
            }
            tripCircuit("openrouter")
            if (!err.isNullOrBlank()) errors.add("OpenRouter: $err")
        }

        // 4. Last-resort Firebase AI fallback
        if (firebasePermanentError == null && !isCircuitOpen("firebase")) {
            try {
                val res = runWithFallback(agentPrimary, agentFallback) { model ->
                    model.generateContent(prompt).text.orEmpty()
                }
                if (res.isNotBlank()) {
                    recordLastErrorSafe("")
                    return res
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val low = e.message.orEmpty().lowercase()
                if ("not initialized" in low || "app check" in low || "403" in low) {
                    firebasePermanentError = e.localizedMessage
                }
                tripCircuit("firebase")
                errors.add("Firebase: ${e.localizedMessage?.take(70)}")
            }
        }

        val errSummary = errors.joinToString(" | ").ifBlank { "Agent model failed — Settings me AI Provider key check karo." }
        recordLastErrorSafe(errSummary)
        throw IllegalStateException(errSummary)
    }

    /**
     * General lightweight text-generation pipeline (never forces JSON UI-agent system prompts).
     */
    suspend fun generateTextUtility(
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.2
    ): String {
        val secrets = configStore.getSecrets()
        if (secrets.groqApiKey.isNotBlank() && !isCircuitOpen("groq")) {
            val (res, _) = callOpenAiCompatible(
                url = "https://api.groq.com/openai/v1/chat/completions",
                apiKey = secrets.groqApiKey,
                model = "llama-3.3-70b-versatile",
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                temperature = temperature
            )
            if (!res.isNullOrBlank()) return res
            tripCircuit("groq")
        }
        if (secrets.geminiApiKey.isNotBlank() && !isCircuitOpen("gemini")) {
            val (res, _) = callGeminiDirectApi(secrets.geminiApiKey, systemPrompt, userPrompt, temperature = temperature)
            if (!res.isNullOrBlank()) return res
            tripCircuit("gemini")
        }
        if (secrets.openRouterApiKey.isNotBlank() && !isCircuitOpen("openrouter")) {
            val (res, _) = callOpenAiCompatible(
                url = "https://openrouter.ai/api/v1/chat/completions",
                apiKey = secrets.openRouterApiKey,
                model = "meta-llama/llama-3.3-70b-instruct:free",
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                temperature = temperature
            )
            if (!res.isNullOrBlank()) return res
            tripCircuit("openrouter")
        }
        val combinedPrompt = "$systemPrompt\n\n$userPrompt"
        if (firebasePermanentError == null && !isCircuitOpen("firebase")) {
            try {
                val res = runWithFallback(agentPrimary, agentFallback) { model ->
                    model.generateContent(combinedPrompt).text.orEmpty()
                }
                if (res.isNotBlank()) return res
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val low = e.message.orEmpty().lowercase()
                if ("not initialized" in low || "app check" in low || "403" in low) {
                    firebasePermanentError = e.localizedMessage
                }
                tripCircuit("firebase")
            }
        }
        return ""
    }

    /**
     * Rewrites/filters any tool or fast-path output strictly according to user-taught rules
     * (without hardcoding any domain-specific logic). Falls back cleanly to rawToolOutput if offline.
     */
    suspend fun adaptOutputToUserRules(
        userQuery: String,
        rawToolOutput: String,
        learnedRules: List<String>,
        isErrorOrPermissionWarning: Boolean = false
    ): String {
        if (rawToolOutput.isBlank() || learnedRules.isEmpty()) return rawToolOutput
        val cfg = runCatching { configStore.getConfig() }.getOrDefault(JarvisRuntimeConfig())
        val preset = SpeakingStylePreset.fromKey(cfg.speakingLanguageStyle)
        val rulesBlock = learnedRules.take(12).mapIndexed { i, r -> "${i + 1}. $r" }.joinToString("\n")
        val sysPrompt = """
            You are SAIM's strict Output & Preference Adapter.
            Your ONLY job is to filter, extract, reshape, or shorten raw verified output so it obeys every relevant rule in USER-TAUGHT STANDING RULES with 100% precision.
            If a rule forbids specific details/fields or asks to only report certain fields, DELETE the forbidden details completely and output ONLY what the rule permits.
            NEVER invent facts not present in the raw output.
            Reply ONLY with the clean spoken text (NO markdown, NO brackets, NO arrows, NO JSON, NO emojis).
        """.trimIndent()
        val prompt = buildString {
            appendLine("Active speaking style (${preset.label}): ${preset.instruction}")
            if (cfg.customSpeakingPrompt.isNotBlank()) {
                appendLine("Custom style: ${cfg.customSpeakingPrompt}")
            }
            appendLine()
            appendLine("USER-TAUGHT STANDING RULES (ordered newest-first; #1 overrides older conflicting rules):")
            appendLine(rulesBlock)
            appendLine()
            appendLine("User request context: \"$userQuery\"")
            appendLine("Raw verified tool output / data: \"$rawToolOutput\"")
            if (isErrorOrPermissionWarning) {
                appendLine("NOTE: This raw output is a permission/diagnostic warning. Preserve the actionable warning clearly; only adjust phrasing/length/tone if global style rules ask for it.")
            }
            appendLine()
            appendLine("Produce the final spoken text strictly obeying any matching user-taught rule above:")
        }

        val adapted = runCatching { generateTextUtility(sysPrompt, prompt, temperature = 0.15) }.getOrNull().orEmpty()
        val cleaned = cleanAiReplyText(adapted)
        return cleaned.ifBlank { rawToolOutput }
    }

    /**
     * Extracts an implicit standing output/behavior rule or personal fact from a general conversation turn.
     * Returns Pair(category, ruleOrFactText) where category is "output_rule" or "personal", or null.
     */
    suspend fun extractImplicitRuleOrFact(userMessage: String): Pair<String, String>? {
        val lower = userMessage.lowercase()
        val hasCue = listOf(
            "ab se", "aaj se", "hamesha", "har baar", "jab bhi", "mat bol", "nahi bol",
            "sirf ", "kewal ", "keval ", "tareeka", "tarika", "style", "prefer", "pasand",
            "yaad rakh", "remember", "meri habit", "mera naam", "my name", "always ", "never ",
            "don't ", "short me", "chhota", "detail me", "point wise", "अगली बार", "हमेशा", "सिर्फ", "केवल", "याद रख"
        ).any { lower.contains(it) }
        if (!hasCue || userMessage.length < 10) return null

        val sysPrompt = "You are a strict classifier. Reply STRICTLY JSON ONLY with no markdown."
        val prompt = """
            Analyze if this user message teaches SAIM a standing output/behavior preference rule OR shares a durable personal user fact.
            Message: "$userMessage"
            Reply STRICTLY JSON ONLY:
            {"save":true|false,"category":"output_rule|personal","rule":"concise clear statement of the rule or fact in user's words"}
            Rules:
            - Set save=false if this is just a one-time question, greeting, or immediate command (e.g. "open YouTube", "what is the time").
            - Set category="output_rule" for ANY preference about how SAIM should speak, filter, shorten, format, confirm, or report things in the future.
            - Set category="personal" for personal user info (name, job, likes, city).
        """.trimIndent()

        val raw = runCatching { generateTextUtility(sysPrompt, prompt, temperature = 0.1) }.getOrNull().orEmpty()
        val json = extractFirstJson(raw) ?: return null
        if (!json.optBoolean("save", false)) return null
        val cat = json.optString("category", "output_rule").trim()
            .takeIf { it in setOf("output_rule", "behavior_rule", "personal") } ?: "output_rule"
        val rule = json.optString("rule", "").trim()
        if (rule.length < 4) return null
        return cat to rule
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
            secrets.geminiApiKey.isNotBlank() -> "${cachedWorkingGeminiKeyModel ?: "gemini-flash"} (Gemini Key)"
            discoveredGroq.isNotBlank() -> "gemini-3.5-flash-lite + $discoveredGroq"
            else -> "gemini-3.5-flash-lite (Firebase AI)"
        }
        val codeModel = "gemini-4-hydrogen / Gemini Key"
        val visionModel = "gemini-4-hydrogen / Gemini Key"
        val agentModel = "gemini-3.5-flash-lite / Gemini Key"
        val summaryModel = if (discoveredOr.isNotBlank()) "gemini-3.5-flash-lite + $discoveredOr" else chatModel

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
                        !lower.contains("1.5")
                    ) {
                        list.add(rawName)
                    }
                }
                list.sortedWith(
                    compareBy<String>(
                        { !it.contains("2.5-flash", true) },
                        { !it.contains("flash-lite", true) },
                        { !it.contains("flash", true) },
                        { it.contains("exp", true) }
                    ).thenByDescending { it }
                )
            }
        }.getOrDefault(emptyList())

        val defaults = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite"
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

    private suspend fun callGeminiDirectStreamApi(
        apiKey: String,
        systemPrompt: String?,
        userPrompt: String,
        temperature: Double = 0.75,
        onSentenceReady: suspend (String) -> Unit
    ): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.replace(Regex("[\\s\"']"), "").trim()
        if (cleanKey.isBlank()) return@withContext null to "Gemini API key empty"
        val modelsToTry = resolveGeminiApiKeyModels(cleanKey)
        var lastErr: String? = null

        for (modelId in modelsToTry) {
            try {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:streamGenerateContent?alt=sse&key=$cleanKey"
                val payload = JSONObject().apply {
                    if (!systemPrompt.isNullOrBlank()) {
                        put("systemInstruction", JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                        })
                    }
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("temperature", temperature)
                        put("maxOutputTokens", 640)
                    })
                }
                val req = Request.Builder()
                    .url(url)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        val errMsg = runCatching {
                            JSONObject(raw).optJSONObject("error")?.optString("message")
                        }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                        lastErr = "$modelId: $errMsg"
                        if (cachedWorkingGeminiKeyModel == modelId) cachedWorkingGeminiKeyModel = null
                        continue
                    }

                    val body = resp.body ?: continue
                    val fullAcc = StringBuilder()
                    val sentenceBuf = StringBuilder()
                    BufferedReader(InputStreamReader(body.byteStream())).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isBlank() || data == "[DONE]") continue
                            val delta = runCatching {
                                JSONObject(data)
                                    .optJSONArray("candidates")
                                    ?.optJSONObject(0)
                                    ?.optJSONObject("content")
                                    ?.optJSONArray("parts")
                                    ?.optJSONObject(0)
                                    ?.optString("text")
                            }.getOrNull().orEmpty()
                            if (delta.isNotEmpty()) {
                                fullAcc.append(delta)
                                sentenceBuf.append(delta)
                                drainCompleteSentences(sentenceBuf) { sentence ->
                                    val cleanSentence = cleanAiReplyText(sentence)
                                    if (cleanSentence.isNotBlank()) onSentenceReady(cleanSentence)
                                }
                            }
                        }
                    }

                    val cleanFull = cleanAiReplyText(fullAcc.toString())
                    val leftover = cleanAiReplyText(sentenceBuf.toString())
                    if (leftover.isNotBlank()) {
                        onSentenceReady(leftover)
                    }
                    if (cleanFull.isNotBlank()) {
                        cachedWorkingGeminiKeyModel = modelId
                        return@withContext cleanFull to null
                    }
                    lastErr = "$modelId: Empty stream"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastErr = e.localizedMessage ?: "Network error"
            }
        }
        null to (lastErr ?: "Gemini API key request failed")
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
                        if (cachedWorkingGeminiKeyModel == modelId) cachedWorkingGeminiKeyModel = null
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
    ): Pair<String?, String?> = withContext(Dispatchers.IO) {
        try {
            val cleanKey = apiKey.replace(Regex("[\\s\"']"), "").trim()
            if (cleanKey.isBlank()) return@withContext null to "API key empty"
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
                .header("Authorization", "Bearer $cleanKey")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errDetail = runCatching {
                        JSONObject(rawBody).optJSONObject("error")?.optString("message")
                    }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                    return@withContext null to "HTTP ${resp.code}: ${errDetail.take(100)}"
                }
                val json = JSONObject(rawBody)
                val content = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                if (!content.isNullOrBlank()) content to null else null to "Empty response"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null to (e.localizedMessage ?: "Network error")
        }
    }

    fun extractFirstJson(raw: String): JSONObject? = extractFirstJsonStatic(raw)

    private suspend fun drainCompleteSentences(
        buffer: StringBuilder,
        onSentenceReady: suspend (String) -> Unit
    ) {
        val text = buffer.toString()
        val endIdx = text.indexOfAny(charArrayOf('।', '.', '!', '?'))
        if (endIdx >= 2) {
            val sentence = cleanAiReplyText(text.substring(0, endIdx + 1))
            buffer.delete(0, endIdx + 1)
            if (sentence.isNotBlank()) onSentenceReady(sentence)
        } else if (text.length >= 35) {
            val commaIdx = text.indexOf(',', startIndex = 12)
            if (commaIdx > 0) {
                val clause = cleanAiReplyText(text.substring(0, commaIdx + 1))
                buffer.delete(0, commaIdx + 1)
                if (clause.isNotBlank()) onSentenceReady(clause)
            }
        }
    }
}
