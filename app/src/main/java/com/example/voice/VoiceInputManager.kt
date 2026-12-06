package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

class VoiceInputManager(
    private val context: Context,
    private val onWakeAudioCaptured: ((ShortArray) -> Unit)? = null,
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

    private val pcmRingBuffer = PcmRingBuffer(capacity = 16000 * 2 + 6400)
    private var voskModel: Model? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var voskStartJob: Job? = null
    private var commandStartJob: Job? = null
    private var downloadJob: Job? = null

    private var wakeWord = "saim"
    private var stopWord = "stop"
    private var recognitionLanguage = "en-IN"
    private var partialStabilityJob: Job? = null
    private var lastPartialText = ""
    private var lastTranscriptEmitMs = 0L
    private var mutedStreamsSaved = false
    private var savedNotifVol = -1
    private var savedSystemVol = -1

    @Volatile
    private var isWakingUp = false

    @Volatile
    private var isConversationActive = false

    @Volatile
    private var isSuspendedForVoicePrint = false

    @Volatile
    private var silentListenAttempts = 0

    @Volatile
    private var transientErrorRetries = 0

    @Volatile
    private var voskBusyRetries = 0

    @Volatile
    private var lastWakeTriggerMs = 0L

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    @Volatile
    private var isManuallyStopped = false

    private val wakeSessionEpoch = AtomicInteger(0)

    private val _isListeningEngineRunning = MutableStateFlow(false)
    val isListeningEngineRunning: StateFlow<Boolean> = _isListeningEngineRunning.asStateFlow()

    private val _voskDownloadProgress = MutableStateFlow<String?>(null)
    val voskDownloadProgress: StateFlow<String?> = _voskDownloadProgress.asStateFlow()

    fun setWakeWord(word: String) {
        wakeWord = word.lowercase().trim().ifBlank { "saim" }
    }

    fun setStopWord(word: String) {
        stopWord = word.lowercase().trim().ifBlank { "stop" }
    }

    fun setRecognitionLanguage(styleKey: String) {
        recognitionLanguage = when (styleKey) {
            "SHUDDH_HINDI", "BHOJPURI", "HARYANVI", "PUNJABI_MIX", "MARATHI_MIX" -> "hi-IN"
            else -> "en-IN"
        }
    }

    fun enableWakeWordAfterCommand(wake: String) {
        setWakeWord(wake)
        isManuallyStopped = false
        _isListeningEngineRunning.value = true
    }

    suspend fun suspendMicForEnrollment() {
        isSuspendedForVoicePrint = true
        commandStartJob?.cancel()
        partialStabilityJob?.cancel()
        stopGoogleRecognition()
        restoreBeepStreams()
        withContext(Dispatchers.IO) {
            stopVoskInternal()
        }
        delay(200L)
    }

    fun resumeMicAfterEnrollment() {
        isSuspendedForVoicePrint = false
        if (!isManuallyStopped && _isListeningEngineRunning.value && !isConversationActive) {
            val epoch = wakeSessionEpoch.incrementAndGet()
            val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
            if (isValidVoskModelDir(modelDir)) {
                startVoskWithModel(modelDir, initialDelayMs = 180L, expectedEpoch = epoch)
            } else {
                startAlwaysOnWakeWord(wakeWord)
            }
        }
    }

    fun startAlwaysOnWakeWord(wake: String) {
        setWakeWord(wake)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
            return
        }
        isManuallyStopped = false
        isSuspendedForVoicePrint = false
        _isListeningEngineRunning.value = true
        isWakingUp = false
        isConversationActive = false
        silentListenAttempts = 0
        val epoch = wakeSessionEpoch.incrementAndGet()
        val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
        if (isValidVoskModelDir(modelDir)) {
            startVoskWithModel(modelDir, expectedEpoch = epoch)
        } else {
            downloadVoskModelAsync(File(context.filesDir, "vosk"), epoch) { loadedDir ->
                if (loadedDir != null &&
                    !isManuallyStopped &&
                    wakeSessionEpoch.get() == epoch &&
                    _isListeningEngineRunning.value &&
                    !isConversationActive &&
                    !isSuspendedForVoicePrint
                ) {
                    startVoskWithModel(loadedDir, expectedEpoch = epoch)
                }
            }
        }
    }

    fun wakeImmediatelyForCommand(followUpSeconds: Int = 25, keepWakeArmedAfter: Boolean = false) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
            return
        }
        if (keepWakeArmedAfter) {
            isManuallyStopped = false
            _isListeningEngineRunning.value = true
        }
        // Invalidate any stale wake-engine epoch so Vosk cannot restart itself over command capture
        wakeSessionEpoch.incrementAndGet()
        isWakingUp = true
        isConversationActive = true
        silentListenAttempts = 0
        transientErrorRetries = 0
        lastWakeTriggerMs = SystemClock.elapsedRealtime()
        vibrate40ms()
        OrbStateBus.setRunState(JarvisRunState.WAKE, "Sun raha hu...")

        commandStartJob?.cancel()
        commandStartJob = scope.launch {
            stopGoogleRecognition()
            withContext(Dispatchers.IO) {
                stopVoskInternal()
            }
            // Wait 220ms so Android AudioRecord releases hardware cleanly before SpeechRecognizer opens
            delay(220L)
            isWakingUp = false
            if (isConversationActive && !isSuspendedForVoicePrint) {
                startGoogleCommandRecognition(delayBeforeStartMs = 0L)
            }
        }
    }

    fun pauseForSpeech() {
        commandStartJob?.cancel()
        stopGoogleRecognition()
        restoreBeepStreams()
        scope.launch(Dispatchers.IO) {
            stopVoskInternal()
        }
    }

    fun resumeAfterSpeech(followUpSeconds: Int = 25) {
        if (isSuspendedForVoicePrint) return
        if (isConversationActive) {
            // Reset consecutive silent attempt count whenever a turn finishes and resume continuous listening
            silentListenAttempts = 0
            transientErrorRetries = 0
            startGoogleCommandRecognition(delayBeforeStartMs = 160L)
            return
        }
        if (isManuallyStopped || !_isListeningEngineRunning.value) {
            OrbStateBus.setRunState(JarvisRunState.IDLE, if (isManuallyStopped || !_isListeningEngineRunning.value) "Wake word OFF" else "Ready")
            return
        }
        val epoch = wakeSessionEpoch.incrementAndGet()
        val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
        if (isValidVoskModelDir(modelDir)) {
            startVoskWithModel(modelDir, initialDelayMs = 240L, expectedEpoch = epoch)
        } else {
            startAlwaysOnWakeWord(wakeWord)
        }
    }

    fun ensureResumeIfConversationIdle(isSpeaking: Boolean) {
        if (isSpeaking || isSuspendedForVoicePrint) return
        if (isConversationActive && speechRecognizer == null && commandStartJob?.isActive != true) {
            resumeAfterSpeech()
        } else if (!isConversationActive && !isManuallyStopped && _isListeningEngineRunning.value && voskStartJob?.isActive != true) {
            resumeAfterSpeech()
        }
    }

    fun endConversationToStandby() {
        isConversationActive = false
        silentListenAttempts = 0
        transientErrorRetries = 0
        commandStartJob?.cancel()
        stopGoogleRecognition()
        restoreBeepStreams()
        if (isSuspendedForVoicePrint) return
        if (!isManuallyStopped && _isListeningEngineRunning.value) {
            val epoch = wakeSessionEpoch.incrementAndGet()
            val modelDir = File(context.filesDir, "vosk/vosk-model-small-en-us-0.15")
            if (isValidVoskModelDir(modelDir)) {
                startVoskWithModel(modelDir, initialDelayMs = 240L, expectedEpoch = epoch)
            } else {
                startAlwaysOnWakeWord(wakeWord)
            }
        } else {
            OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word OFF")
        }
    }

    fun stopAll() {
        isManuallyStopped = true
        wakeSessionEpoch.incrementAndGet()
        _isListeningEngineRunning.value = false
        isWakingUp = false
        isConversationActive = false
        silentListenAttempts = 0
        transientErrorRetries = 0
        mainHandler.removeCallbacksAndMessages(null)
        commandStartJob?.cancel()
        partialStabilityJob?.cancel()
        downloadJob?.cancel()
        _voskDownloadProgress.value = null
        // Synchronously abort any blocking AudioRecord.read() immediately before launching IO cleanup
        val curRecorder = activeAudioRecord
        activeAudioRecord = null
        runCatching { curRecorder?.stop() }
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

    private fun startVoskWithModel(
        modelDir: File,
        initialDelayMs: Long = 0L,
        expectedEpoch: Int = wakeSessionEpoch.get()
    ) {
        val oldJob = voskStartJob
        voskStartJob = scope.launch(Dispatchers.IO) {
            var recorder: AudioRecord? = null
            var rec: Recognizer? = null
            try {
                oldJob?.cancelAndJoin()
                if (initialDelayMs > 0L) delay(initialDelayMs)
                if (isManuallyStopped ||
                    wakeSessionEpoch.get() != expectedEpoch ||
                    !_isListeningEngineRunning.value ||
                    isConversationActive ||
                    isWakingUp ||
                    isSuspendedForVoicePrint
                ) {
                    return@launch
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
                    return@launch
                }

                if (voskModel == null) {
                    OrbStateBus.setRunState(JarvisRunState.IDLE, "Loading wake engine...")
                    voskModel = Model(modelDir.absolutePath)
                }

                if (isManuallyStopped || wakeSessionEpoch.get() != expectedEpoch || !_isListeningEngineRunning.value) {
                    return@launch
                }

                val sampleRate = 16000
                val minBufBytes = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(3200)

                val audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufBytes * 2
                )
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { audioRecord.release() }
                    throw IllegalStateException("AudioRecord busy")
                }
                recorder = audioRecord
                activeAudioRecord = audioRecord
                rec = Recognizer(voskModel, sampleRate.toFloat())
                pcmRingBuffer.clear()
                audioRecord.startRecording()
                voskBusyRetries = 0
                if (isManuallyStopped || wakeSessionEpoch.get() != expectedEpoch || !_isListeningEngineRunning.value) {
                    return@launch
                }
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake '$wakeWord' ON — bolo '$wakeWord'")

                val chunk = ShortArray((minBufBytes / 2).coerceIn(800, 3200))
                var chunkCounter = 0
                while (
                    isActive &&
                    !isManuallyStopped &&
                    wakeSessionEpoch.get() == expectedEpoch &&
                    _isListeningEngineRunning.value &&
                    !isConversationActive &&
                    !isWakingUp &&
                    !isSuspendedForVoicePrint
                ) {
                    val read = audioRecord.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        if (isManuallyStopped || wakeSessionEpoch.get() != expectedEpoch || !_isListeningEngineRunning.value) {
                            break
                        }
                        pcmRingBuffer.write(chunk, read)
                        val isEnd = rec.acceptWaveForm(chunk, read)
                        chunkCounter++
                        if (isEnd) {
                            checkWakeHypothesis(rec.result, expectedEpoch)
                        } else if (chunkCounter % 2 == 0) {
                            checkWakeHypothesis(rec.partialResult, expectedEpoch)
                        }
                    } else if (read < 0) {
                        delay(40L)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isManuallyStopped &&
                    wakeSessionEpoch.get() == expectedEpoch &&
                    !isSuspendedForVoicePrint &&
                    voskBusyRetries < 2 &&
                    _isListeningEngineRunning.value &&
                    !isConversationActive
                ) {
                    voskBusyRetries++
                    delay(450L)
                    startVoskWithModel(modelDir, expectedEpoch = expectedEpoch)
                } else if (!isManuallyStopped &&
                    wakeSessionEpoch.get() == expectedEpoch &&
                    !isSuspendedForVoicePrint &&
                    _isListeningEngineRunning.value &&
                    !isConversationActive
                ) {
                    OrbStateBus.setRunState(JarvisRunState.ERROR, "Wake mic: ${e.message ?: "Busy"}")
                }
            } finally {
                if (activeAudioRecord === recorder) activeAudioRecord = null
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { rec?.close() }
            }
        }
    }

    private fun checkWakeHypothesis(jsonStr: String?, expectedEpoch: Int) {
        if (jsonStr.isNullOrBlank() ||
            isManuallyStopped ||
            wakeSessionEpoch.get() != expectedEpoch ||
            isWakingUp ||
            isConversationActive ||
            !_isListeningEngineRunning.value ||
            isSuspendedForVoicePrint
        ) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeTriggerMs < 1800L) return

        val text = runCatching {
            val obj = JSONObject(jsonStr)
            obj.optString("partial").ifBlank { obj.optString("text") }
        }.getOrDefault("")

        if (matchesWakeWord(text, wakeWord)) {
            isWakingUp = true
            lastWakeTriggerMs = now
            val wakePcm = pcmRingBuffer.snapshotLast(16000 * 2)
            mainHandler.post {
                if (isManuallyStopped || wakeSessionEpoch.get() != expectedEpoch || !_isListeningEngineRunning.value) {
                    isWakingUp = false
                    return@post
                }
                onWakeAudioCaptured?.invoke(wakePcm)
                if (!JarvisService.isRunning) {
                    runCatching { JarvisService.start(context) }
                }
                wakeImmediatelyForCommand(keepWakeArmedAfter = true)
            }
        }
    }

    private suspend fun stopVoskInternal() {
        val curRecorder = activeAudioRecord
        activeAudioRecord = null
        runCatching { curRecorder?.stop() }
        val job = voskStartJob
        voskStartJob = null
        try {
            job?.cancelAndJoin()
        } catch (_: Exception) {
        }
    }

    private fun startGoogleCommandRecognition(delayBeforeStartMs: Long = 0L) {
        commandStartJob?.cancel()
        commandStartJob = scope.launch {
            val hadExisting = speechRecognizer != null
            stopGoogleRecognition()
            val waitMs = maxOf(delayBeforeStartMs, if (hadExisting) 140L else 0L)
            if (waitMs > 0L) delay(waitMs)
            if (!isConversationActive) return@launch

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                isConversationActive = false
                OrbStateBus.setRunState(JarvisRunState.ERROR, "SpeechRecognizer unavailable")
                return@launch
            }

            muteBeepStreams()
            val attemptNum = (silentListenAttempts + 1).coerceAtMost(MAX_SILENT_LISTEN_RETRIES)
            val listenLabel = if (attemptNum <= 1) "Sun raha hu..." else "Sun raha hu ($attemptNum/$MAX_SILENT_LISTEN_RETRIES)..."
            OrbStateBus.setRunState(JarvisRunState.LISTENING, listenLabel)
            lastTranscriptEmitMs = 0L
            lastPartialText = ""
            OrbStateBus.setTranscript("")

            try {
                val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                speechRecognizer = recognizer
                var sessionHandled = false

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        transientErrorRetries = 0
                        OrbStateBus.setRunState(JarvisRunState.LISTENING, listenLabel)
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
                        if (sessionHandled || !isConversationActive) return
                        sessionHandled = true
                        partialStabilityJob?.cancel()
                        restoreBeepStreams()
                        OrbStateBus.setAudioLevel(0f)
                        stopGoogleRecognition()

                        val isSilentTimeout = error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            error == SpeechRecognizer.ERROR_NO_MATCH
                        val isTransientMicHandoff = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_CLIENT ||
                            error == SpeechRecognizer.ERROR_AUDIO ||
                            error == 11 // ERROR_SERVER_DISCONNECTED on newer APIs

                        when {
                            isSilentTimeout -> {
                                silentListenAttempts++
                                if (silentListenAttempts < MAX_SILENT_LISTEN_RETRIES) {
                                    startGoogleCommandRecognition(delayBeforeStartMs = 160L)
                                } else {
                                    endConversationToStandby()
                                }
                            }
                            isTransientMicHandoff && transientErrorRetries < 3 -> {
                                // Recover silently from Android mic-handoff error after wake word
                                transientErrorRetries++
                                startGoogleCommandRecognition(delayBeforeStartMs = 320L)
                            }
                            else -> {
                                OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic retry ($error)")
                                commandStartJob = scope.launch {
                                    delay(900L)
                                    silentListenAttempts++
                                    if (isConversationActive && silentListenAttempts < MAX_SILENT_LISTEN_RETRIES) {
                                        transientErrorRetries = 0
                                        startGoogleCommandRecognition(delayBeforeStartMs = 0L)
                                    } else {
                                        endConversationToStandby()
                                    }
                                }
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (sessionHandled) return
                        sessionHandled = true
                        partialStabilityJob?.cancel()
                        restoreBeepStreams()
                        OrbStateBus.setAudioLevel(0f)
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        stopGoogleRecognition()
                        if (text.isNotBlank()) {
                            handleCapturedUtterance(text)
                        } else if (isConversationActive) {
                            silentListenAttempts++
                            if (silentListenAttempts < MAX_SILENT_LISTEN_RETRIES) {
                                startGoogleCommandRecognition(delayBeforeStartMs = 160L)
                            } else {
                                endConversationToStandby()
                            }
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (sessionHandled || !isConversationActive) return
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        if (partial.isNotBlank() && partial != lastPartialText) {
                            lastPartialText = partial
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastTranscriptEmitMs >= 140L) {
                                lastTranscriptEmitMs = now
                                OrbStateBus.setTranscript(partial)
                            }
                            partialStabilityJob?.cancel()
                            partialStabilityJob = scope.launch {
                                delay(1450L)
                                if (sessionHandled || !isConversationActive) return@launch
                                val committed = lastPartialText
                                if (committed.isNotBlank()) {
                                    sessionHandled = true
                                    restoreBeepStreams()
                                    OrbStateBus.setAudioLevel(0f)
                                    stopGoogleRecognition()
                                    handleCapturedUtterance(committed)
                                }
                            }
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, recognitionLanguage)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
                }
                recognizer.startListening(intent)
            } catch (e: Exception) {
                stopGoogleRecognition()
                restoreBeepStreams()
                if (transientErrorRetries < 2 && isConversationActive) {
                    transientErrorRetries++
                    startGoogleCommandRecognition(delayBeforeStartMs = 300L)
                } else {
                    endConversationToStandby()
                }
            }
        }
    }

    private fun handleCapturedUtterance(text: String) {
        OrbStateBus.setTranscript(text)
        silentListenAttempts = 0
        transientErrorRetries = 0
        if (isExitConversationCommand(text)) {
            isConversationActive = false
        }
        onFinalUtterance(text)
    }

    private fun isExitConversationCommand(rawText: String): Boolean =
        matchesStopWord(rawText, stopWord)

    private fun stopGoogleRecognition() {
        partialStabilityJob?.cancel()
        val rec = speechRecognizer
        speechRecognizer = null
        try {
            rec?.cancel()
            rec?.destroy()
        } catch (_: Exception) {
        }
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

    private fun downloadVoskModelAsync(targetBaseDir: File, expectedEpoch: Int, onDone: (File?) -> Unit) {
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch(Dispatchers.IO) {
            try {
                if (isManuallyStopped || wakeSessionEpoch.get() != expectedEpoch || !_isListeningEngineRunning.value) {
                    return@launch
                }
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
        const val MAX_SILENT_LISTEN_RETRIES = 4

        private val STOP_PHRASES = setOf(
            "stop", "stop listening", "stop saim", "saim stop", "stop jarvis", "jarvis stop",
            "bye", "ok bye", "okay bye", "goodbye", "exit", "sleep", "go to sleep",
            "band ho ja", "band ho jao", "band karo", "chup ho ja", "chup ho jao",
            "chup raho", "bas karo", "bas kar", "ruko", "ruk ja", "ruk jao",
            "sunna band karo", "sunna band kar", "listen band karo", "mat suno", "ab mat suno",
            "so ja", "so jao", "please stop",
            "स्टॉप", "स्टॉप लिसनिंग", "बंद हो जाओ", "बंद हो जा", "बंद करो",
            "चुप हो जाओ", "चुप हो जा", "चुप रहो", "सो जाओ", "सो जा",
            "सुनना बंद करो", "सुनना बंद कर", "मत सुनो", "बस करो", "रुक जाओ", "रुक जा", "बाय"
        )

        fun matchesStopWord(rawText: String, configuredStopWord: String = "stop"): Boolean {
            val clean = rawText.lowercase()
                .trim()
                .trimEnd('.', '!', '?', '।', ',')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.isBlank()) return false

            val custom = configuredStopWord.lowercase()
                .trim()
                .trimEnd('.', '!', '?', '।', ',')
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { "stop" }

            if (clean == custom ||
                clean == "saim $custom" ||
                clean == "$custom saim" ||
                clean == "sam $custom" ||
                clean == "$custom sam" ||
                clean == "please $custom" ||
                clean == "$custom please" ||
                clean == "$custom listening"
            ) {
                return true
            }
            if (clean in STOP_PHRASES) return true
            return STOP_PHRASES.any { phrase ->
                phrase.length >= 6 && clean.contains(phrase) &&
                    !clean.contains("music") && !clean.contains("gaana") && !clean.contains("gana") &&
                    !clean.contains("song") && !clean.contains("timer") && !clean.contains("alarm")
            }
        }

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
