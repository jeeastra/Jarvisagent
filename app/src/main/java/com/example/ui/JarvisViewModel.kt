package com.example.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.accessibility.JarvisAccess
import com.example.accessibility.LiveScreenState
import com.example.ai.AiRouter
import com.example.ai.FastIntentResult
import com.example.ai.FastIntentRouter
import com.example.ai.ModelDiscoveryReport
import com.example.automation.PhoneAgentLoop
import com.example.automation.RecordedStep
import com.example.automation.TaskTrainingManager
import com.example.data.ActivityLogEntity
import com.example.data.AppDatabase
import com.example.data.ChatMessageEntity
import com.example.data.DiaryEntryEntity
import com.example.data.ExpenseEntity
import com.example.data.JarvisConfigStore
import com.example.data.JarvisRuntimeConfig
import com.example.data.JarvisSecrets
import com.example.data.MemoryFactEntity
import com.example.data.ReminderEntity
import com.example.data.TodoEntity
import com.example.data.TrainedTaskEntity
import com.example.data.TriggerRuleEntity
import com.example.data.UiSnapshotEntity
import com.example.features.CameraActivity
import com.example.features.DeviceToolsHelper
import com.example.features.ExternalDataTools
import com.example.features.GitHubSelfModManager
import com.example.features.LocationHelper
import com.example.features.YouTubeAnalyticsReport
import com.example.features.YouTubeManager
import com.example.monitor.PhoneHealthSnapshot
import com.example.monitor.PhoneMonitorManager
import com.example.notifications.JarvisNotif
import com.example.notifications.TrackedNotification
import com.example.orb.JarvisRunState
import com.example.orb.OrbSnapshot
import com.example.orb.OrbStateBus
import com.example.orb.OverlaySettings
import com.example.orb.SituationMood
import com.example.service.JarvisService
import com.example.voice.VoiceInputManager
import com.example.voice.VoiceOutputManager
import com.example.voice.VoiceTestResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject

data class PendingRiskConfirmation(
    val message: String,
    val requiresPin: Boolean,
    val deferred: CompletableDeferred<Boolean>
)

