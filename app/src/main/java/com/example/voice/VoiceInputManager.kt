package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import com.example.service.JarvisService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class VoiceInputManager(
    private val context: Context,
    private val onFinalUtterance: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager: AudioManager? =
        runCatching { context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var voskModel: Model? = null
    private var voskService: SpeechService? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var voskStartJob: Job? = null
    private var downloadJob: Job? = null

    private var wakeWord = "saim"
    private var followUpWindowUntilMs = 0L
    private var partialStabilityJob: Job? = null
    private var lastPartialText = ""
    private var lastTranscriptEmitMs = 0L
    private var mutedStreamsSaved = false
    private var savedNotifVol = -1
    private var savedSystemVol = -1

    @Volatile
    private var isWakingUp = false

    @Volatile
    private var lastWakeTriggerMs = 0L

    private val _isListeningEngineRunning = MutableStateFlow(false)
    val isListeningEngineRunning: StateFlow<Boolean> = _isListeningEngineRunning.asStateFlow()

    private val _voskDownloadProgress = MutableStateFlow<String?>(null)
    val voskDownloadProgress: StateFlow<String?> = _voskDownloadProgress.asStateFlow()

    fun setWakeWord(word: String) {
        wakeWord = word.lowercase().trim().ifBlank { "saim" }
    }

    fun enableWakeWordAfterCommand(wake: String) {
        setWakeWord(wake)
        _isListeningEngineRunning.value = true
    }

    fun startAlwaysOnWakeWord(wake: String) {
        setWakeWord(wake)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
            return
        }
        _isListeningEngineRunning.value = true
        isWakingUp = false
        val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
        if (isValidVoskModelDir(modelDir)) {
            startVoskWithModel(modelDir)
        } else {
            downloadVoskModelAsync(File(context.filesDir, "vosk")) { loadedDir ->
                if (loadedDir != null && _isListeningEngineRunning.value) {
                    startVoskWithModel(loadedDir)
                }
            }
        }
    }

    fun wakeImmediatelyForCommand(followUpSeconds: Int = 25, keepWakeArmedAfter: Boolean = false) {
        if (keepWakeArmedAfter) {
            _isListeningEngineRunning.value = true
        }
        isWakingUp = true
        lastWakeTriggerMs = SystemClock.elapsedRealtime()
        vibrate40ms()
        OrbStateBus.setRunState(JarvisRunState.WAKE, "Sun raha hoon...")
        followUpWindowUntilMs = System.currentTimeMillis() + (followUpSeconds * 1000L)

        scope.launch {
            withContext(Dispatchers.IO) {
                stopVoskInternal()
            }
            delay(80L)
            isWakingUp = false
            startGoogleCommandRecognition()
        }
    }

    fun pauseForSpeech() {
        stopGoogleRecognition()
        restoreBeepStreams()
        scope.launch(Dispatchers.IO) {
            stopVoskInternal()
        }
    }

    fun resumeAfterSpeech(followUpSeconds: Int = 25) {
        if (!_isListeningEngineRunning.value) return
        if (System.currentTimeMillis() < followUpWindowUntilMs) {
            startGoogleCommandRecognition()
        } else {
            val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
            if (isValidVoskModelDir(modelDir)) {
                startVoskWithModel(modelDir)
            } else {
                startAlwaysOnWakeWord(wakeWord)
            }
        }
    }

    fun stopAll() {
        _isListeningEngineRunning.value = false
        isWakingUp = false
        followUpWindowUntilMs = 0L
        partialStabilityJob?.cancel()
        voskStartJob?.cancel()
        downloadJob?.cancel()
        stopGoogleRecognition()
        restoreBeepStreams()
        scope.launch(Dispatchers.IO) {
            stopVoskInternal()
        }
        OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word OFF")
    }

    private fun isValidVoskModelDir(dir: File): Boolean =
        dir.exists() &&
            File(dir, "conf/mfcc.conf").exists() &&
            File(dir, "am/final.mdl").exists()

    private fun startVoskWithModel(modelDir: File) {
        voskStartJob?.cancel()
        voskStartJob = scope.launch(Dispatchers.IO) {
            try {
                stopVoskInternal()
                if (!_isListeningEngineRunning.value) return@launch
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
                    return@launch
                }

                if (voskModel == null) {
                    OrbStateBus.setRunState(JarvisRunState.IDLE, "Loading wake engine...")
                    voskModel = Model(modelDir.absolutePath)
                }

                // Open-vocabulary small English model avoids [unk] swallowing Indian-accent "Jarvis"
                val rec = Recognizer(voskModel, 16000.0f)
                val service = SpeechService(rec, 16000.0f)
                voskService = service
                service.startListening(object : VoskListener {
                    override fun onPartialResult(hypothesis: String?) {
                        checkWakeHypothesis(hypothesis)
                    }

                    override fun onResult(hypothesis: String?) {
                        checkWakeHypothesis(hypothesis)
                    }

                    override fun onFinalResult(hypothesis: String?) {
                        checkWakeHypothesis(hypothesis)
                    }

                    override fun onError(exception: Exception?) {
                        val msg = exception?.localizedMessage ?: "Mic busy"
                        OrbStateBus.setRunState(JarvisRunState.ERROR, "Wake mic: $msg")
                        if (_isListeningEngineRunning.value && !isWakingUp) {
                            mainHandler.postDelayed({
                                if (_isListeningEngineRunning.value && !isWakingUp) {
                                    startAlwaysOnWakeWord(wakeWord)
                                }
                            }, 1800L)
                        }
                    }

                    override fun onTimeout() {
                        if (_isListeningEngineRunning.value && !isWakingUp) {
                            startAlwaysOnWakeWord(wakeWord)
                        }
                    }
                })
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake '$wakeWord' ON — bolo '$wakeWord'")
            } catch (e: Exception) {
                OrbStateBus.setRunState(JarvisRunState.ERROR, "Vosk init fail: ${e.message}")
            }
        }
    }

    private fun checkWakeHypothesis(jsonStr: String?) {
        if (jsonStr.isNullOrBlank() || isWakingUp || !_isListeningEngineRunning.value) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeTriggerMs < 2000L) return

        val text = runCatching {
            val obj = JSONObject(jsonStr)
            obj.optString("partial").ifBlank { obj.optString("text") }
        }.getOrDefault("")

        if (matchesWakeWord(text, wakeWord)) {
            isWakingUp = true
            lastWakeTriggerMs = now
            mainHandler.post {
                if (!JarvisService.isRunning) {
                    runCatching { JarvisService.start(context) }
                }
                wakeImmediatelyForCommand(keepWakeArmedAfter = true)
            }
        }
    }

    private fun stopVoskInternal() {
        val srv = voskService
        voskService = null
        try {
            srv?.stop()
            srv?.shutdown()
        } catch (_: Exception) {
        }
    }

    private fun startGoogleCommandRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            OrbStateBus.setRunState(JarvisRunState.ERROR, "SpeechRecognizer unavailable")
            return
        }
        muteBeepStreams()
        stopGoogleRecognition()
        OrbStateBus.setRunState(JarvisRunState.LISTENING, "Boliye...")
        lastTranscriptEmitMs = 0L
        lastPartialText = ""
        OrbStateBus.setTranscript("")

        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        speechRecognizer = recognizer

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                OrbStateBus.setRunState(JarvisRunState.LISTENING, "Sun raha hoon...")
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                OrbStateBus.setAudioLevel(normalized)
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                OrbStateBus.setAudioLevel(0f)
            }

            override fun onError(error: Int) {
                partialStabilityJob?.cancel()
                restoreBeepStreams()
                OrbStateBus.setAudioLevel(0f)
                if (_isListeningEngineRunning.value && System.currentTimeMillis() < followUpWindowUntilMs) {
                    if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) {
                        followUpWindowUntilMs = 0L
                        resumeAfterSpeech()
                    } else {
                        OrbStateBus.setRunState(JarvisRunState.ERROR, "MIC err $error")
                        mainHandler.postDelayed({
                            followUpWindowUntilMs = 0L
                            resumeAfterSpeech()
                        }, 1000L)
                    }
                } else {
                    resumeAfterSpeech()
                }
            }

            override fun onResults(results: Bundle?) {
                partialStabilityJob?.cancel()
                restoreBeepStreams()
                OrbStateBus.setAudioLevel(0f)
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                if (text.isNotBlank()) {
                    OrbStateBus.setTranscript(text)
                    onFinalUtterance(text)
                } else {
                    resumeAfterSpeech()
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                if (partial.isNotBlank() && partial != lastPartialText) {
                    lastPartialText = partial
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTranscriptEmitMs >= 140L) {
                        lastTranscriptEmitMs = now
                        OrbStateBus.setTranscript(partial)
                    }
                    partialStabilityJob?.cancel()
                    // 650ms partial stability commit for ultra-low latency
                    partialStabilityJob = scope.launch {
                        delay(650L)
                        val committed = lastPartialText
                        if (committed.isNotBlank()) {
                            OrbStateBus.setTranscript(committed)
                            stopGoogleRecognition()
                            restoreBeepStreams()
                            onFinalUtterance(committed)
                        }
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
        }
        recognizer.startListening(intent)
    }

    private fun stopGoogleRecognition() {
        partialStabilityJob?.cancel()
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private fun muteBeepStreams() {
        if (mutedStreamsSaved) return
        val am = audioManager ?: return
        try {
            savedNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            savedSystemVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
            mutedStreamsSaved = true
        } catch (_: Exception) {
        }
    }

    private fun restoreBeepStreams() {
        if (!mutedStreamsSaved) return
        val am = audioManager ?: return
        try {
            if (savedNotifVol >= 0) am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0)
            if (savedSystemVol >= 0) am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVol, 0)
        } catch (_: Exception) {
        } finally {
            mutedStreamsSaved = false
        }
    }

    private fun vibrate40ms() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION") v.vibrate(40L)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun downloadVoskModelAsync(targetBaseDir: File, onDone: (File?) -> Unit) {
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch(Dispatchers.IO) {
            try {
                _voskDownloadProgress.value = "Downloading wake model..."
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Downloading offline wake model...")
                targetBaseDir.mkdirs()
                val zipFile = File(targetBaseDir, "vosk-en.zip")
                val tempExtractDir = File(targetBaseDir, "vosk-tmp")
                if (tempExtractDir.exists()) tempExtractDir.deleteRecursively()

                val req = Request.Builder()
                    .url("https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip")
                    .build()
                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _voskDownloadProgress.value = null
                        OrbStateBus.setRunState(JarvisRunState.ERROR, "Wake download HTTP ${resp.code}")
                        onDone(null)
                        return@launch
                    }
                    val body = resp.body ?: return@launch
                    val total = body.contentLength().coerceAtLeast(1L)
                    var readTotal = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(zipFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                output.write(buf, 0, r)
                                readTotal += r
                                val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                                _voskDownloadProgress.value = "Wake model $pct%"
                                OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake model $pct%")
                            }
                        }
                    }
                }
                _voskDownloadProgress.value = "Extracting wake model..."
                ZipInputStream(zipFile.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val outFile = File(tempExtractDir, entry.name)
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { zis.copyTo(it) }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                zipFile.delete()

                val extracted = File(tempExtractDir, "vosk-model-small-en-us-0.15")
                val finalDir = File(targetBaseDir, "vosk-model-small-en-us-0.15")
                if (isValidVoskModelDir(extracted)) {
                    if (finalDir.exists()) finalDir.deleteRecursively()
                    extracted.renameTo(finalDir)
                    tempExtractDir.deleteRecursively()
                    _voskDownloadProgress.value = null
                    onDone(finalDir)
                } else {
                    tempExtractDir.deleteRecursively()
                    _voskDownloadProgress.value = null
                    OrbStateBus.setRunState(JarvisRunState.ERROR, "Wake model extract incomplete")
                    onDone(null)
                }
            } catch (e: Exception) {
                _voskDownloadProgress.value = null
                OrbStateBus.setRunState(JarvisRunState.ERROR, "Wake download fail: ${e.message}")
                onDone(null)
            }
        }
    }

    companion object {
        private val SAIM_PHONETIC_VARIANTS = setOf(
            "saim", "saaim", "sam", "syam", "sayam", "sime", "psalm", "saam", "seim"
        )
        private val JARVIS_PHONETIC_VARIANTS = setOf(
            "jarvis", "jervis", "jar vis", "jarvish", "jarves", "javis",
            "garvis", "charvis", "harvis", "darvis", "jargis", "jar this", "jar was", "jar is"
        )

        fun matchesWakeWord(transcript: String, configuredWakeWord: String): Boolean {
            val clean = transcript.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.isBlank()) return false

            val target = configuredWakeWord.lowercase().trim().ifBlank { "saim" }
            val words = clean.split(' ')
            if (words.any { it == target } || (target.length >= 4 && clean.contains(target))) return true

            if (target == "saim") {
                if (words.any { it in SAIM_PHONETIC_VARIANTS }) return true
                if (words.any { w ->
                        w.length in 3..6 &&
                            (w.startsWith('s') || w.startsWith('c')) &&
                            editDistance(w, "saim") <= 1
                    }
                ) {
                    return true
                }
            } else if (target == "jarvis") {
                if (JARVIS_PHONETIC_VARIANTS.any { clean.contains(it) }) return true
                if (words.any { w ->
                        w.length in 5..8 &&
                            (w.startsWith('j') || w.startsWith('g') || w.startsWith('c')) &&
                            editDistance(w, "jarvis") <= 2
                    }
                ) {
                    return true
                }
            } else if (target.length >= 4) {
                val maxDist = if (target.length >= 6) 2 else 1
                if (words.any { w -> editDistance(w, target) <= maxDist }) return true
            }
            return false
        }

        private fun editDistance(a: String, b: String): Int {
            val dp = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) dp[i][0] = i
            for (j in 0..b.length) dp[0][j] = j
            for (i in 1..a.length) {
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    dp[i][j] = minOf(
                        dp[i - 1][j] + 1,
                        dp[i][j - 1] + 1,
                        dp[i - 1][j - 1] + cost
                    )
                }
            }
            return dp[a.length][b.length]
        }
    }
}
