package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

class VoiceInputManager(
    private val context: Context,
    private val onFinalUtterance: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager: AudioManager? =
        runCatching { context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()

    private var voskModel: Model? = null
    private var voskService: SpeechService? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private var wakeWord = "jarvis"
    private var followUpWindowUntilMs = 0L
    private var partialStabilityJob: Job? = null
    private var lastPartialText = ""
    private var lastTranscriptEmitMs = 0L
    private var mutedStreamsSaved = false
    private var savedNotifVol = -1
    private var savedSystemVol = -1

    private val _isListeningEngineRunning = MutableStateFlow(false)
    val isListeningEngineRunning: StateFlow<Boolean> = _isListeningEngineRunning.asStateFlow()

    private val _voskDownloadProgress = MutableStateFlow<String?>(null)
    val voskDownloadProgress: StateFlow<String?> = _voskDownloadProgress.asStateFlow()

    fun setWakeWord(word: String) {
        wakeWord = word.lowercase().trim().ifBlank { "jarvis" }
    }

    fun startAlwaysOnWakeWord(wake: String) {
        setWakeWord(wake)
        _isListeningEngineRunning.value = true
        val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
        if (modelDir.exists() && File(modelDir, "conf").exists()) {
            startVoskWithModel(modelDir)
        } else {
            downloadVoskModelAsync(File(context.filesDir, "vosk")) { loadedDir ->
                if (loadedDir != null && _isListeningEngineRunning.value) {
                    startVoskWithModel(loadedDir)
                }
            }
        }
    }

    fun wakeImmediatelyForCommand(followUpSeconds: Int = 25) {
        stopVosk()
        vibrate40ms()
        OrbStateBus.setRunState(JarvisRunState.WAKE, "Sun raha hoon...")
        followUpWindowUntilMs = System.currentTimeMillis() + (followUpSeconds * 1000L)
        mainHandler.postDelayed({
            startGoogleCommandRecognition()
        }, 120L)
    }

    fun pauseForSpeech() {
        stopVosk()
        stopGoogleRecognition()
        restoreBeepStreams()
    }

    fun resumeAfterSpeech(followUpSeconds: Int = 25) {
        if (!_isListeningEngineRunning.value) return
        if (System.currentTimeMillis() < followUpWindowUntilMs) {
            startGoogleCommandRecognition()
        } else {
            val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
            if (modelDir.exists()) startVoskWithModel(modelDir)
            else OrbStateBus.setRunState(JarvisRunState.IDLE)
        }
    }

    fun stopAll() {
        _isListeningEngineRunning.value = false
        partialStabilityJob?.cancel()
        stopVosk()
        stopGoogleRecognition()
        restoreBeepStreams()
        OrbStateBus.setRunState(JarvisRunState.IDLE)
    }

    private fun startVoskWithModel(modelDir: File) {
        scope.launch(Dispatchers.IO) {
            try {
                if (voskModel == null) {
                    voskModel = Model(modelDir.absolutePath)
                }
                val grammar = "[\"$wakeWord\", \"hey $wakeWord\", \"ok $wakeWord\", \"[unk]\"]"
                val rec = Recognizer(voskModel, 16000.0f, grammar)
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
                        OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic/Vosk: ${exception?.message}")
                    }
                    override fun onTimeout() {}
                })
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word '$wakeWord' ready")
            } catch (e: Exception) {
                OrbStateBus.setRunState(JarvisRunState.ERROR, "Vosk init fail: ${e.message}")
            }
        }
    }

    private fun checkWakeHypothesis(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        val text = runCatching {
            val obj = JSONObject(jsonStr)
            obj.optString("partial").ifBlank { obj.optString("text") }
        }.getOrDefault("").lowercase()

        if (text.contains(wakeWord)) {
            mainHandler.post { wakeImmediatelyForCommand() }
        }
    }

    private fun stopVosk() {
        try {
            voskService?.stop()
            voskService?.shutdown()
        } catch (_: Exception) {
        }
        voskService = null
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
                    // Follow-up window timed out silently -> return to wake word listening
                    if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH) {
                        followUpWindowUntilMs = 0L
                        resumeAfterSpeech()
                    } else {
                        OrbStateBus.setRunState(JarvisRunState.ERROR, "MIC err $error")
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
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastTranscriptEmitMs >= 140L) {
                        lastTranscriptEmitMs = now
                        OrbStateBus.setTranscript(partial)
                    }
                    partialStabilityJob?.cancel()
                    // 900ms partial stability commit for ultra-low latency
                    partialStabilityJob = scope.launch {
                        delay(900L)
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
        scope.launch(Dispatchers.IO) {
            try {
                _voskDownloadProgress.value = "Downloading wake model..."
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Downloading offline wake model...")
                targetBaseDir.mkdirs()
                val zipFile = File(targetBaseDir, "vosk-en.zip")
                val req = Request.Builder()
                    .url("https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip")
                    .build()
                OkHttpClient().newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _voskDownloadProgress.value = null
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
                        val outFile = File(targetBaseDir, entry.name)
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
                _voskDownloadProgress.value = null
                onDone(File(targetBaseDir, "vosk-model-small-en-us-0.15"))
            } catch (e: Exception) {
                _voskDownloadProgress.value = null
                OrbStateBus.setRunState(JarvisRunState.ERROR, "Wake download fail: ${e.message}")
                onDone(null)
            }
        }
    }
}
