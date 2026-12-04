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
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private var androidTts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private val sentenceQueue = Channel<Job>(Channel.UNLIMITED)
    private var lastWarningShown = false
    @Volatile
    private var latestConfig = JarvisRuntimeConfig()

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
                    val res = androidTts?.setLanguage(Locale("hi", "IN"))
                    ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                    androidTts?.setSpeechRate(1.08f)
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

    fun enqueueSentence(text: String) {
        val clean = sanitizeForSpeech(text)
        if (clean.isBlank()) return

        val cfg = latestConfig
        val secrets = configStore.getSecrets()
        val voiceId = cfg.elevenLabsVoiceId
        val apiKey = secrets.elevenLabsApiKey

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
                            onWarningMessage("⚠️ ElevenLabs fail ($errMsg) — Android fallback voice use ho rahi hai.")
                        }
                    }
                } else if (!lastWarningShown) {
                    lastWarningShown = true
                    onWarningMessage("⚠️ ElevenLabs Voice ID / Key set nahi hai — Android fallback voice active hai.")
                }
                speakAndroidTts(clean)
            } finally {
                OrbStateBus.setAudioLevel(0f)
                if (sentenceQueue.isEmpty) {
                    _isSpeaking.value = false
                    OrbStateBus.setRunState(JarvisRunState.IDLE)
                }
            }
        }
        sentenceQueue.trySend(playJob)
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
        _isSpeaking.value = false
        OrbStateBus.setAudioLevel(0f)
        OrbStateBus.setRunState(JarvisRunState.IDLE)
    }

    suspend fun testElevenLabsVoice(voiceId: String, apiKey: String): VoiceTestResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext VoiceTestResult(false, "ElevenLabs API key khaali hai.")
        }
        if (voiceId.isBlank()) {
            return@withContext VoiceTestResult(false, "Voice ID paste karo.")
        }
        val (file, error) = fetchElevenLabsAudio("हाँ यार, आवाज़ बिल्कुल तैयार है।", voiceId.trim(), apiKey.trim())
        if (file != null) {
            playMp3File(file)
            file.delete()
            VoiceTestResult(true, "OK — ye Voice ID perfectly kaam kar rahi hai!")
        } else {
            VoiceTestResult(false, error ?: "Unknown error")
        }
    }

    private fun fetchElevenLabsAudio(text: String, voiceId: String, apiKey: String): Pair<File?, String?> {
        return try {
            val url = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=mp3_22050_32"
            val bodyJson = JSONObject().apply {
                put("text", text)
                put("model_id", "eleven_flash_v2_5")
                put("language_code", "hi")
                put("voice_settings", JSONObject().apply {
                    put("stability", 0.4)
                    put("similarity_boost", 0.75)
                    put("style", 0.3)
                    put("use_speaker_boost", true)
                    put("speed", 1.1)
                })
            }
            val req = Request.Builder()
                .url(url)
                .header("xi-api-key", apiKey)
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
                val out = File.createTempFile("jarvis_tts_", ".mp3", context.cacheDir)
                out.writeBytes(bytes)
                out to null
            }
        } catch (e: Exception) {
            null to (e.localizedMessage ?: "Network error")
        }
    }

    private fun mapElevenLabsError(code: Int, rawBody: String): String {
        val lower = rawBody.lowercase()
        return when {
            "voice_not_found" in lower -> "ye ID tumhare account me nahi mili, pehle My Voices me add karo"
            "paid_plan_required" in lower || "library" in lower -> "free plan me library voices API se nahi chalti"
            code == 401 || "invalid_api_key" in lower -> "ElevenLabs API key galat hai"
            "quota_exceeded" in lower || code == 429 -> "ElevenLabs quota khatam ho gaya hai"
            else -> "HTTP $code: ${rawBody.take(120)}"
        }
    }

    private suspend fun playMp3File(file: File) {
        val done = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            try {
                mediaPlayer?.release()
                val mp = MediaPlayer().apply {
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
            .replace(Regex("[*_`#~|]"), " ")
            .replace(Regex("https?://\\S+"), "link")
        val sb = StringBuilder(noMarkdown.length)
        var i = 0
        while (i < noMarkdown.length) {
            val cp = noMarkdown.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isEmojiOrSymbol = cp >= 0x1F000 ||
                (cp in 0x2600..0x27BF) ||
                cp == 0xFE0F ||
                cp == 0x200D
            if (!isEmojiOrSymbol) {
                sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    fun shutdown() {
        stopSpeaking()
        runCatching { androidTts?.shutdown() }
    }
}
