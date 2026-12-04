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
    private var lastWarningShown = false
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

    fun setActiveVoiceIdImmediate(voiceId: String) {
        activeVoiceIdOverride = cleanVoiceId(voiceId)
        lastWarningShown = false
    }

    fun resetWarningState() {
        lastWarningShown = false
    }

    fun enqueueSentence(text: String) {
        val clean = sanitizeForSpeech(text)
        if (clean.isBlank()) return

        activeUtterances.incrementAndGet()
        _isSpeaking.value = true

        val cfg = latestConfig
        val secrets = configStore.getSecrets()
        val voiceId = cleanVoiceId(activeVoiceIdOverride?.takeIf { it.isNotBlank() } ?: cfg.elevenLabsVoiceId)
        val apiKey = cleanSecret(secrets.elevenLabsApiKey)

        // Start ElevenLabs fetch IMMEDIATELY in parallel while previous sentence plays
        val audioFileDeferred = if (voiceId.isNotBlank() && apiKey.isNotBlank()) {
            scope.async { fetchElevenLabsAudio(clean, voiceId, apiKey) }
        } else null

        val playJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            _isSpeaking.value = true
            OrbStateBus.setRunState(JarvisRunState.SPEAKING, "Speaking...")
            OrbStateBus.setAudioLevel(0.65f)
            try {
                if (audioFileDeferred != null) {
                    val (file, errMsg) = audioFileDeferred.await()
                    if (file != null) {
                        lastWarningShown = false
                        playMp3File(file)
                        file.delete()
                        return@launch
                    } else {
                        if (!lastWarningShown) {
                            lastWarningShown = true
                            onWarningMessage("ElevenLabs fail ($errMsg) — Android fallback voice use ho rahi hai.")
                        }
                    }
                } else if (!lastWarningShown) {
                    lastWarningShown = true
                    onWarningMessage("ElevenLabs Voice ID / Key set nahi hai — Android fallback voice active hai.")
                }
                speakAndroidTts(clean)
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
        while (sentenceQueue.tryReceive().isSuccess) {
            // drain pending sentences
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
        lastWarningShown = false
        activeVoiceIdOverride = cleanVoice
        val (file, error) = fetchElevenLabsAudio("Hello! Haan yaar, meri voice bilkul ready hai.", cleanVoice, cleanKey)
        if (file != null) {
            lastWarningShown = false
            playMp3File(file)
            file.delete()
            VoiceTestResult(true, "OK — ye Voice ID aur API Key perfectly kaam kar rahi hai!")
        } else {
            VoiceTestResult(false, error ?: "Unknown ElevenLabs error")
        }
    }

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
                        if (id.isNotBlank()) {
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

    private fun fetchElevenLabsAudio(text: String, voiceId: String, apiKey: String): Pair<File?, String?> {
        val cleanKey = cleanSecret(apiKey)
        val cleanVoice = cleanVoiceId(voiceId)
        if (cleanKey.isBlank() || cleanVoice.isBlank()) {
            return null to "API Key ya Voice ID khaali hai"
        }
        // Use ultra-fast eleven_flash_v2_5 (~75ms) with latency optimization while keeping authentic Voice ID timbre
        val firstAttempt = callTtsEndpoint(
            text = text,
            voiceId = cleanVoice,
            apiKey = cleanKey,
            modelId = "eleven_flash_v2_5",
            outputFormat = "mp3_44100_128"
        )
        if (firstAttempt.first != null) return firstAttempt

        val errLower = firstAttempt.second.orEmpty().lowercase()
        if ("400" in errLower || "403" in errLower || "404" in errLower || "422" in errLower || "model" in errLower || "format" in errLower) {
            val fallbackAttempt = callTtsEndpoint(
                text = text,
                voiceId = cleanVoice,
                apiKey = cleanKey,
                modelId = "eleven_multilingual_v2",
                outputFormat = "mp3_22050_32"
            )
            if (fallbackAttempt.first != null) return fallbackAttempt
        }
        return firstAttempt
    }

    private fun callTtsEndpoint(
        text: String,
        voiceId: String,
        apiKey: String,
        modelId: String,
        outputFormat: String
    ): Pair<File?, String?> {
        return try {
            val url = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=$outputFormat&optimize_streaming_latency=3"
            val bodyJson = JSONObject().apply {
                put("text", text)
                put("model_id", modelId)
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
    }

    private suspend fun speakAndroidTts(text: String) {
        if (!ttsReady || androidTts == null) return
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        if (hasDevanagari && ttsSupportsHiIn) {
            androidTts?.language = Locale("hi", "IN")
        } else if (!hasDevanagari && ttsSupportsEnIn) {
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

    private fun sanitizeForSpeech(raw: String): String {
        val noMarkdown = raw
            .replace(Regex("->|<-|=>|<==>|-->|→|←"), " ")
            .replace(Regex("[{}\\[\\]<>()\\\\]"), " ")
            .replace(Regex("[*_`#~|]"), " ")
            .replace('_', ' ')
            .replace(Regex("https?://\\S+"), "link")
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
        return normalizeForPronunciation(stripped)
    }

    companion object {
        fun normalizeForPronunciation(input: String): String {
            if (input.isBlank()) return ""
            var text = input
                .replace(Regex("(?i)j\\.?a\\.?r\\.?v\\.?i\\.?s\\.?"), "Jarvis")
                .replace(Regex("\\bSAIM\\b"), "Saim")
                .replace(Regex("(?i)\\bsaim\\b"), "Saim")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*%"), "$1 percent")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*°\\s*C\\b", RegexOption.IGNORE_CASE), "$1 degree celsius")
                .replace("°", " degree ")
                .replace(Regex("(\\d+)\\s*hrs?\\b", RegexOption.IGNORE_CASE), "$1 hour")
                .replace(Regex("(\\d+)\\s*mins?\\b", RegexOption.IGNORE_CASE), "$1 minute")
                .replace(Regex("(\\d+)\\s*secs?\\b", RegexOption.IGNORE_CASE), "$1 second")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*GB\\b"), "$1 G B")
                .replace(Regex("(\\d+(?:\\.\\d+)?)\\s*MB\\b"), "$1 M B")
                .replace(Regex("\\bOK\\b"), "okay")
                .replace(Regex("\\bDND\\b"), "Do Not Disturb")
                .replace(Regex("(?<=\\p{L})/(?=\\p{L})"), " ")

            val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
            if (!hasDevanagari) {
                text = text
                    .replace(Regex("\\bkr\\b"), "kar")
                    .replace(Regex("\\bkrna\\b"), "karna")
                    .replace(Regex("\\bkrne\\b"), "karne")
                    .replace(Regex("\\bkrte\\b"), "karte")
                    .replace(Regex("\\bkro\\b"), "karo")
                    .replace(Regex("\\brha\\b"), "raha")
                    .replace(Regex("\\brhi\\b"), "rahi")
                    .replace(Regex("\\brhe\\b"), "rahe")
                    .replace(Regex("\\bmne\\b"), "maine")
                    .replace(Regex("\\bbta\\b"), "bata")
                    .replace(Regex("\\bbtao\\b"), "batao")
                    .replace(Regex("\\bnhi\\b"), "nahi")
                    .replace(Regex("\\bmtlb\\b"), "matlab")
                    .replace(Regex("\\bhoon\\b", RegexOption.IGNORE_CASE), "hu")
                    .replace(Regex("\\bkarun\\b", RegexOption.IGNORE_CASE), "karu")
                    .replace(Regex("\\bjaun\\b", RegexOption.IGNORE_CASE), "jau")
                    .replace(Regex("\\bdekhun\\b", RegexOption.IGNORE_CASE), "dekhu")
                    .replace(Regex("\\bmein\\b", RegexOption.IGNORE_CASE), "may")
                    .replace(Regex("\\bhain\\b", RegexOption.IGNORE_CASE), "hai")
            }
            return text.replace(Regex("\\s+"), " ").trim()
        }
    }

    fun shutdown() {
        stopSpeaking()
        runCatching { androidTts?.shutdown() }
    }
}
