package com.example.voice

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.data.JarvisConfigStore
import com.example.data.JarvisRuntimeConfig
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class VoiceTestResult(
    val ok: Boolean,
    val messageHinglish: String
)

class VoiceOutputManager(
    private val context: Context,
    private val configStore: JarvisConfigStore,
    private val onWarningMessage: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val activeUtterances = AtomicInteger(0)
    private var androidTts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsSupportsEnIn = false
    private var ttsSupportsHiIn = false
    private var mediaPlayer: MediaPlayer? = null
    private val sentenceQueue = Channel<Job>(Channel.UNLIMITED)
    private val ttsPrefs = context.getSharedPreferences("saim_voice_prefs", Context.MODE_PRIVATE)
    private val warningEmittedThisSession = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var hardFailedCredsSig: String? = null
    @Volatile
    private var latestConfig = JarvisRuntimeConfig()
    @Volatile
    private var activeVoiceIdOverride: String? = null

    init {
        scope.launch {
            configStore.configFlow.collect { latestConfig = it }
        }
        initAndroidTts()
        startConsumer()
    }

    private fun initAndroidTts() {
        try {
            androidTts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val enRes = androidTts?.isLanguageAvailable(Locale("en", "IN")) ?: TextToSpeech.LANG_NOT_SUPPORTED
                    val hiRes = androidTts?.isLanguageAvailable(Locale("hi", "IN")) ?: TextToSpeech.LANG_NOT_SUPPORTED
                    ttsSupportsEnIn = enRes >= TextToSpeech.LANG_AVAILABLE
                    ttsSupportsHiIn = hiRes >= TextToSpeech.LANG_AVAILABLE
                    val defaultLocale = when {
                        ttsSupportsEnIn -> Locale("en", "IN")
                        ttsSupportsHiIn -> Locale("hi", "IN")
                        else -> Locale.US
                    }
                    val res = androidTts?.setLanguage(defaultLocale)
                    ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                    androidTts?.setSpeechRate(1.02f)
                }
            }
        } catch (_: Throwable) {
            androidTts = null
            ttsReady = false
        }
    }

    fun prewarmElevenLabs() {
        scope.launch {
            try {
                val req = Request.Builder().url("https://api.elevenlabs.io/v1/models").head().build()
                client.newCall(req).execute().close()
            } catch (_: Exception) {
            }
        }
    }

    private fun startConsumer() {
        scope.launch {
            for (job in sentenceQueue) {
                job.join()
            }
        }
    }

    private fun credsSignature(apiKey: String, voiceId: String): String =
        if (apiKey.isBlank() || voiceId.isBlank()) "EMPTY" else "${apiKey.hashCode()}|${voiceId.hashCode()}"

    private fun emitWarningOnceForCreds(credsSig: String, message: String) {
        val alreadyWarnedSig = ttsPrefs.getString("warned_creds_sig", null)
        if (alreadyWarnedSig == credsSig) return
        if (warningEmittedThisSession.compareAndSet(false, true)) {
            ttsPrefs.edit().putString("warned_creds_sig", credsSig).apply()
            onWarningMessage(message)
        }
    }

    fun setActiveVoiceIdImmediate(voiceId: String) {
        val next = cleanVoiceId(voiceId)
        if (next != activeVoiceIdOverride) {
            activeVoiceIdOverride = next
            resetWarningState()
        }
    }

    fun resetWarningState() {
        warningEmittedThisSession.set(false)
        hardFailedCredsSig = null
        ttsPrefs.edit().remove("warned_creds_sig").apply()
    }

    fun enqueueSentence(text: String) {
        val cfg = latestConfig
        val isEnglishOnly = cfg.speakingLanguageStyle == "ENGLISH_NATURAL"
        val clean = sanitizeForSpeech(text, isEnglishOnly)
        if (clean.isBlank()) return

        activeUtterances.incrementAndGet()
        _isSpeaking.value = true

        val secrets = configStore.getSecrets()
        val voiceId = cleanVoiceId(activeVoiceIdOverride?.takeIf { it.isNotBlank() } ?: cfg.elevenLabsVoiceId)
        val apiKey = cleanSecret(secrets.elevenLabsApiKey)
        val credsSig = credsSignature(apiKey, voiceId)
        val hasCreds = voiceId.isNotBlank() && apiKey.isNotBlank()
        val shouldTryElevenLabs = hasCreds && hardFailedCredsSig != credsSig

        // Start ElevenLabs fetch IMMEDIATELY in parallel while previous sentence plays
        val audioFileDeferred = if (shouldTryElevenLabs) {
            scope.async { fetchElevenLabsAudio(clean, voiceId, apiKey, isEnglishOnly) }
        } else null

        val sentenceMood = OrbStateBus.resolveSituationMood(clean, isUser = false)

        val playJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            _isSpeaking.value = true
            OrbStateBus.setSpeakingWithMood(sentenceMood, "Speaking...")
            OrbStateBus.setAudioLevel(0.65f)
            try {
                if (audioFileDeferred != null) {
                    val (file, errMsg) = audioFileDeferred.await()
                    if (file != null) {
                        warningEmittedThisSession.set(false)
                        hardFailedCredsSig = null
                        ttsPrefs.edit().remove("warned_creds_sig").apply()
                        try {
                            playMp3File(file)
                        } finally {
                            runCatching { file.delete() }
                        }
                        return@launch
                    } else {
                        hardFailedCredsSig = credsSig
                        emitWarningOnceForCreds(
                            credsSig,
                            "ElevenLabs fail ($errMsg) — Android fallback voice use ho rahi hai."
                        )
                    }
                } else if (!hasCreds) {
                    emitWarningOnceForCreds(
                        credsSig,
                        "ElevenLabs Voice ID / Key set nahi hai — Android fallback voice active hai."
                    )
                }
                speakAndroidTts(clean, isEnglishOnly)
            } finally {
                OrbStateBus.setAudioLevel(0f)
                val remaining = activeUtterances.decrementAndGet().coerceAtLeast(0)
                if (remaining == 0) {
                    activeUtterances.set(0)
                    _isSpeaking.value = false
                    OrbStateBus.setRunState(JarvisRunState.IDLE)
                }
            }
        }
        val sent = sentenceQueue.trySend(playJob)
        if (!sent.isSuccess) {
            val remaining = activeUtterances.decrementAndGet().coerceAtLeast(0)
            if (remaining == 0) _isSpeaking.value = false
        }
    }

    fun stopSpeaking() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        try {
            androidTts?.stop()
        } catch (_: Exception) {
        }
        while (true) {
            val drainedJob = sentenceQueue.tryReceive().getOrNull() ?: break
            drainedJob.cancel()
        }
        activeUtterances.set(0)
        _isSpeaking.value = false
        OrbStateBus.setAudioLevel(0f)
        OrbStateBus.setRunState(JarvisRunState.IDLE)
    }

    private fun cleanSecret(raw: String): String =
        raw.replace(Regex("[\\u200B-\\u200D\\uFEFF\\s\"'`]"), "")
            .replace(Regex("^(?i)bearer:?"), "")
            .replace(Regex("^(?i)xi-api-key:?"), "")
            .trim()

    private fun cleanVoiceId(raw: String): String {
        val trimmed = raw.replace(Regex("[\\u200B-\\u200D\\uFEFF\\s\"'`]"), "").trim()
        // If user pasted a URL or query containing voiceId=, extract the trailing ID
        val queryMatch = Regex("(?i)voiceId=([A-Za-z0-9]{10,40})").find(trimmed)
        if (queryMatch != null) return queryMatch.groupValues[1]
        return trimmed.substringAfterLast('/').substringBefore('?')
    }

    suspend fun testElevenLabsVoice(voiceId: String, apiKey: String): VoiceTestResult = withContext(Dispatchers.IO) {
        val cleanKey = cleanSecret(apiKey)
        val cleanVoice = cleanVoiceId(voiceId)
        if (cleanKey.isBlank()) {
            return@withContext VoiceTestResult(false, "ElevenLabs API key khaali hai.")
        }
        if (cleanVoice.isBlank()) {
            return@withContext VoiceTestResult(false, "Voice ID paste karo.")
        }
        resetWarningState()
        activeVoiceIdOverride = cleanVoice
        voiceSettingsCache.remove(cleanVoice)
        val isEnglishOnly = latestConfig.speakingLanguageStyle == "ENGLISH_NATURAL"
        val sample = if (isEnglishOnly) {
            "Hello! I am Sam, and my voice is completely ready."
        } else {
            "हैलो! मैं सैम हूँ, और मेरी voice बिल्कुल तैयार है।"
        }
        val (file, error) = fetchElevenLabsAudio(sample, cleanVoice, cleanKey, isEnglishOnly)
        if (file != null) {
            resetWarningState()
            try {
                playMp3File(file)
            } finally {
                runCatching { file.delete() }
            }
            VoiceTestResult(true, "OK — ye Voice ID aur API Key perfectly kaam kar rahi hai!")
        } else {
            val sig = credsSignature(cleanKey, cleanVoice)
            hardFailedCredsSig = sig
            ttsPrefs.edit().putString("warned_creds_sig", sig).apply()
            warningEmittedThisSession.set(true)
            VoiceTestResult(false, error ?: "Unknown ElevenLabs error")
        }
    }

    private val voiceSettingsCache = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    suspend fun fetchAvailableVoices(apiKey: String): Result<List<Pair<String, String>>> = withContext(Dispatchers.IO) {
        val cleanKey = cleanSecret(apiKey)
        if (cleanKey.isBlank()) return@withContext Result.failure(IllegalStateException("Pehle ElevenLabs API Key daalo."))
        return@withContext try {
            val req = Request.Builder()
                .url("https://api.elevenlabs.io/v1/voices")
                .header("xi-api-key", cleanKey)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException(mapElevenLabsError(resp.code, raw)))
                }
                val arr = JSONObject(raw).optJSONArray("voices")
                val list = mutableListOf<Pair<String, String>>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("voice_id").trim()
                        val name = obj.optString("name").trim()
                        val cat = obj.optString("category").trim()
                        val settingsObj = obj.optJSONObject("settings")
                        if (id.isNotBlank()) {
                            if (settingsObj != null) {
                                voiceSettingsCache[id] = settingsObj
                            }
                            list.add(id to if (cat.isNotBlank()) "$name ($cat)" else name)
                        }
                    }
                }
                if (list.isEmpty()) {
                    Result.failure(IllegalStateException("Account me koi voice nahi mili."))
                } else {
                    Result.success(list)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveVoiceSettings(voiceId: String, apiKey: String): JSONObject? {
        voiceSettingsCache[voiceId]?.let { return it }
        return try {
            val req = Request.Builder()
                .url("https://api.elevenlabs.io/v1/voices/$voiceId/settings")
                .header("xi-api-key", apiKey)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val obj = JSONObject(raw)
                voiceSettingsCache[voiceId] = obj
                obj
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchElevenLabsAudio(
        text: String,
        voiceId: String,
        apiKey: String,
        isEnglishOnly: Boolean
    ): Pair<File?, String?> {
        val cleanKey = cleanSecret(apiKey)
        val cleanVoice = cleanVoiceId(voiceId)
        if (cleanKey.isBlank() || cleanVoice.isBlank()) {
            return null to "API Key ya Voice ID khaali hai"
        }

        // Fetch the voice's exact studio voice_settings so female/custom timbre matches ElevenLabs web preview identically
        val nativeSettings = resolveVoiceSettings(cleanVoice, cleanKey)

        // Primary: eleven_multilingual_v2 at full 44.1kHz studio fidelity (NO latency compression, NO forced language_code timbre shift)
        val studioAttempt = callTtsEndpoint(
            text = text,
            voiceId = cleanVoice,
            apiKey = cleanKey,
            modelId = "eleven_multilingual_v2",
            outputFormat = "mp3_44100_128",
            voiceSettings = nativeSettings
        )
        if (studioAttempt.first != null) return studioAttempt

        val errLower = studioAttempt.second.orEmpty().lowercase()
        if ("400" in errLower || "403" in errLower || "404" in errLower || "422" in errLower || "model" in errLower || "format" in errLower) {
            val fallbackFlash = callTtsEndpoint(
                text = text,
                voiceId = cleanVoice,
                apiKey = cleanKey,
                modelId = "eleven_flash_v2_5",
                outputFormat = "mp3_44100_128",
                voiceSettings = nativeSettings
            )
            if (fallbackFlash.first != null) return fallbackFlash
        }
        return studioAttempt
    }

    private fun callTtsEndpoint(
        text: String,
        voiceId: String,
        apiKey: String,
        modelId: String,
        outputFormat: String,
        voiceSettings: JSONObject?
    ): Pair<File?, String?> {
        return try {
            val url = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=$outputFormat"
            val bodyJson = JSONObject().apply {
                put("text", text)
                put("model_id", modelId)
                if (voiceSettings != null) {
                    put("voice_settings", voiceSettings)
                }
            }
            val req = Request.Builder()
                .url(url)
                .header("xi-api-key", apiKey)
                .header("Accept", "audio/mpeg")
                .header("Content-Type", "application/json")
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty()
                    val reason = mapElevenLabsError(resp.code, errText)
                    return null to reason
                }
                val bytes = resp.body?.bytes() ?: return null to "Empty audio returned"
                val out = File.createTempFile("saim_tts_", ".mp3", context.cacheDir)
                out.writeBytes(bytes)
                out to null
            }
        } catch (e: Exception) {
            null to (e.localizedMessage ?: "Network error")
        }
    }

    private fun mapElevenLabsError(code: Int, rawBody: String): String {
        val parsed = runCatching { JSONObject(rawBody) }.getOrNull()
        val detailObj = parsed?.optJSONObject("detail")
        val status = detailObj?.optString("status").orEmpty().lowercase()
        val message = detailObj?.optString("message").orEmpty()
            .ifBlank { parsed?.optString("detail").orEmpty() }
            .ifBlank { rawBody }
        val combined = "$status ${message.lowercase()}"

        return when {
            "missing_permissions" in combined ->
                "API key me 'Text to Speech' permission ON nahi hai — ElevenLabs dashboard me key edit karke TTS enable karo."
            "detected_unusual_activity" in combined || "unusual_activity" in combined ->
                "ElevenLabs ne is network/VPN IP par free-tier block lagaya hai (unusual activity). VPN off/change karo ya Android voice use karo."
            "invalid_api_key" in combined || code == 401 ->
                "ElevenLabs API key invalid/unauthorized hai — key dobara check karke paste karo (no extra spaces)."
            "voice_not_found" in combined ->
                "Ye Voice ID account me nahi mili — 'LOAD MY VOICES' dabake account ki voice select karo."
            "paid_plan_required" in combined || "voice_library" in combined ->
                "Free plan me Voice Library voices API se nahi chalti — 'LOAD MY VOICES' se account voice chuno."
            "quota_exceeded" in combined || "character_limit" in combined || code == 429 ->
                "ElevenLabs character quota khatam ho gaya hai."
            else -> "HTTP $code${if (status.isNotBlank()) " ($status)" else ""}: ${message.take(150)}"
        }
    }

    private suspend fun playMp3File(file: File) {
        val done = CompletableDeferred<Unit>()
        val pulseJob = scope.launch {
            var tick = 0f
            while (!done.isCompleted) {
                tick += 0.35f
                val level = (0.42f + 0.38f * kotlin.math.abs(kotlin.math.sin(tick))).coerceIn(0.25f, 0.90f)
                OrbStateBus.setAudioLevel(level)
                kotlinx.coroutines.delay(50L)
            }
        }
        withContext(Dispatchers.Main) {
            try {
                mediaPlayer?.release()
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    setOnCompletionListener { done.complete(Unit) }
                    setOnErrorListener { _, _, _ ->
                        done.complete(Unit)
                        true
                    }
                    prepare()
                    start()
                }
                mediaPlayer = mp
            } catch (_: Exception) {
                done.complete(Unit)
            }
        }
        done.await()
        pulseJob.cancel()
        OrbStateBus.setAudioLevel(0f)
    }

    private suspend fun speakAndroidTts(text: String, isEnglishOnly: Boolean) {
        if (!ttsReady || androidTts == null) return
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        if ((!isEnglishOnly || hasDevanagari) && ttsSupportsHiIn) {
            androidTts?.language = Locale("hi", "IN")
        } else if (ttsSupportsEnIn) {
            androidTts?.language = Locale("en", "IN")
        }
        val done = CompletableDeferred<Unit>()
        val id = "utt_${System.nanoTime()}"
        try {
            androidTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == id && !done.isCompleted) done.complete(Unit)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == id && !done.isCompleted) done.complete(Unit)
                }
            })
            val res = androidTts?.speak(text, TextToSpeech.QUEUE_ADD, null, id)
            if (res == TextToSpeech.ERROR && !done.isCompleted) done.complete(Unit)
        } catch (_: Throwable) {
            if (!done.isCompleted) done.complete(Unit)
        }
        done.await()
    }

    private fun sanitizeForSpeech(raw: String, isEnglishOnly: Boolean): String {
        val noMarkdown = raw
            .replace(Regex("->|<-|=>|<==>|-->|→|←"), " ")
            .replace(Regex("[{}\\[\\]<>()\\\\]"), " ")
            .replace(Regex("[*_`#~|]"), " ")
            .replace('_', ' ')
            .replace(Regex("https?://\\S+"), if (isEnglishOnly) "link" else "लिंक")
        val sb = StringBuilder(noMarkdown.length)
        var i = 0
        while (i < noMarkdown.length) {
            val cp = noMarkdown.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isEmojiOrSymbol = cp >= 0x1F000 ||
                (cp in 0x2300..0x23FF) ||
                (cp in 0x2600..0x27BF) ||
                cp == 0xFE0F ||
                cp == 0x200D ||
                cp == 0x20E3
            if (!isEmojiOrSymbol) {
                sb.appendCodePoint(cp)
            }
            i += charCount
        }
        val stripped = sb.toString().replace(Regex("\\s+"), " ").trim()
        return normalizeForPronunciation(stripped, isEnglishOnly)
    }

    companion object {
        private val WORD_REGEX = Regex("\\b[A-Za-z]+\\b")
        private val ENGLISH_ME_VERBS = setOf(
            "tell", "call", "help", "remind", "let", "give", "ask", "show", "send",
            "text", "email", "message", "ping", "wake", "excuse", "forgive", "trust",
            "join", "follow", "watch", "hear", "listen", "see", "leave", "for", "with", "to", "from"
        )

        private val UNAMBIGUOUS_HINDI_MAP = mapOf(
            "haan" to "हाँ", "han" to "हाँ", "nahi" to "नहीं", "nhi" to "नहीं", "naahi" to "नहीं",
            "kyon" to "क्यों", "kyun" to "क्यों", "kyu" to "क्यों", "kyunki" to "क्योंकि",
            "kya" to "क्या", "kaise" to "कैसे", "kaisa" to "कैसा", "kaisi" to "कैसी",
            "kab" to "कब", "kaha" to "कहाँ", "kahaan" to "कहाँ", "kaun" to "कौन",
            "kitna" to "कितना", "kitni" to "कितनी", "kitne" to "कितने",
            "abhi" to "अभी", "aaj" to "आज", "kal" to "कल", "parso" to "परसों",
            "subah" to "सुबह", "shaam" to "शाम", "raat" to "रात", "dopahar" to "दोपहर",
            "baje" to "बजे", "bajkar" to "बजकर", "ghante" to "घंटे", "ghanta" to "घंटा",
            "theek" to "ठीक", "thik" to "ठीक", "badhiya" to "बढ़िया", "badiya" to "बढ़िया",
            "achha" to "अच्छा", "achcha" to "अच्छा", "accha" to "अच्छा", "sahi" to "सही", "galat" to "गलत",
            "karo" to "करो", "kro" to "करो", "kr" to "कर", "karna" to "करना", "krna" to "करना",
            "karne" to "करने", "krne" to "करने", "karta" to "करता", "karti" to "करती",
            "karte" to "करते", "krte" to "करते", "karu" to "करूँ", "karun" to "करूँ",
            "karunga" to "करूँगा", "karungi" to "करूँगी", "kiya" to "किया", "kiye" to "किये",
            "raha" to "रहा", "rha" to "रहा", "rahi" to "रही", "rhi" to "रही", "rahe" to "रहे", "rhe" to "रहे",
            "gaya" to "गया", "gayi" to "गयी", "gaye" to "गये", "gai" to "गयी",
            "diya" to "दिया", "diye" to "दिये", "liya" to "लिया", "liye" to "लिये",
            "aaya" to "आया", "aayi" to "आयी", "aaye" to "आये",
            "batao" to "बताओ", "btao" to "बताओ", "bata" to "बता", "batata" to "बताता",
            "bataunga" to "बताऊँगा", "batau" to "बताऊँ",
            "suno" to "सुनो", "sunao" to "सुनाओ", "sunata" to "सुनाता", "sunau" to "सुनाऊँ",
            "dekho" to "देखो", "dekha" to "देखा", "dekhna" to "देखना", "dekhta" to "देखता", "dekh" to "देख",
            "kholo" to "खोलो", "khol" to "खोल", "khula" to "खुला", "khul" to "खुल",
            "chalao" to "चलाओ", "chalu" to "चालू", "chalta" to "चलता", "chalte" to "चलते", "chala" to "चला",
            "bhai" to "भाई", "yaar" to "यार", "dost" to "दोस्त", "bhidu" to "भिड़ू", "veere" to "वीरे", "bhava" to "भावा",
            "arre" to "अरे", "chalo" to "चलो", "ruko" to "रुको",
            "bolna" to "बोलना", "bolo" to "बोलो", "bolega" to "बोलेगा", "bolunga" to "बोलूँगा",
            "baat" to "बात", "baatein" to "बातें", "kaam" to "काम", "naam" to "नाम", "samay" to "समय",
            "mausam" to "मौसम", "barish" to "बारिश", "garmi" to "गर्मी", "thandi" to "ठंडी", "sardi" to "सर्दी",
            "taapman" to "तापमान", "awaaz" to "आवाज़", "awaz" to "आवाज़",
            "jyada" to "ज़्यादा", "zyada" to "ज़्यादा", "thoda" to "थोड़ा", "thodi" to "थोड़ी", "thode" to "थोड़े",
            "bahut" to "बहुत", "bohot" to "बहुत", "bilkul" to "बिल्कुल", "ekdam" to "एकदम", "sirf" to "सिर्फ",
            "lekin" to "लेकिन", "magar" to "मगर", "phir" to "फिर", "fir" to "फिर",
            "pehle" to "पहले", "pahle" to "पहले", "baad" to "बाद", "aage" to "आगे",
            "peeche" to "पीछे", "piche" to "पीछे", "upar" to "ऊपर", "neeche" to "नीचे", "niche" to "नीचे",
            "andar" to "अंदर", "bahar" to "बाहर", "saath" to "साथ", "sath" to "साथ", "paas" to "पास",
            "sab" to "सब", "kuch" to "कुछ", "kuchh" to "कुछ", "koi" to "कोई",
            "yaha" to "यहाँ", "yahaan" to "यहाँ", "waha" to "वहाँ", "wahaan" to "वहाँ",
            "idhar" to "इधर", "udhar" to "उधर", "jaha" to "जहाँ", "jab" to "जब", "agar" to "अगर",
            "toh" to "तो", "bhi" to "भी", "aur" to "और",
            "hu" to "हूँ", "hoon" to "हूँ", "hun" to "हूँ", "hai" to "है", "hain" to "हैं",
            "tha" to "था", "thi" to "थी", "hoga" to "होगा", "hogi" to "होगी", "honge" to "होंगे",
            "hua" to "हुआ", "hui" to "हुई", "huye" to "हुए", "hona" to "होना", "ho" to "हो",
            "mera" to "मेरा", "meri" to "मेरी", "mere" to "मेरे",
            "tera" to "तेरा", "teri" to "तेरी", "tere" to "तेरे",
            "hamara" to "हमारा", "hamari" to "हमारी", "hamare" to "हमारे",
            "tumhara" to "तुम्हारा", "tumhari" to "तुम्हारी", "tumhare" to "तुम्हारे",
            "apna" to "अपना", "apni" to "अपनी", "apne" to "अपने",
            "tum" to "तुम", "aap" to "आप", "aapka" to "आपका", "aapki" to "आपकी", "aapke" to "आपके",
            "maine" to "मैंने", "mne" to "मैंने", "mujhe" to "मुझे", "mujhko" to "मुझको",
            "tujhe" to "तुझे", "tumhe" to "तुम्हें", "unhe" to "उन्हें",
            "inko" to "इनको", "unko" to "उनको", "isko" to "इसको", "usko" to "उसको",
            "yeh" to "यह", "ye" to "ये", "woh" to "वह", "wo" to "वो",
            "kisi" to "किसी", "kis" to "किस", "jis" to "जिस", "jisko" to "जिसको",
            "matlab" to "मतलब", "mtlb" to "मतलब", "zarurat" to "ज़रूरत", "zaroor" to "ज़रूर", "madad" to "मदद",
            "seekho" to "सीखो", "seekhna" to "सीखना", "seekh" to "सीख", "sikhao" to "सिखाओ", "sikhaya" to "सिखाया",
            "yaad" to "याद", "bhool" to "भूल", "bhul" to "भूल", "bhula" to "भुला", "samajh" to "समझ",
            "pata" to "पता", "lagao" to "लगाओ", "laga" to "लगा", "lage" to "लगे",
            "rakho" to "रखो", "rakhna" to "रखना", "rakha" to "रखा", "rakh" to "रख",
            "bhejo" to "भेजो", "bhej" to "भेज", "bheja" to "भेजा",
            "likho" to "लिखो", "likh" to "लिख", "padh" to "पढ़", "padho" to "पढ़ो",
            "khatam" to "ख़त्म", "shuru" to "शुरू", "taiyar" to "तैयार",
            "pehla" to "पहला", "pehli" to "पहली", "doosra" to "दूसरा", "dusra" to "दूसरा",
            "pichhla" to "पिछला", "pichla" to "पिछला", "agla" to "अगला", "agli" to "अगली",
            "naya" to "नया", "nayi" to "नयी", "naye" to "नये", "purana" to "पुराना", "purani" to "पुरानी",
            "bada" to "बड़ा", "badi" to "बड़ी", "chhota" to "छोटा", "chota" to "छोटा", "chhoti" to "छोटी",
            "halka" to "हल्का", "tezz" to "तेज़", "tez" to "तेज़", "dheere" to "धीरे", "dhire" to "धीरे",
            "shanti" to "शांति", "aankh" to "आँख", "aankho" to "आँखों",
            "pani" to "पानी", "paani" to "पानी", "khana" to "खाना", "peene" to "पीने", "pine" to "पीने",
            "ghana" to "घणा", "ghani" to "घणी", "vadhiya" to "वधिया", "jhakaas" to "झकास",
            "bhasha" to "भाषा", "tareeka" to "तरीका", "tarika" to "तरीका", "andaz" to "अंदाज़",
            "waqt" to "वक्त", "hafta" to "हफ्ता", "hafte" to "हफ्ते", "mahina" to "महीना", "saal" to "साल",
            "bachi" to "बची", "bacha" to "बचा", "bache" to "बचे", "pahunch" to "पहुँच",
            "garam" to "गरम", "thanda" to "ठंडा", "kaafi" to "काफ़ी", "kafi" to "काफ़ी",
            "jao" to "जाओ", "aao" to "आओ", "lao" to "लाओ", "khao" to "खाओ", "piyo" to "पियो",
            "socho" to "सोचो", "soch" to "सोच", "dhyan" to "ध्यान", "khush" to "खुश", "dukhi" to "दुखी",
            "mubarak" to "मुबारक", "shukriya" to "शुक्रिया", "dhanyawad" to "धन्यवाद",
            "namaste" to "नमस्ते", "namaskar" to "नमस्कार",
            "jodo" to "जोड़ो", "hatao" to "हटाओ", "badhao" to "बढ़ाओ", "ghatao" to "घटाओ",
            "chhupao" to "छुपाओ", "chhupa" to "छुपा", "dikhao" to "दिखाओ", "dikha" to "दिखा",
            "rokne" to "रोकने", "dabao" to "दबाओ", "lagao" to "लगाओ", "kholna" to "खोलना",
            "chalna" to "चलना", "behtar" to "बेहतर", "poochho" to "पूछो", "puchho" to "पूछो",
            "samjho" to "समझो", "samjhao" to "समझाओ", "sikho" to "सीखो", "sikhao" to "सिखाओ",
            "batiyaib" to "बतियाइब", "tuhade" to "तुहाड़े", "naal" to "नाल", "vich" to "विच",
            "apn" to "आपन", "aata" to "आता", "aapn" to "आपण", "apun" to "अपुन"
        )

        private val CONTEXTUAL_HINDI_PARTICLES = mapOf(
            "ka" to "का", "ki" to "की", "ke" to "के", "ko" to "को",
            "se" to "से", "ne" to "ने", "mein" to "में", "pe" to "पे",
            "tak" to "तक", "ab" to "अब", "kar" to "कर"
        )

        private val NEIGHBOR_DEVANAGARI_PARTICLES = mapOf(
            "me" to "में", "par" to "पर", "main" to "मैं", "may" to "में",
            "do" to "दो", "de" to "दे", "le" to "ले", "hi" to "ही",
            "band" to "बंद", "kam" to "कम", "din" to "दिन", "bar" to "बार",
            "bas" to "बस", "tab" to "तब", "to" to "तो", "hum" to "हम", "h" to "है"
        )

        fun normalizeForPronunciation(input: String, isEnglishOnly: Boolean = false): String {
            if (input.isBlank()) return ""
            val saimSpoken = if (isEnglishOnly) "Sam" else "सैम"
            val jarvisSpoken = if (isEnglishOnly) "Jarvis" else "जार्विस"
            var text = input
                .replace(Regex("(?i)j\\.?a\\.?r\\.?v\\.?i\\.?s\\.?"), jarvisSpoken)
                .replace(Regex("\\bSAIM\\b"), saimSpoken)
                .replace(Regex("(?i)\\bsaim\\b"), saimSpoken)
                // Time formats: 5:30 PM -> 5 बजकर 30 मिनट P M (Hindi) or 5 30 P M (English)
                .replace(Regex("(?i)\\b(\\d{1,2}):00\\s*(AM|PM)\\b")) { m ->
                    val hr = m.groupValues[1]
                    val ap = m.groupValues[2].uppercase().toCharArray().joinToString(" ")
                    if (isEnglishOnly) "$hr o clock $ap" else "$hr बजे $ap"
                }
                .replace(Regex("(?i)\\b(\\d{1,2}):(\\d{2})\\s*(AM|PM)\\b")) { m ->
                    val hr = m.groupValues[1]
                    val min = m.groupValues[2]
                    val ap = m.groupValues[3].uppercase().toCharArray().joinToString(" ")
                    if (isEnglishOnly) "$hr $min $ap" else "$hr बजकर $min मिनट $ap"
                }
                .replace(Regex("\\b(\\d{1,2}):(\\d{2})\\b")) { m ->
                    val hr = m.groupValues[1]
                    val min = m.groupValues[2]
                    if (isEnglishOnly) "$hr $min" else "$hr बजकर $min मिनट"
                }
                // Currency
                .replace(Regex("₹\\s*(\\d+(?:\\.\\d+)?)")) { m ->
                    if (isEnglishOnly) "${m.groupValues[1]} rupees" else "${m.groupValues[1]} रुपये"
                }
                .replace(Regex("(?i)\\bRs\\.?\\s*(\\d+(?:\\.\\d+)?)\\b")) { m ->
                    if (isEnglishOnly) "${m.groupValues[1]} rupees" else "${m.groupValues[1]} रुपये"
                }
                .replace(Regex("\\$\\s*(\\d+(?:\\.\\d+)?)")) { m ->
                    if (isEnglishOnly) "${m.groupValues[1]} dollars" else "${m.groupValues[1]} डॉलर"
                }
                // Percentages, degrees, units
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*%"), "$1 percent")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*°\\s*C\\b", RegexOption.IGNORE_CASE), "$1 degree celsius")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*°\\s*F\\b", RegexOption.IGNORE_CASE), "$1 degree fahrenheit")
                .replace("°", " degree ")
                .replace(Regex("\\b(\\d+)\\s*hrs?\\.?\\b", RegexOption.IGNORE_CASE), "$1 hour")
                .replace(Regex("\\b(\\d+)\\s*mins?\\.?\\b", RegexOption.IGNORE_CASE), "$1 minute")
                .replace(Regex("\\b(\\d+)\\s*secs?\\.?\\b", RegexOption.IGNORE_CASE), "$1 second")
                .replace(Regex("\\b(\\d+)\\s*ms\\b", RegexOption.IGNORE_CASE), "$1 millisecond")
                .replace(Regex("\\b(\\d+(?:\\.\\d+)?)\\s*km/h\\b", RegexOption.IGNORE_CASE), "$1 kilometer per hour")
                .replace(Regex("\\b(\\d+(?:\\.\\d+)?)\\s*km\\b", RegexOption.IGNORE_CASE), "$1 kilometer")
                .replace(Regex("\\b(\\d+(?:\\.\\d+)?)\\s*kg\\b", RegexOption.IGNORE_CASE), "$1 kilogram")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*GB\\b"), "$1 G B")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*MB\\b"), "$1 M B")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*KB\\b"), "$1 K B")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*TB\\b"), "$1 T B")
                .replace(Regex("\\bOK\\b"), if (isEnglishOnly) "okay" else "ओके")
                .replace(Regex("\\bDND\\b"), if (isEnglishOnly) "Do Not Disturb" else "डू नॉट डिस्टर्ब")
                .replace(Regex("\\bSOS\\b"), if (isEnglishOnly) "S O S" else "एस ओ एस")
                .replace(Regex("\\bOTP\\b"), if (isEnglishOnly) "O T P" else "ओ टी पी")
                .replace(Regex("\\bSMS\\b"), if (isEnglishOnly) "S M S" else "एस एम एस")
                .replace(Regex("\\bAPK\\b"), if (isEnglishOnly) "A P K" else "ए पी के")
                .replace(Regex("\\bPDF\\b"), if (isEnglishOnly) "P D F" else "पी डी एफ")
                .replace(Regex("\\bUSB\\b"), if (isEnglishOnly) "U S B" else "यू एस बी")
                .replace(Regex("\\bGPS\\b"), if (isEnglishOnly) "G P S" else "जी पी एस")
                .replace(Regex("\\bAPI\\b"), if (isEnglishOnly) "A P I" else "ए पी आई")
                .replace(Regex("\\bURL\\b"), if (isEnglishOnly) "U R L" else "यू आर एल")
                .replace(Regex("\\bTTS\\b"), if (isEnglishOnly) "T T S" else "टी टी एस")
                .replace(Regex("\\bSTT\\b"), if (isEnglishOnly) "S T T" else "एस टी टी")
                .replace(Regex("\\bUI\\b"), if (isEnglishOnly) "U I" else "यू आई")
                .replace(Regex("\\bAI\\b"), if (isEnglishOnly) "A I" else "ए आई")
                .replace(Regex("(?i)\\bwi-?fi\\b"), if (isEnglishOnly) "Wi-Fi" else "वाईफाई")
                .replace(Regex("\\bAM\\b"), "A M")
                .replace(Regex("\\bPM\\b"), "P M")
                .replace(" & ", if (isEnglishOnly) " and " else " और ")
                .replace(Regex("(?<=\\p{L})/(?=\\p{L})"), " ")

            if (!isEnglishOnly) {
                text = convertHinglishWordsToDevanagari(text)
            }
            return text.replace(Regex("\\s+"), " ").trim()
        }

        private fun convertHinglishWordsToDevanagari(input: String): String {
            // Pass 1: Replace unambiguous Romanized Hindi words with native Devanagari
            val pass1 = WORD_REGEX.replace(input) { match ->
                UNAMBIGUOUS_HINDI_MAP[match.value.lowercase()] ?: match.value
            }

            // Pass 2: Replace contextual Hindi particles only if the sentence has Devanagari context
            val hasDevanagari = pass1.any { it in '\u0900'..'\u097F' }
            if (!hasDevanagari) return pass1

            val tokens = Regex("([A-Za-z\\u0900-\\u097F]+|[^A-Za-z\\u0900-\\u097F]+)").findAll(pass1)
                .map { it.value }
                .toMutableList()

            fun prevWord(idx: Int): String {
                var i = idx - 1
                while (i >= 0) {
                    if (tokens[i].any { it.isLetter() }) return tokens[i]
                    i--
                }
                return ""
            }

            fun nextWord(idx: Int): String {
                var i = idx + 1
                while (i < tokens.size) {
                    if (tokens[i].any { it.isLetter() }) return tokens[i]
                    i++
                }
                return ""
            }

            for (i in tokens.indices) {
                val tok = tokens[i]
                if (!tok.all { it in 'A'..'Z' || it in 'a'..'z' }) continue
                val low = tok.lowercase()

                val mapped = CONTEXTUAL_HINDI_PARTICLES[low]
                if (mapped != null) {
                    tokens[i] = mapped
                    continue
                }

                val neighborCandidate = NEIGHBOR_DEVANAGARI_PARTICLES[low]
                if (neighborCandidate != null) {
                    val prev = prevWord(i)
                    val next = nextWord(i)
                    val prevHasDev = prev.any { it in '\u0900'..'\u097F' }
                    val nextHasDev = next.any { it in '\u0900'..'\u097F' }
                    if (low == "me" && prev.lowercase() in ENGLISH_ME_VERBS) continue
                    if (prevHasDev || nextHasDev) {
                        tokens[i] = neighborCandidate
                    }
                }
            }
            return tokens.joinToString("")
        }
    }

    fun shutdown() {
        stopSpeaking()
        runCatching { androidTts?.shutdown() }
    }
}