class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx = application.applicationContext
    val configStore = JarvisConfigStore(ctx)
    private val dao = AppDatabase.getInstance(ctx).jarvisDao()
    val aiRouter = AiRouter(configStore)
    val locationHelper = LocationHelper(ctx)
    val deviceTools = DeviceToolsHelper(ctx)
    private val fastRouter = FastIntentRouter(ctx, configStore, dao, deviceTools)
    private val phoneAgent = PhoneAgentLoop(aiRouter)
    val monitorManager = PhoneMonitorManager(ctx, configStore, dao)
    val externalTools = ExternalDataTools(ctx)
    val youtubeManager = YouTubeManager(ctx, configStore, aiRouter)
    val githubManager = GitHubSelfModManager(ctx, configStore, dao, aiRouter)

    val voiceOut = VoiceOutputManager(ctx, configStore) { warningMsg ->
        viewModelScope.launch {
            dao.insertChatMessage(ChatMessageEntity(role = "warning", text = warningMsg, emoji = "⚠️"))
        }
    }

    val voiceIn = VoiceInputManager(ctx) { utterance ->
        handleUserInput(utterance)
    }

    val orbState: StateFlow<OrbSnapshot> = OrbStateBus.state
    val overlaySettings: StateFlow<OverlaySettings> = OrbStateBus.overlaySettings
    val liveScreen: StateFlow<LiveScreenState> = JarvisAccess.liveState
    val isSpeaking: StateFlow<Boolean> = voiceOut.isSpeaking
    val isListeningActive: StateFlow<Boolean> = voiceIn.isListeningEngineRunning
    val voskProgress: StateFlow<String?> = voiceIn.voskDownloadProgress
    val isTraining: StateFlow<Boolean> = TaskTrainingManager.isRecording
    val recordedTrainingSteps: StateFlow<List<RecordedStep>> = TaskTrainingManager.recordedSteps
    val phoneHealth: StateFlow<PhoneHealthSnapshot> = monitorManager.health
    val activeNotifications: StateFlow<List<TrackedNotification>> = JarvisNotif.notifications

    val config: StateFlow<JarvisRuntimeConfig> = configStore.configFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, JarvisRuntimeConfig())

    val chatMessages = dao.observeChatMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val trainedTasks = dao.observeTrainedTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memoryFacts = dao.observeMemoryFacts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reminders = dao.observeReminders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val todos = dao.observeTodos()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val diaryEntries = dao.observeDiary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val expenses = dao.observeExpenses()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val triggers = dao.observeTriggers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activityLogs = dao.observeActivityLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _secrets = MutableStateFlow(configStore.getSecrets())
    val secrets: StateFlow<JarvisSecrets> = _secrets.asStateFlow()

    private val _lastGeneratedCode = MutableStateFlow("")
    val lastGeneratedCode: StateFlow<String> = _lastGeneratedCode.asStateFlow()

    private val _creatorOutput = MutableStateFlow("")
    val creatorOutput: StateFlow<String> = _creatorOutput.asStateFlow()

    private val _youtubeReport = MutableStateFlow<YouTubeAnalyticsReport?>(null)
    val youtubeReport: StateFlow<YouTubeAnalyticsReport?> = _youtubeReport.asStateFlow()

    private val _modelReport = MutableStateFlow<ModelDiscoveryReport?>(null)
    val modelReport: StateFlow<ModelDiscoveryReport?> = _modelReport.asStateFlow()

    private val _voiceTestResult = MutableStateFlow<VoiceTestResult?>(null)
    val voiceTestResult: StateFlow<VoiceTestResult?> = _voiceTestResult.asStateFlow()

    private val _elevenVoices = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val elevenVoices: StateFlow<List<Pair<String, String>>> = _elevenVoices.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingRiskConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingRiskConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _sosCountdown = MutableStateFlow<Int?>(null)
    val sosCountdown: StateFlow<Int?> = _sosCountdown.asStateFlow()
    private var sosJob: Job? = null
    private var manuallyStoppedWake = false

    private val _crashLogBanner = MutableStateFlow<String?>(null)
    val crashLogBanner: StateFlow<String?> = _crashLogBanner.asStateFlow()

    private val _jarvisFiles = MutableStateFlow<List<String>>(emptyList())
    val jarvisFiles: StateFlow<List<String>> = _jarvisFiles.asStateFlow()

    private val _youtubeComments = MutableStateFlow<List<YouTubeManager.YouTubeCommentItem>>(emptyList())
    val youtubeComments: StateFlow<List<YouTubeManager.YouTubeCommentItem>> = _youtubeComments.asStateFlow()

    private val _youtubeCommentsSummary = MutableStateFlow("")
    val youtubeCommentsSummary: StateFlow<String> = _youtubeCommentsSummary.asStateFlow()

    init {
        runCatching { voiceOut.prewarmElevenLabs() }
        _crashLogBanner.value = runCatching { configStore.consumeCrashLog() }.getOrNull()

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val cfg = configStore.getConfig()
                OrbStateBus.setHue(cfg.orbHueDegrees)
                OrbStateBus.setOverlaySettings(cfg.overlay)
                monitorManager.runTick { alertMsg, mood ->
                    viewModelScope.launch {
                        dao.insertChatMessage(ChatMessageEntity(role = "system", text = alertMsg, emoji = mood.primaryEmoji))
                        voiceOut.enqueueSentence(alertMsg)
                    }
                }
            }
        }

        // Pause mic during assistant speech so Jarvis never hears itself
        viewModelScope.launch {
            voiceOut.isSpeaking.collect { speaking ->
                if (speaking) {
                    voiceIn.pauseForSpeech()
                } else if (voiceIn.isListeningEngineRunning.value) {
                    voiceIn.resumeAfterSpeech(config.value.followUpSeconds)
                }
            }
        }

        JarvisService.wakeRequestedListener = {
            viewModelScope.launch(Dispatchers.Main) {
                voiceIn.wakeImmediatelyForCommand(config.value.followUpSeconds)
            }
        }
        JarvisService.alertListener = { msg ->
            viewModelScope.launch {
                dao.insertChatMessage(ChatMessageEntity(role = "system", text = msg, emoji = "🚨"))
                voiceOut.enqueueSentence(msg)
            }
        }
    }

    fun dismissCrashBanner() {
        _crashLogBanner.value = null
    }

    fun hasMicPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            ctx,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun onMicPermissionDenied() {
        OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
        viewModelScope.launch {
            dao.insertChatMessage(
                ChatMessageEntity(
                    role = "warning",
                    text = "⚠️ Microphone permission deny ki gayi hai — voice listening ke liye Mic allow karo (ya text chat use karo).",
                    emoji = "⚠️"
                )
            )
        }
    }

    fun ensureWakeWordAutoStartedIfPermitted() {
        if (!manuallyStoppedWake && hasMicPermission() && !isListeningActive.value) {
            if (!JarvisService.isRunning) {
                runCatching { JarvisService.start(ctx) }
            }
            voiceIn.startAlwaysOnWakeWord(config.value.wakeWord)
        }
    }

    fun toggleAssistantService() {
        if (isListeningActive.value) {
            manuallyStoppedWake = true
            voiceIn.stopAll()
            voiceOut.stopSpeaking()
            if (JarvisService.isRunning && !overlaySettings.value.enabled) {
                JarvisService.stop(ctx)
            }
        } else {
            manuallyStoppedWake = false
            JarvisService.start(ctx)
            if (hasMicPermission()) {
                voiceIn.startAlwaysOnWakeWord(config.value.wakeWord)
            } else {
                onMicPermissionDenied()
            }
        }
    }

    fun onOrbTapped() {
        if (voiceOut.isSpeaking.value) {
            voiceOut.stopSpeaking()
            return
        }
        manuallyStoppedWake = false
        if (!JarvisService.isRunning) {
            JarvisService.start(ctx)
        }
        if (hasMicPermission()) {
            // Also keep always-on wake word armed once the command finishes
            voiceIn.wakeImmediatelyForCommand(config.value.followUpSeconds, keepWakeArmedAfter = true)
        } else {
            onMicPermissionDenied()
        }
    }

    fun updateOverlay(transform: (OverlaySettings) -> OverlaySettings) {
        val next = transform(OrbStateBus.overlaySettings.value)
        OrbStateBus.setOverlaySettings(next)
        viewModelScope.launch {
            configStore.updateConfig { it.copy(overlay = next, orbHueDegrees = next.hueDegrees) }
            if (next.enabled && !JarvisService.isRunning && android.provider.Settings.canDrawOverlays(ctx)) {
                JarvisService.start(ctx)
            }
        }
    }

    fun startWatchAndLearnTraining(taskHint: String) {
        if (JarvisAccess.instance == null) {
            val msg = "⚠️ Watch & Learn ke liye pehle Settings me 'Accessibility (Screen Watch & Control)' ON karo, tabhi main screen dekh ke seekh paunga."
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Enable Accessibility")
            viewModelScope.launch {
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg, emoji = "⚠️"))
            }
            voiceOut.enqueueSentence(msg)
            return
        }
        if (android.provider.Settings.canDrawOverlays(ctx)) {
            updateOverlay { it.copy(enabled = true) }
            if (!JarvisService.isRunning) {
                JarvisService.start(ctx)
            }
        }
        TaskTrainingManager.startTraining(taskHint)
        val msg = "Train mode ON! Main screen dekh raha hoon — ab jis app me jo task sikhana hai wo phone pe karke dikhao. Khatam hone par 'Train mode off' ya 'Seekh liya' bolo."
        viewModelScope.launch {
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "👀"))
        }
        voiceOut.enqueueSentence(msg)
    }

    fun stopAndSaveTraining(name: String, triggerPhrases: String) {
        viewModelScope.launch {
            val saved = TaskTrainingManager.stopAndSave(dao, name, triggerPhrases)
            val msg = if (saved != null) {
                "Badiya! Maine '${saved.name}' (${TaskTrainingManager.parseSteps(saved.stepsJson).size} steps) seekh liya aur normal mode me wapas aa gaya. Ab bas '${saved.triggerPhrases.substringBefore(",")}' bolna!"
            } else {
                "Koi action record nahi hua, normal mode me wapas aa gaya hoon."
            }
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = if (saved != null) "🎓" else "⚠️"))
            voiceOut.enqueueSentence(msg)
            delay(1500L)
            if (!TaskTrainingManager.isRecording.value && !voiceOut.isSpeaking.value) {
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Normal mode active")
            }
        }
    }

    fun replayTrainedTask(task: TrainedTaskEntity) {
        viewModelScope.launch {
            val (ok, msg) = TaskTrainingManager.replayTask(task, dao) { progress ->
                OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = progress)
            }
            dao.insertChatMessage(
                ChatMessageEntity(
                    role = "assistant",
                    text = msg,
                    emoji = if (ok) "⚡" else "⚠️"
                )
            )
            voiceOut.enqueueSentence(msg)
        }
    }

    fun deleteTrainedTask(id: Long) {
        viewModelScope.launch { dao.deleteTrainedTask(id) }
    }

    fun saveSpeakingStyle(presetKey: String, customPrompt: String) {
        viewModelScope.launch {
            configStore.updateConfig {
                it.copy(
                    speakingLanguageStyle = presetKey,
                    customSpeakingPrompt = customPrompt.trim()
                )
            }
            val preset = com.example.ai.SpeakingStylePreset.fromKey(presetKey)
            val msg = "बढ़िया! अब मेरी बोलने की स्टाइल '${preset.label}' सेट हो गई है।"
            OrbStateBus.setSituation(SituationMood.HAPPY, detail = preset.label)
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🗣️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    private fun applyTaughtSpeakingStyle(presetKey: String?, customRule: String, isReset: Boolean) {
        viewModelScope.launch {
            val updatedCfg = configStore.getConfig().let { cur ->
                val nextPreset = presetKey ?: cur.speakingLanguageStyle
                val nextCustom = when {
                    isReset -> ""
                    customRule.isBlank() -> cur.customSpeakingPrompt
                    cur.customSpeakingPrompt.isBlank() -> customRule
                    else -> "${cur.customSpeakingPrompt}\n- $customRule".takeLast(600)
                }
                cur.copy(speakingLanguageStyle = nextPreset, customSpeakingPrompt = nextCustom)
            }
            configStore.updateConfig { updatedCfg }
            if (!isReset && customRule.isNotBlank()) {
                dao.insertMemoryFact(MemoryFactEntity(key = "local_speaking_style", value = customRule))
            }
            val reply = when {
                isReset -> "ठीक है यार, वापस अपनी नेचुरल Hinglish में आ गया हूँ!"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.ENGLISH_NATURAL.key ->
                    "Alright! I've switched to crisp natural English now."
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.SHUDDH_HINDI.key ->
                    "बढ़िया! अब मैं साफ़ और स्वाभाविक हिंदी में बात करूँगा।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.BHOJPURI.key ->
                    "बढ़िया बा भाई! अब हम भोजपुरी मिक्स स्टाइल में बतियाइब, का हाल बा?"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.HARYANVI.key ->
                    "घणा बढ़िया भाई! इब तेरे ते देसी हरियाणवी अंदाज में बात करूँगा।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.PUNJABI_MIX.key ->
                    "वधिया वीरे! हुण त्वाडे नाल पंजाबी टच विच गल्ल करांगे।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.BAMBAIYA.key ->
                    "एकदम झकास भिड़ू! अब अपुन एकदम बंबईया स्टाइल में बोलेगा।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.MARATHI_MIX.key ->
                    "एकदम भारी भावा! आता आपण मराठी टचमध्ये बोलूया।"
                else -> "सीख लिया यार! अब मैं तुम्हारी सिखाई हुई भाषा और स्टाइल में बात करूँगा।"
            }
            OrbStateBus.setSituation(SituationMood.SALUTE, detail = "Style learned")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply, emoji = "🗣️"))
            voiceOut.enqueueSentence(reply)
        }
    }

    fun handleUserInput(rawText: String) {
        val text = rawText.trim()
        if (text.isBlank()) return

        viewModelScope.launch {
            configStore.recordInteraction()
            val userMood = OrbStateBus.resolveEmojiForTextSituation(text, isUser = true)
            dao.insertChatMessage(ChatMessageEntity(role = "user", text = text, emoji = userMood.primaryEmoji))
            OrbStateBus.setSituation(userMood, detail = "Processing...")

            // Step 1: Fast Intents (< 5ms, zero LLM!)
            when (val fast = fastRouter.tryHandle(text)) {
                is FastIntentResult.Handled -> {
                    OrbStateBus.setSituation(fast.mood, fast.emoji, detail = fast.spokenReply)
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = fast.spokenReply, emoji = fast.emoji))
                    dao.insertActivityLog(ActivityLogEntity(category = "VOICE", emoji = fast.emoji, summary = text))
                    voiceOut.enqueueSentence(fast.spokenReply)
                    return@launch
                }
                is FastIntentResult.StartTraining -> {
                    startWatchAndLearnTraining(fast.taskHint)
                    return@launch
                }
                is FastIntentResult.StopAndSaveTraining -> {
                    stopAndSaveTraining(fast.taskNameHint, "")
                    return@launch
                }
                is FastIntentResult.TeachSpeakingStyle -> {
                    applyTaughtSpeakingStyle(fast.presetKey, fast.customRule, fast.isReset)
                    return@launch
                }
                is FastIntentResult.SetLimitsVoice -> {
                    applyVoiceLimits(fast)
                    return@launch
                }
                is FastIntentResult.AddVoiceReminder -> {
                    addReminder(fast.title, fast.minutesFromNow)
                    val msg = "डन! ${fast.minutesFromNow} मिनट बाद '${fast.title}' का रिमाइंडर सेट कर दिया।"
                    OrbStateBus.setSituation(SituationMood.ALARM_TIMER, detail = fast.title)
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "⏰"))
                    voiceOut.enqueueSentence(msg)
                    return@launch
                }
                is FastIntentResult.AddVoiceTodo -> {
                    addTodo(fast.title)
                    dao.insertMemoryFact(MemoryFactEntity(key = "todo_note", value = fast.title))
                    val msg = "ठीक है, '${fast.title}' मैंने टू-डू लिस्ट में याद रख लिया है।"
                    OrbStateBus.setSituation(SituationMood.SUCCESS, detail = fast.title)
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "📝"))
                    voiceOut.enqueueSentence(msg)
                    return@launch
                }
                FastIntentResult.ListVoiceTodosAndReminders -> {
                    val pendingTodos = dao.getPendingTodos()
                    val pendingReminders = dao.getPendingReminders()
                    val parts = buildList {
                        if (pendingTodos.isNotEmpty()) {
                            add("टू-डू में: ${pendingTodos.take(5).joinToString(", ") { it.title }}")
                        }
                        if (pendingReminders.isNotEmpty()) {
                            add("रिमाइंडर्स में: ${pendingReminders.take(4).joinToString(", ") { it.title }}")
                        }
                    }
                    val msg = if (parts.isEmpty()) "अभी कोई पेंडिंग टू-डू या रिमाइंडर नहीं है।" else parts.joinToString(". ")
                    OrbStateBus.setSituation(SituationMood.CALENDAR, detail = "Tasks & Reminders")
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "📝"))
                    voiceOut.enqueueSentence(msg)
                    return@launch
                }
                is FastIntentResult.ReplayTrainedTask -> {
                    val task = dao.getAllTrainedTasks().firstOrNull { it.id == fast.taskId }
                    if (task != null) replayTrainedTask(task)
                    return@launch
                }
                FastIntentResult.TriggerSos -> {
                    startSosCountdown()
                    return@launch
                }
                FastIntentResult.NotMatched -> Unit
            }

            // Step 2: Check specialized domain pipelines before general streaming chat
            val lower = text.lowercase()

            // Usage report
            if (lower.contains("usage report") || lower.contains("screen time")) {
                val report = AiRouter.cleanAiReplyText(monitorManager.buildUsageReportHinglish())
                OrbStateBus.setSituation(SituationMood.MONITOR_ALERT)
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = report, emoji = "📊"))
                voiceOut.enqueueSentence(report)
                return@launch
            }

            // Morning Brief
            if (lower.containsAny("morning brief", "subah ka update", "aaj ka brief")) {
                OrbStateBus.setSituation(SituationMood.MORNING_SUN, detail = "Morning Brief...")
                voiceOut.enqueueSentence("हाँ, आज का मॉर्निंग ब्रीफ सुनाता हूँ।")
                val city = locationHelper.getCityNameOrDefault("Delhi")
                val wx = externalTools.fetchWeatherPrefetch(city)
                val cal = deviceTools.readTodayCalendarEvents()
                val headlines = externalTools.fetchNewsHeadlines()
                val pendingTodos = dao.getPendingTodos()
                val todoSummary = if (pendingTodos.isEmpty()) "" else "आज के ${pendingTodos.size} पेंडिंग काम भी हैं।"
                val brief = AiRouter.cleanAiReplyText("गुड मॉर्निंग ${config.value.userName}! $wx। $cal। $todoSummary $headlines")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = brief, emoji = "☀️"))
                voiceOut.enqueueSentence(brief.take(320))
                return@launch
            }

            // Voice-editable UI & Wake Word customization (with undo snapshot)
            if (lower.containsAny("chat chhupao", "hide chat")) {
                snapshotCurrentUi("Voice hide chat")
                configStore.updateConfig { it.copy(showChatOnHome = false) }
                val msg = "⚙ showChatOnHome = false"
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🎨"))
                voiceOut.enqueueSentence("होम स्क्रीन से चैट छुपा दी है।")
                return@launch
            }
            if (lower.containsAny("chat dikhao", "show chat")) {
                snapshotCurrentUi("Voice show chat")
                configStore.updateConfig { it.copy(showChatOnHome = true) }
                val msg = "⚙ showChatOnHome = true"
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🎨"))
                voiceOut.enqueueSentence("होम स्क्रीन पर चैट दिखा दी है।")
                return@launch
            }
            if (lower.containsAny("font bada", "text bada")) {
                snapshotCurrentUi("Voice font+")
                val next = (config.value.fontScaleMultiplier + 0.15f).coerceAtMost(1.4f)
                configStore.updateConfig { it.copy(fontScaleMultiplier = next) }
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "⚙ fontScale = ${"%.2f".format(next)}", emoji = "🎨"))
                voiceOut.enqueueSentence("फ़ॉन्ट थोड़ा बड़ा कर दिया।")
                return@launch
            }
            val wakeMatch = Regex("(?i)wake word\\s+([a-zA-Z]+)").find(text)
            if (wakeMatch != null) {
                val newWake = wakeMatch.groupValues[1].lowercase().trim()
                if (newWake.length >= 3) {
                    configStore.updateConfig { it.copy(wakeWord = newWake) }
                    voiceIn.setWakeWord(newWake)
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "⚙ wake = $newWake", emoji = "⚙️"))
                    voiceOut.enqueueSentence("वेक वर्ड अब $newWake सेट कर दिया।")
                    return@launch
                }
            }
            val titleMatch = Regex("(?i)title\\s+(.+?)\\s+(?:rakho|karo|set)$").find(text)
            if (titleMatch != null) {
                val nextTitle = titleMatch.groupValues[1].trim().take(24)
                if (nextTitle.isNotBlank()) {
                    snapshotCurrentUi("Voice title change")
                    configStore.updateConfig { it.copy(title = nextTitle) }
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "⚙ title = $nextTitle", emoji = "🎨"))
                    voiceOut.enqueueSentence("टाइटल $nextTitle कर दिया।")
                    return@launch
                }
            }

            // YouTube OAuth, Analytics & Comments
            if (lower.contains("youtube login")) {
                OrbStateBus.setSituation(SituationMood.YOUTUBE)
                voiceOut.enqueueSentence("YouTube login browser khol raha hoon, permission allow kar do.")
                val res = youtubeManager.startLoopbackOAuthFlow()
                val msg = res.getOrElse { it.message ?: "YouTube login fail hua" }
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "▶️"))
                voiceOut.enqueueSentence(msg)
                return@launch
            }
            if (lower.contains("youtube") && lower.containsAny("comment", "comments")) {
                fetchYouTubeComments()
                return@launch
            }
            if (lower.contains("youtube") && (lower.contains("report") || lower.contains("analytics") || lower.contains("views"))) {
                OrbStateBus.setSituation(SituationMood.YOUTUBE)
                voiceOut.enqueueSentence("हाँ, चैनल का डेटा देखता हूँ।")
                val res = youtubeManager.fetchWeeklyReport()
                val msg = res.fold(
                    onSuccess = {
                        _youtubeReport.value = it
                        "पिछले हफ्ते ${it.views} व्यूज़ और ${it.subscribersGained} नए सब्सक्राइबर्स आए। ${it.hinglishSummary}"
                    },
                    onFailure = { it.message ?: "YouTube analytics error" }
                )
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "▶️"))
                voiceOut.enqueueSentence(msg)
                return@launch
            }

            // GitHub revert last Jarvis commit
            if (lower.contains("pichla badlav wapas") || lower.contains("revert commit")) {
                OrbStateBus.setSituation(SituationMood.GITHUB_COMMIT)
                val approved = requestConfirmation("Kya main pichhla Jarvis GitHub commit revert kar doon?")
                if (!approved) {
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "Revert cancel kar diya.", emoji = "🛑"))
                    return@launch
                }
                val res = githubManager.revertLastJarvisCommit()
                val msg = res.getOrElse { "Revert fail: ${it.message}" }
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🐙"))
                voiceOut.enqueueSentence(msg)
                return@launch
            }

            // Camera Vision quick voice trigger
            if (lower.containsAny("camera se dekho", "camera vision", "photo khich ke dekho", "what is this in camera")) {
                launchCameraVision("Explain what you see in this photo in crisp Hinglish.")
                return@launch
            }

            // Meta (Instagram / FB) stats
            if (lower.containsAny("instagram stats", "meta report", "meta stats", "insta followers")) {
                fetchMetaStats()
                return@launch
            }

            // YouTube Playlists
            if (lower.contains("youtube") && lower.contains("playlist")) {
                fetchYouTubePlaylists()
                return@launch
            }

            // GitHub self-mod ("ye feature jodo" / "ye badlav karo")
            if (lower.contains("ye feature jodo") || lower.contains("ye badlav karo") || lower.contains("github commit")) {
                OrbStateBus.setSituation(SituationMood.GITHUB_COMMIT)
                val approved = requestConfirmation("GitHub repo me code change commit karun: '$text'?")
                if (!approved) {
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "Theek hai, GitHub commit cancel kar diya.", emoji = "🛑"))
                    return@launch
                }
                voiceOut.enqueueSentence("कोड बदल के कमिट कर रहा हूँ।")
                val res = githubManager.proposeAndCommit(text)
                val msg = res.getOrElse { "GitHub error: ${it.message}" }
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🐙"))
                voiceOut.enqueueSentence(msg)
                if (res.isSuccess) {
                    val build = githubManager.pollAndAutoFixBuild(text, maxAttempts = 3) { progress ->
                        OrbStateBus.setSituation(SituationMood.GITHUB_BUILD, detail = progress)
                    }
                    if (build != null) {
                        val bMsg = if (build.conclusion == "success") "Build ready ho gayi! Creator tab se APK install kar sakte ho." else "Build ${build.conclusion} hui: ${build.htmlUrl}"
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = bMsg, emoji = "🔨"))
                        voiceOut.enqueueSentence(bMsg)
                    }
                }
                return@launch
            }

            // Video editing coaching via voice (strictly clean coaching—no clutter UI)
            if (lower.containsAny("video edit", "video ko edit", "video editing", "reel edit", "capcut", "vn edit", "retention", "editing me help", "edit krne me help", "edit karne me help", "edit karne me madad")) {
                OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Editing Coach")
                voiceOut.enqueueSentence("हाँ, वीडियो एडिटिंग टिप्स देता हूँ।")
                val coachPrompt = """
                    You are SAIM Viral Video Editing Coach. Output ONLY clean conversational Hinglish spoken advice (NO markdown, NO bullet symbols, NO arrows, NO brackets).
                    Give crisp practical coaching on 2-second hook, cut rhythm, captions, pacing, and viewer retention for: "$text"
                """.trimIndent()
                val reply = AiRouter.cleanAiReplyText(aiRouter.generateCodeOrAnalysis(coachPrompt))
                _creatorOutput.value = reply
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply, emoji = "🎬"))
                voiceOut.enqueueSentence(reply.take(320))
                return@launch
            }

            // Coding request (`code_write` / `code_edit`)
            if (lower.containsAny("code likho", "write code", "function banao", "debug karo", "code edit", "ise edit karo", "update last code")) {
                OrbStateBus.setSituation(SituationMood.CODE, detail = "Coding...")
                voiceOut.enqueueSentence("कोड तैयार कर रहा हूँ।")
                val prompt = if (lower.containsAny("code edit", "ise edit karo", "update last code") && _lastGeneratedCode.value.isNotBlank()) {
                    "Edit this existing code according to instruction '$text'. Return complete updated code:\n${_lastGeneratedCode.value}"
                } else {
                    "Write clean, complete code for: $text"
                }
                val code = aiRouter.generateCodeOrAnalysis(prompt)
                _lastGeneratedCode.value = code
                copyToClipboard(code)
                val summary = "कोड तैयार करके क्लिपबोर्ड पर कॉपी कर दिया, Creator टैब में भी देख सकते हो।"
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "$summary\n\n$code", emoji = "💻"))
                voiceOut.enqueueSentence(summary)
                return@launch
            }

            // Memory forget ("bhool jao")
            if (lower.contains("bhool jao") || lower.contains("forget ")) {
                val target = text.replace(Regex("(?i)(bhool jao|forget)"), "").trim()
                val removed = if (target.isNotBlank()) dao.forgetMemoryMatching(target) else 0
                val reply = if (removed > 0) "ठीक है, वो बात मैंने भुला दी।" else "ऐसी कोई बात मेरी मेमोरी में नहीं मिली।"
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply, emoji = "🧠"))
                voiceOut.enqueueSentence(reply)
                return@launch
            }

            // Phone Agent multi-step task
            if (lower.containsAny("bhejo", "send ", "order ", "search on ", "play on ", "tap ", "scroll ", "click ", "settings me")) {
                OrbStateBus.setRunState(JarvisRunState.THINKING, "Planning phone control...")
                val result = AiRouter.cleanAiReplyText(
                    phoneAgent.runGoal(
                        goal = text,
                        maxSteps = config.value.agentMaxSteps,
                        onStepNote = { note -> OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = note) },
                        onNeedsRiskConfirmation = { msg -> requestConfirmation(msg) }
                    )
                )
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = result, emoji = "🤖"))
                voiceOut.enqueueSentence(result)
                return@launch
            }

            // Step 3: General Streaming Hinglish Chat (with Weather / News Prefetch)
            OrbStateBus.setRunState(JarvisRunState.THINKING, "Soch raha hoon...")
            try {
                val prefetched = buildPrefetchIfNeeded(lower)
                val screen = liveScreen.value
                val memFacts = dao.getAllMemoryFacts().take(10).joinToString("; ") { "${it.key}=${it.value}" }
                val history = dao.getRecentChatMessages(6).reversed().joinToString("\n") { "${it.role}: ${it.text}" }
                val dynamicCtx = buildString {
                    appendLine("Time: ${java.text.SimpleDateFormat("h:mm a, EEEE", java.util.Locale.getDefault()).format(java.util.Date())}")
                    appendLine("Current screen: ${screen.appLabel} (${screen.packageName}), isHome=${screen.isHomeScreen}")
                    appendLine("User name: ${config.value.userName}")
                    if (memFacts.isNotBlank()) appendLine("Memory: $memFacts")
                    if (prefetched.isNotBlank()) appendLine("Prefetched data: $prefetched")
                }

                val rawReply = aiRouter.streamChatHinglish(
                    dynamicContext = dynamicCtx,
                    historyText = history,
                    userMessage = text,
                    onSentenceReady = { sentence ->
                        val cleanSentence = AiRouter.cleanAiReplyText(sentence)
                        if (cleanSentence.isNotBlank()) {
                            voiceOut.enqueueSentence(cleanSentence)
                        }
                    }
                )

                val sayText = AiRouter.cleanAiReplyText(rawReply).ifBlank { rawReply.trim() }
                val mood = OrbStateBus.resolveEmojiForTextSituation(sayText)

                OrbStateBus.setSituation(mood, detail = sayText.take(40))
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = sayText, emoji = mood.primaryEmoji))
            } catch (e: Exception) {
                OrbStateBus.setRunState(JarvisRunState.ERROR, e.message ?: "AI error")
                val errMsg = "⚠️ AI response fail hua: ${e.localizedMessage ?: "Network/App Check error"}"
                configStore.updateConfig { it.copy(lastError = errMsg) }
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = errMsg, emoji = "⚠️"))
            }
        }
    }

    private suspend fun buildPrefetchIfNeeded(lower: String): String {
        return when {
            lower.containsAny("weather", "mausam", "barish", "temperature", "garmi", "thandi") -> {
                OrbStateBus.setSituation(SituationMood.WEATHER, detail = "Fetching weather...")
                val city = locationHelper.getCityNameOrDefault("Delhi")
                externalTools.fetchWeatherPrefetch(city)
            }
            lower.containsAny("news", "khabar", "headline") -> {
                OrbStateBus.setSituation(SituationMood.NEWS, detail = "Fetching news...")
                externalTools.fetchNewsHeadlines()
            }
            lower.containsAny("wikipedia", "wiki ", "kaun hai", "kya hai", "who is", "what is") -> {
                OrbStateBus.setSituation(SituationMood.SEARCH, detail = "Searching Wikipedia...")
                val cleaned = lower.replace(Regex("(?i)(wikipedia|wiki|kaun hai|kya hai|who is|what is|ke bare me batao)"), "").trim()
                if (cleaned.length >= 2) externalTools.fetchWikipediaSummary(cleaned) else ""
            }
            else -> ""
        }
    }

    fun startSosCountdown() {
        sosJob?.cancel()
        sosJob = viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.SOS_SIREN, detail = "SOS in 6s")
            voiceOut.enqueueSentence("इमरजेंसी एसओएस 6 सेकंड में भेज रहा हूँ, रोकने के लिए कैंसल दबाओ।")
            for (s in 6 downTo 1) {
                _sosCountdown.value = s
                delay(1000L)
            }
            _sosCountdown.value = null
            val mapsLink = locationHelper.getMapsLink()
            val locSuffix = if (mapsLink != null) " Live Location: $mapsLink" else ""
            val contacts = config.value.sosTrustedContacts
            val sent = externalTools.sendSosSms(
                contacts,
                "EMERGENCY SOS from ${config.value.userName} via Jarvis! Please call immediately.$locSuffix"
            )
            val msg = if (sent > 0) "SOS अलर्ट $sent कॉन्टैक्ट्स को भेज दिया।" else "SOS कॉन्टैक्ट्स सेटिंग्स में सेव नहीं हैं!"
            dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg, emoji = "🆘"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun cancelSos() {
        sosJob?.cancel()
        _sosCountdown.value = null
        OrbStateBus.setRunState(JarvisRunState.IDLE, "SOS cancelled")
    }

    private suspend fun requestConfirmation(message: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val requiresPin = configStore.getSecrets().safetyPin.isNotBlank()
        _pendingConfirmation.value = PendingRiskConfirmation(message, requiresPin, deferred)
        voiceOut.enqueueSentence(message)
        return deferred.await()
    }

    fun resolveConfirmation(approved: Boolean, enteredPin: String = "") {
        val pending = _pendingConfirmation.value ?: return
        if (approved && pending.requiresPin && enteredPin != configStore.getSecrets().safetyPin) {
            return // Wait for correct PIN
        }
        _pendingConfirmation.value = null
        pending.deferred.complete(approved)
    }

    fun saveSecrets(updated: JarvisSecrets) {
        configStore.saveSecrets(updated)
        _secrets.value = updated
        voiceOut.resetWarningState()
    }

    fun updateSecrets(transform: (JarvisSecrets) -> JarvisSecrets) {
        val next = transform(configStore.getSecrets())
        configStore.saveSecrets(next)
        _secrets.value = next
        voiceOut.resetWarningState()
    }

    private fun applyVoiceLimits(cmd: FastIntentResult.SetLimitsVoice) {
        viewModelScope.launch {
            val cur = configStore.getConfig()
            if (cmd.queryOnly) {
                val msg = "तुम्हारी डेली स्क्रीन लिमिट ${cur.dailyScreenLimitMin} मिनट, इंस्टा लिमिट ${cur.instaLimitMin} मिनट, और क्वाइट आवर्स ${cur.quietStartHour} बजे से ${cur.quietEndHour} बजे तक सेट हैं।"
                OrbStateBus.setSituation(SituationMood.MONITOR_ALERT, detail = "Screen Limits")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "⏱️"))
                voiceOut.enqueueSentence(msg)
                return@launch
            }
            val nextDaily = cmd.dailyLimitMin ?: cur.dailyScreenLimitMin
            val nextInsta = cmd.instaLimitMin ?: cur.instaLimitMin
            val nextQuietStart = cmd.quietStartHour ?: cur.quietStartHour
            val nextQuietEnd = cmd.quietEndHour ?: cur.quietEndHour
            configStore.updateConfig {
                it.copy(
                    dailyScreenLimitMin = nextDaily,
                    instaLimitMin = nextInsta,
                    quietStartHour = nextQuietStart,
                    quietEndHour = nextQuietEnd
                )
            }
            val msg = when {
                cmd.dailyLimitMin != null -> "डेली स्क्रीन लिमिट ${nextDaily} मिनट सेट कर दी।"
                cmd.instaLimitMin != null -> "इंस्टाग्राम लिमिट ${nextInsta} मिनट सेट कर दी।"
                cmd.quietStartHour == 0 && cmd.quietEndHour == 0 -> "क्वाइट आवर्स बंद कर दिए हैं।"
                cmd.quietStartHour != null -> "क्वाइट आवर्स ${nextQuietStart} बजे से ${nextQuietEnd} बजे तक सेट कर दिए।"
                else -> "लिमिट्स अपडेट कर दी हैं।"
            }
            OrbStateBus.setSituation(SituationMood.SETTINGS_GEAR, detail = "Limits updated")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "⏱️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun testElevenLabsVoice(voiceId: String, apiKey: String) {
        viewModelScope.launch {
            val trimmedId = voiceId.trim()
            voiceOut.setActiveVoiceIdImmediate(trimmedId)
            configStore.updateConfig { it.copy(elevenLabsVoiceId = trimmedId) }
            val result = voiceOut.testElevenLabsVoice(trimmedId, apiKey)
            _voiceTestResult.value = result
            configStore.updateConfig {
                it.copy(
                    elevenLabsVoiceId = trimmedId,
                    elevenLabsVoiceStatus = result.messageHinglish,
                    elevenLabsVoiceOk = result.ok
                )
            }
        }
    }

    fun loadElevenLabsVoices(apiKey: String) {
        viewModelScope.launch {
            voiceOut.fetchAvailableVoices(apiKey).fold(
                onSuccess = { list ->
                    _elevenVoices.value = list
                    _voiceTestResult.value = VoiceTestResult(true, "${list.size} voices account se load ho gayi — niche se tap karke chuno!")
                },
                onFailure = { err ->
                    _elevenVoices.value = emptyList()
                    _voiceTestResult.value = VoiceTestResult(false, err.message ?: "Voices load nahi ho payi")
                }
            )
        }
    }

    fun runModelDiscovery() {
        viewModelScope.launch {
            _modelReport.value = aiRouter.discoverAndHealthCheckModels()
        }
    }

    fun saveUiSnapshotAndReset() {
        viewModelScope.launch {
            val cur = config.value
            val snapJson = JSONObject().apply {
                put("hue", cur.orbHueDegrees)
                put("title", cur.title)
                put("showChat", cur.showChatOnHome)
                put("fontScale", cur.fontScaleMultiplier)
            }.toString()
            dao.insertUiSnapshot(UiSnapshotEntity(uiJson = snapJson, reason = "Manual/Reset backup"))
            configStore.updateConfig {
                it.copy(
                    title = "SAIM",
                    orbHueDegrees = 0f,
                    showChatOnHome = true,
                    fontScaleMultiplier = 1.0f,
                    overlay = OverlaySettings(enabled = it.overlay.enabled)
                )
            }
            OrbStateBus.setHue(0f)
        }
    }

    fun undoUiChange() {
        viewModelScope.launch {
            val snap = dao.getLatestUiSnapshot() ?: return@launch
            val obj = JSONObject(snap.uiJson)
            val hue = obj.optDouble("hue", 0.0).toFloat()
            configStore.updateConfig {
                it.copy(
                    orbHueDegrees = hue,
                    title = obj.optString("title", "SAIM"),
                    showChatOnHome = obj.optBoolean("showChat", true),
                    fontScaleMultiplier = obj.optDouble("fontScale", 1.0).toFloat()
                )
            }
            OrbStateBus.setHue(hue)
            dao.deleteUiSnapshot(snap.id)
        }
    }

    fun runAccessibilityControlTest() {
        viewModelScope.launch {
            val access = JarvisAccess.instance
            if (access == null) {
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = "⚠️ Control test fail: SAIM Accessibility service on nahi hai.", emoji = "⚠️"))
                return@launch
            }
            OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "Control Test: Opening Settings")
            val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            delay(1000L)
            val scrolled = access.scrollDirection("DOWN")
            val msg = if (scrolled) "✅ Control test pass: Settings khol ke scroll kar diya!" else "⚠️ Control test: Settings khula par scroll fail hua."
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = if (scrolled) "✅" else "⚠️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun addMemoryFact(key: String, value: String) {
        if (key.isBlank() || value.isBlank()) return
        viewModelScope.launch { dao.insertMemoryFact(MemoryFactEntity(key = key.trim(), value = value.trim())) }
    }

    fun deleteMemoryFact(id: Long) {
        viewModelScope.launch { dao.deleteMemoryFact(id) }
    }

    fun addReminder(title: String, minutesFromNow: Int) {
        if (title.isBlank()) return
        val triggerAt = System.currentTimeMillis() + (minutesFromNow.coerceAtLeast(1) * 60_000L)
        viewModelScope.launch {
            val id = dao.insertReminder(ReminderEntity(title = title.trim(), triggerAtMs = triggerAt))
            externalTools.scheduleReminderAlarm(id.toInt(), title.trim(), triggerAt)
        }
    }

    fun addTodo(title: String) {
        if (title.isBlank()) return
        viewModelScope.launch { dao.insertTodo(TodoEntity(title = title.trim())) }
    }

    fun toggleTodo(id: Long, completed: Boolean) {
        viewModelScope.launch { dao.setTodoCompleted(id, completed) }
    }

    fun addDiaryEntry(content: String) {
        if (content.isBlank()) return
        viewModelScope.launch { dao.insertDiary(DiaryEntryEntity(content = content.trim())) }
    }

    fun addTriggerRule(eventType: String, pattern: String, sayText: String) {
        viewModelScope.launch {
            dao.insertTrigger(TriggerRuleEntity(eventType = eventType, matchPattern = pattern, actionSay = sayText))
        }
    }

    fun toggleTriggerRule(id: Long, enabled: Boolean) {
        viewModelScope.launch { dao.setTriggerEnabled(id, enabled) }
    }

    fun analyzeVideoOrImageWithVision(prompt: String, bitmap: Bitmap) {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.VISION, detail = "Analyzing visual...")
            try {
                val res = aiRouter.generateVisionAnalysis(prompt, bitmap)
                _creatorOutput.value = res
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = res, emoji = "👁️"))
            } catch (e: Exception) {
                _creatorOutput.value = "Vision error: ${e.message}"
            }
        }
    }

    fun generateThumbnail(title: String, subtitle: String, scale: Float) {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.DESIGN, detail = "Rendering PNG...")
            val res = externalTools.generateThumbnailPng(title, subtitle, titleScale = scale)
            _creatorOutput.value = res.getOrElse { "Thumbnail error: ${it.message}" }
        }
    }

    fun launchCameraVision(prompt: String = "Analyze what is visible in this camera photo in natural Hinglish.") {
        OrbStateBus.setSituation(SituationMood.CAMERA, detail = "Opening camera...")
        CameraActivity.launch(ctx) { bmp ->
            analyzeVideoOrImageWithVision(prompt, bmp)
        }
    }

    private suspend fun snapshotCurrentUi(reason: String) {
        val cur = config.value
        val snapJson = JSONObject().apply {
            put("hue", cur.orbHueDegrees)
            put("title", cur.title)
            put("showChat", cur.showChatOnHome)
            put("fontScale", cur.fontScaleMultiplier)
        }.toString()
        dao.insertUiSnapshot(UiSnapshotEntity(uiJson = snapJson, reason = reason))
    }

    fun uploadYouTubeVideo(videoUri: Uri, title: String, description: String, tagsCsv: String, publishAtIso: String?) {
        viewModelScope.launch {
            val approved = requestConfirmation("YouTube par video upload karun: '$title'?")
            if (!approved) {
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "YouTube upload cancel kar diya.", emoji = "🛑"))
                return@launch
            }
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Uploading video...")
            val res = youtubeManager.uploadVideoWithMetadata(
                videoUri = videoUri,
                title = title,
                description = description,
                tagsCsv = tagsCsv,
                publishAtIso = publishAtIso?.takeIf { it.isNotBlank() }
            )
            val msg = res.getOrElse { "Upload error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "▶️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun fetchYouTubeComments() {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Reading comments...")
            youtubeManager.fetchRecentComments().fold(
                onSuccess = { (list, summary) ->
                    _youtubeComments.value = list
                    _youtubeCommentsSummary.value = summary
                    _creatorOutput.value = summary
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = summary, emoji = "💬"))
                    voiceOut.enqueueSentence(summary.take(240))
                },
                onFailure = { err ->
                    val msg = "Comments error: ${err.message}"
                    _creatorOutput.value = msg
                    dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg, emoji = "⚠️"))
                }
            )
        }
    }

    fun replyToYouTubeComment(commentId: String, replyText: String) {
        if (commentId.isBlank() || replyText.isBlank()) return
        viewModelScope.launch {
            val approved = requestConfirmation("YouTube comment par ye reply post karun: '$replyText'?")
            if (!approved) return@launch
            val msg = youtubeManager.postCommentReply(commentId, replyText)
                .getOrElse { "Reply error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "▶️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun setYouTubeVideoThumbnail(videoId: String, imageUri: Uri) {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Uploading thumbnail...")
            val msg = youtubeManager.setVideoThumbnail(videoId, imageUri)
                .getOrElse { "Thumbnail upload error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🖼️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun fetchYouTubePlaylists() {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Fetching playlists...")
            val msg = youtubeManager.fetchPlaylists().getOrElse { "Playlist error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "▶️"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun fetchMetaStats() {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.FIRE_HYPE, detail = "Fetching Meta stats...")
            val msg = youtubeManager.fetchMetaStats().getOrElse { "Meta error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "🔥"))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun refreshJarvisFiles() {
        _jarvisFiles.value = deviceTools.listJarvisFiles()
    }

    fun saveJarvisNoteFile(name: String, content: String) {
        if (name.isBlank() || content.isBlank()) return
        deviceTools.saveTextFile(name, content)
        refreshJarvisFiles()
    }

    fun deleteJarvisFile(fileNameWithSize: String) {
        val cleanName = fileNameWithSize.substringBefore(" (").trim()
        deviceTools.deleteJarvisFile(cleanName)
        refreshJarvisFiles()
    }

    fun addCalendarEventQuick(title: String) {
        if (title.isBlank()) return
        val ok = deviceTools.insertCalendarEvent(title.trim(), System.currentTimeMillis() + 3_600_000L)
        val msg = if (ok) "Calendar me '$title' (1 hr baad) add kar diya!" else "Calendar write permission allow karo Settings me."
        viewModelScope.launch {
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg, emoji = "📅"))
        }
    }

    fun previewMood(mood: SituationMood) {
        OrbStateBus.setSituation(mood, detail = "${mood.primaryEmoji} ${mood.name}")
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("jarvis_code", text))
        } catch (_: Exception) {
        }
    }

    private fun String.containsAny(vararg keys: String): Boolean = keys.any { this.contains(it) }
}
