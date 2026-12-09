package com.example.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.accessibility.JarvisAccess
import com.example.accessibility.LiveScreenState
import com.example.ai.AiRouter
import com.example.ai.FastIntentResult
import com.example.ai.FastIntentRouter
import com.example.ai.ModelDiscoveryReport
import com.example.automation.AppControlCategory
import com.example.automation.AppControlRegistry
import com.example.automation.InstalledControlApp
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
import com.example.features.DeviceToolsHelper
import com.example.features.ExternalDataTools
import com.example.features.LocationHelper
import com.example.features.YouTubeAnalyticsReport
import com.example.features.YouTubeManager
import com.example.gesture.GestureService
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
import com.example.voice.SpeakerIdentity
import com.example.voice.VoiceInputManager
import com.example.voice.VoiceOutputManager
import com.example.voice.VoicePrintEngine
import com.example.voice.VoicePrintManager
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

data class PendingGuestApproval(
    val commandText: String,
    val similarityPct: Int,
    val requiresPin: Boolean
)

class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx = application.applicationContext
    val configStore = JarvisConfigStore(ctx)
    private val dao = AppDatabase.getInstance(ctx).jarvisDao()
    val aiRouter = AiRouter(configStore)
    val locationHelper = LocationHelper(ctx)
    val deviceTools = DeviceToolsHelper(ctx)
    private val fastRouter = FastIntentRouter(ctx, configStore, dao, deviceTools)
    private val phoneAgent = PhoneAgentLoop(ctx, aiRouter)
    val monitorManager = PhoneMonitorManager(ctx, configStore, dao)
    val externalTools = ExternalDataTools(ctx)
    val youtubeManager = YouTubeManager(ctx, configStore, aiRouter)

    val voiceOut = VoiceOutputManager(ctx, configStore) { warningMsg ->
        viewModelScope.launch {
            dao.insertChatMessage(ChatMessageEntity(role = "warning", text = warningMsg))
        }
    }

    val voicePrintManager = VoicePrintManager(ctx)

    val voiceIn = VoiceInputManager(
        context = ctx,
        onWakeAudioCaptured = { pcm -> handleWakeSpeakerPcm(pcm) }
    ) { utterance ->
        handleUserInput(utterance)
    }

    val orbState: StateFlow<OrbSnapshot> = OrbStateBus.state
    val overlaySettings: StateFlow<OverlaySettings> = OrbStateBus.overlaySettings
    val liveScreen: StateFlow<LiveScreenState> = JarvisAccess.liveState
    val isSpeaking: StateFlow<Boolean> = voiceOut.isSpeaking
    val isListeningActive: StateFlow<Boolean> = voiceIn.isListeningEngineRunning
    val voskProgress: StateFlow<String?> = voiceIn.voskDownloadProgress
    val voskModelReady: StateFlow<Boolean> = voiceIn.voskModelReady
    val voskDownloadError: StateFlow<String?> = voiceIn.voskDownloadError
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

    private val _pendingGuestApproval = MutableStateFlow<PendingGuestApproval?>(null)
    val pendingGuestApproval: StateFlow<PendingGuestApproval?> = _pendingGuestApproval.asStateFlow()

    private val _voiceEnrollStatus = MutableStateFlow<String?>(null)
    val voiceEnrollStatus: StateFlow<String?> = _voiceEnrollStatus.asStateFlow()

    private val _voiceEnrollLevel = MutableStateFlow(0f)
    val voiceEnrollLevel: StateFlow<Float> = _voiceEnrollLevel.asStateFlow()

    private val _isEnrollingVoice = MutableStateFlow(false)
    val isEnrollingVoice: StateFlow<Boolean> = _isEnrollingVoice.asStateFlow()

    private val _lastVoiceTestResult = MutableStateFlow<String?>(null)
    val lastVoiceTestResult: StateFlow<String?> = _lastVoiceTestResult.asStateFlow()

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

    private val _installedApps = MutableStateFlow<List<InstalledControlApp>>(emptyList())
    val installedApps: StateFlow<List<InstalledControlApp>> = _installedApps.asStateFlow()

    private val _showAppControlSheet = MutableStateFlow(false)
    val showAppControlSheet: StateFlow<Boolean> = _showAppControlSheet.asStateFlow()

    private val _highlightedControlCategory = MutableStateFlow<AppControlCategory?>(null)
    val highlightedControlCategory: StateFlow<AppControlCategory?> = _highlightedControlCategory.asStateFlow()

    private val _appControlPromptMessage = MutableStateFlow<String?>(null)
    val appControlPromptMessage: StateFlow<String?> = _appControlPromptMessage.asStateFlow()

    private val _pendingCameraPermissionPrompt = MutableStateFlow(false)
    val pendingCameraPermissionPrompt: StateFlow<Boolean> = _pendingCameraPermissionPrompt.asStateFlow()

    private val packageMonitorReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val pkg = intent.data?.schemeSpecificPart.orEmpty()
            val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            if (replacing && action != Intent.ACTION_PACKAGE_REPLACED) return

            if (action == Intent.ACTION_PACKAGE_REMOVED || action == Intent.ACTION_PACKAGE_FULLY_REMOVED) {
                viewModelScope.launch(Dispatchers.IO) {
                    if (pkg.isNotBlank()) {
                        configStore.updateConfig { cur ->
                            cur.copy(
                                allowedControlPackages = cur.allowedControlPackages - pkg,
                                blockedControlPackages = cur.blockedControlPackages - pkg
                            )
                        }
                        runCatching {
                            dao.insertActivityLog(
                                ActivityLogEntity(
                                    category = "APPS",
                                    emoji = "",
                                    summary = "App uninstalled: $pkg"
                                )
                            )
                        }
                    }
                    refreshInstalledAppsAndPrune()
                }
            } else if (action == Intent.ACTION_PACKAGE_ADDED || action == Intent.ACTION_PACKAGE_REPLACED) {
                viewModelScope.launch(Dispatchers.IO) {
                    if (pkg.isNotBlank() && action == Intent.ACTION_PACKAGE_ADDED) {
                        runCatching {
                            dao.insertActivityLog(
                                ActivityLogEntity(
                                    category = "APPS",
                                    emoji = "",
                                    summary = "New app installed: $pkg"
                                )
                            )
                        }
                    }
                    refreshInstalledAppsAndPrune()
                }
            }
        }
    }

    init {
        runCatching { voiceOut.prewarmElevenLabs() }
        _crashLogBanner.value = runCatching { configStore.consumeCrashLog() }.getOrNull()
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(ctx, packageMonitorReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }
        loadInstalledApps()

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val cfg = configStore.getConfig()
                manuallyStoppedWake = !cfg.wakeWordEnabled
                OrbStateBus.setHue(cfg.orbHueDegrees)
                OrbStateBus.setOverlaySettings(cfg.overlay)
                voiceIn.setWakeWord(cfg.wakeWord)
                voiceIn.setStopWord(cfg.stopWord)
                voiceIn.setRecognitionLanguage(cfg.speakingLanguageStyle)
                monitorManager.runTick { alertMsg, mood ->
                    viewModelScope.launch {
                        val finalAlert = applyLearnedOutputRulesIfNeeded("phone monitor alert", alertMsg, mood)
                        dao.insertChatMessage(ChatMessageEntity(role = "system", text = finalAlert))
                        voiceOut.enqueueSentence(finalAlert)
                    }
                }
            }
        }

        // Pause mic during assistant speech so Saim never hears itself, then immediately resume next turn
        viewModelScope.launch {
            var hasSeenSpeakingEmission = false
            voiceOut.isSpeaking.collect { speaking ->
                if (!hasSeenSpeakingEmission) {
                    hasSeenSpeakingEmission = true
                    if (!speaking) return@collect
                }
                if (speaking) {
                    voiceIn.pauseForSpeech()
                } else {
                    voiceIn.resumeAfterSpeech(config.value.followUpSeconds)
                }
            }
        }

        JarvisService.wakeRequestedListener = {
            viewModelScope.launch(Dispatchers.Main) {
                val keepWakeArmed = !manuallyStoppedWake && configStore.getConfig().wakeWordEnabled
                voiceIn.wakeImmediatelyForCommand(config.value.followUpSeconds, keepWakeArmedAfter = keepWakeArmed)
            }
        }
        JarvisService.stopRequestedListener = {
            viewModelScope.launch(Dispatchers.Main) {
                manuallyStoppedWake = true
                configStore.updateConfig { it.copy(wakeWordEnabled = false) }
                voiceIn.stopAll()
                voiceOut.stopSpeaking()
            }
        }
        JarvisService.alertListener = { msg ->
            viewModelScope.launch {
                val finalAlert = applyLearnedOutputRulesIfNeeded("incoming alert", msg, SituationMood.NOTIFICATION)
                dao.insertChatMessage(ChatMessageEntity(role = "system", text = finalAlert))
                voiceOut.enqueueSentence(finalAlert)
            }
        }
        GestureService.onWakeAssistantRequested = {
            viewModelScope.launch(Dispatchers.Main) {
                val keepWakeArmed = !manuallyStoppedWake && configStore.getConfig().wakeWordEnabled
                if (!JarvisService.isRunning) {
                    runCatching { JarvisService.start(ctx) }
                }
                if (hasMicPermission()) {
                    voiceIn.wakeImmediatelyForCommand(config.value.followUpSeconds, keepWakeArmedAfter = keepWakeArmed)
                }
            }
        }
        GestureService.onStopAndMuteRequested = {
            viewModelScope.launch(Dispatchers.Main) {
                voiceOut.stopSpeaking()
                val keepWake = !manuallyStoppedWake && configStore.getConfig().wakeWordEnabled
                if (keepWake) {
                    voiceIn.endConversationToStandby()
                } else {
                    voiceIn.stopAll()
                }
            }
        }
        GestureService.onStatusMessage = { msg ->
            viewModelScope.launch {
                dao.insertActivityLog(ActivityLogEntity(category = "GESTURE", emoji = "", summary = msg))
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

    fun hasCameraPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            ctx,
            android.Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun consumeCameraPermissionPrompt() {
        _pendingCameraPermissionPrompt.value = false
    }

    fun onCameraPermissionResult(granted: Boolean) {
        if (granted) {
            toggleGestureMode(enable = true, speakFeedback = true)
        } else {
            viewModelScope.launch {
                configStore.updateConfig { it.copy(gestureModeEnabled = false) }
                val msg = "Camera permission deny ki gayi hai — Touchless Hand Gesture control ke liye Camera permission allow karein."
                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Camera permission denied")
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg))
                voiceOut.enqueueSentence(msg)
            }
        }
    }

    fun toggleGestureMode(enable: Boolean, speakFeedback: Boolean = true) {
        viewModelScope.launch {
            if (enable) {
                if (!hasCameraPermission()) {
                    _pendingCameraPermissionPrompt.value = true
                    return@launch
                }
                configStore.updateConfig { it.copy(gestureModeEnabled = true) }
                GestureService.start(ctx)
                val msg = "Touchless Hand Gesture Mode ON kar diya hai. Open Palm se wake, Fist se mute & home, Swipe se navigation/scroll aur Pinch se tap ya play/pause kar sakte ho."
                OrbStateBus.setSituation(SituationMood.CAMERA, detail = "Gesture Mode ON")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                if (speakFeedback) voiceOut.enqueueSentence(msg)
            } else {
                configStore.updateConfig { it.copy(gestureModeEnabled = false) }
                GestureService.stop(ctx)
                val msg = "Touchless Hand Gesture Mode band kar diya hai — battery saving active."
                OrbStateBus.setSituation(SituationMood.SUCCESS, detail = "Gesture Mode OFF")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                if (speakFeedback) voiceOut.enqueueSentence(msg)
            }
        }
    }

    fun onMicPermissionDenied() {
        OrbStateBus.setRunState(JarvisRunState.ERROR, "Mic permission required")
        viewModelScope.launch {
            dao.insertChatMessage(
                ChatMessageEntity(
                    role = "warning",
                    text = "Microphone permission deny ki gayi hai — voice listening ke liye Mic allow karo (ya text chat use karo)."
                )
            )
        }
    }

    fun ensureWakeWordAutoStartedIfPermitted() {
        viewModelScope.launch {
            val cfg = runCatching { configStore.getConfig() }.getOrDefault(config.value)
            manuallyStoppedWake = !cfg.wakeWordEnabled
            if (!cfg.wakeWordEnabled || manuallyStoppedWake) {
                if (isListeningActive.value) {
                    voiceIn.stopAll()
                } else {
                    OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word OFF")
                }
                return@launch
            }
            if (hasMicPermission() && !isListeningActive.value) {
                if (!JarvisService.isRunning) {
                    runCatching { JarvisService.start(ctx) }
                }
                voiceIn.startAlwaysOnWakeWord(cfg.wakeWord)
            } else if (!voiceIn.isVoskModelInstalled()) {
                voiceIn.triggerWakeModelDownload(autoStartWakeIfEnabled = false)
            }
        }
    }

    fun downloadWakeModelNow() {
        val autoStart = config.value.wakeWordEnabled && !manuallyStoppedWake && hasMicPermission()
        voiceIn.triggerWakeModelDownload(autoStartWakeIfEnabled = autoStart)
    }

    fun toggleAssistantService() {
        val currentlyEnabled = isListeningActive.value || config.value.wakeWordEnabled
        if (currentlyEnabled) {
            manuallyStoppedWake = true
            voiceIn.stopAll()
            voiceOut.stopSpeaking()
            viewModelScope.launch {
                configStore.updateConfig { it.copy(wakeWordEnabled = false) }
            }
            if (JarvisService.isRunning && !overlaySettings.value.enabled) {
                JarvisService.stop(ctx)
            }
        } else {
            manuallyStoppedWake = false
            viewModelScope.launch {
                configStore.updateConfig { it.copy(wakeWordEnabled = true) }
            }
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
        val keepWakeArmed = config.value.wakeWordEnabled && !manuallyStoppedWake
        if (!JarvisService.isRunning) {
            JarvisService.start(ctx)
        }
        if (hasMicPermission()) {
            // Preserve user's Wake ON/OFF preference after single command completes
            voiceIn.wakeImmediatelyForCommand(config.value.followUpSeconds, keepWakeArmedAfter = keepWakeArmed)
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

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshInstalledAppsAndPrune()
        }
    }

    private suspend fun refreshInstalledAppsAndPrune(): List<InstalledControlApp> {
        val apps = runCatching { AppControlRegistry.loadInstalledLaunchableApps(ctx) }
            .getOrDefault(_installedApps.value)
        _installedApps.value = apps
        if (apps.isNotEmpty()) {
            val currentPkgs = apps.map { it.packageName }.toSet()
            val curCfg = configStore.getConfig()
            val pruned = AppControlRegistry.pruneMissingPackages(curCfg, currentPkgs)
            if (pruned !== curCfg) {
                configStore.updateConfig { AppControlRegistry.pruneMissingPackages(it, currentPkgs) }
            }
        }
        return apps
    }

    fun openAppControlSheet(highlightCategory: AppControlCategory? = null, reason: String? = null) {
        _highlightedControlCategory.value = highlightCategory
        _appControlPromptMessage.value = reason
        _showAppControlSheet.value = true
        loadInstalledApps()
    }

    fun dismissAppControlSheet() {
        _showAppControlSheet.value = false
        _highlightedControlCategory.value = null
        _appControlPromptMessage.value = null
    }

    fun toggleAppControlPackage(packageName: String, category: AppControlCategory) {
        viewModelScope.launch {
            configStore.updateConfig { cur ->
                val currentlyAllowed = AppControlRegistry.isPackageAllowed(
                    packageName = packageName,
                    category = category,
                    cfg = cur,
                    selfPackageName = ctx.packageName
                )
                if (currentlyAllowed) {
                    val nextAllowed = cur.allowedControlPackages - packageName
                    val nextBlocked = if (category.key in cur.allowedControlCategories) {
                        cur.blockedControlPackages + packageName
                    } else {
                        cur.blockedControlPackages
                    }
                    cur.copy(
                        allowedControlPackages = nextAllowed,
                        blockedControlPackages = nextBlocked
                    )
                } else {
                    val nextBlocked = cur.blockedControlPackages - packageName
                    val nextAllowed = if (category.key !in cur.allowedControlCategories) {
                        cur.allowedControlPackages + packageName
                    } else {
                        cur.allowedControlPackages
                    }
                    cur.copy(
                        allowedControlPackages = nextAllowed,
                        blockedControlPackages = nextBlocked
                    )
                }
            }
        }
    }

    fun toggleAppControlCategory(category: AppControlCategory, enabled: Boolean) {
        viewModelScope.launch {
            val catPkgs = _installedApps.value
                .filter { it.category == category }
                .map { it.packageName }
                .toSet()
            configStore.updateConfig { cur ->
                if (enabled) {
                    cur.copy(
                        allowedControlCategories = cur.allowedControlCategories + category.key,
                        blockedControlPackages = cur.blockedControlPackages - catPkgs
                    )
                } else {
                    cur.copy(
                        allowedControlCategories = cur.allowedControlCategories - category.key,
                        allowedControlPackages = cur.allowedControlPackages - catPkgs,
                        blockedControlPackages = cur.blockedControlPackages - catPkgs
                    )
                }
            }
        }
    }

    fun selectAllControlApps() {
        viewModelScope.launch {
            configStore.updateConfig { cur ->
                cur.copy(
                    allowedControlCategories = AppControlCategory.entries.map { it.key }.toSet(),
                    allowedControlPackages = emptySet(),
                    blockedControlPackages = emptySet()
                )
            }
        }
    }

    fun clearAllControlApps() {
        viewModelScope.launch {
            configStore.updateConfig { cur ->
                cur.copy(
                    allowedControlCategories = emptySet(),
                    allowedControlPackages = emptySet(),
                    blockedControlPackages = emptySet()
                )
            }
        }
    }

    fun startWatchAndLearnTraining(taskHint: String) {
        viewModelScope.launch {
            val access = JarvisAccess.ensureConnected(ctx)
            if (access == null) {
                val msg = JarvisAccess.diagnoseUnavailable(ctx)
                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Enable Accessibility")
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg))
                voiceOut.enqueueSentence(msg)
                return@launch
            }
            if (android.provider.Settings.canDrawOverlays(ctx)) {
                updateOverlay { it.copy(enabled = true) }
                if (!JarvisService.isRunning) {
                    JarvisService.start(ctx)
                }
            }
            TaskTrainingManager.startTraining(taskHint)
            val msg = "Train mode ऑन! मैं screen देख रहा हूँ, अब जिस app में जो task सिखाना है वो phone पर करके दिखाओ। ख़त्म होने पर Train mode off या सीख लिया बोलो।"
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun stopAndSaveTraining(name: String, triggerPhrases: String) {
        viewModelScope.launch {
            val saved = TaskTrainingManager.stopAndSave(dao, name, triggerPhrases)
            val msg = if (saved != null) {
                "बढ़िया! मैंने '${saved.name}' (${TaskTrainingManager.parseSteps(saved.stepsJson).size} steps) सीख लिया और normal mode में वापस आ गया। अब बस '${saved.triggerPhrases.substringBefore(",")}' बोलना!"
            } else {
                "कोई action record नहीं हुआ, normal mode में वापस आ गया हूँ।"
            }
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
            delay(1500L)
            if (!TaskTrainingManager.isRecording.value && !voiceOut.isSpeaking.value) {
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Normal mode active")
            }
        }
    }

    fun replayTrainedTask(task: TrainedTaskEntity) {
        viewModelScope.launch {
            val (_, msg) = TaskTrainingManager.replayTask(task, dao) { progress ->
                OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = progress)
            }
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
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
            voiceIn.setRecognitionLanguage(presetKey)
            val preset = com.example.ai.SpeakingStylePreset.fromKey(presetKey)
            val msg = "बढ़िया! अब मेरी बोलने की style '${preset.label}' set हो गयी है।"
            OrbStateBus.setSituation(SituationMood.HAPPY, detail = preset.label)
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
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
            voiceIn.setRecognitionLanguage(updatedCfg.speakingLanguageStyle)
            if (!isReset && customRule.isNotBlank()) {
                dao.insertMemoryFact(MemoryFactEntity(key = "local_speaking_style", value = customRule))
            }
            val reply = when {
                isReset -> "ठीक है यार, वापस अपनी natural Hinglish में आ गया हूँ!"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.ENGLISH_NATURAL.key ->
                    "Alright! I have switched to crisp natural English now."
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.SHUDDH_HINDI.key ->
                    "बढ़िया! अब मैं साफ़ Hindi में बात करूँगा।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.BHOJPURI.key ->
                    "बढ़िया बा भाई! अब हम Bhojpuri mix style में बतियाइब, का हाल बा?"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.HARYANVI.key ->
                    "घणी बढ़िया भाई! इब तेरे ते देसी Haryanvi अंदाज़ में बात करूँगा।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.PUNJABI_MIX.key ->
                    "वधिया वीरे! हुण तुहाड़े नाल Punjabi touch विच गल्ल करांगे।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.BAMBAIYA.key ->
                    "एकदम झकास भिड़ू! अब अपुन Bambaiya style में बोलेगा।"
                updatedCfg.speakingLanguageStyle == com.example.ai.SpeakingStylePreset.MARATHI_MIX.key ->
                    "एकदम भारी भावा! आता आपण Marathi touch मध्ये बोलूया।"
                else -> "सीख लिया यार! अब मैं तुम्हारी सिखायी हुई भाषा और style में बात करूँगा।"
            }
            OrbStateBus.setSituation(SituationMood.SALUTE, detail = "Style learned")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply))
            voiceOut.enqueueSentence(reply)
        }
    }

    private fun handleWakeSpeakerPcm(pcm: ShortArray) {
        val cfg = config.value
        val vpJson = secrets.value.ownerVoiceprintJson
        if (!cfg.speakerGuardEnabled || !cfg.ownerVoiceEnrolled || vpJson.isBlank()) {
            OrbStateBus.setActiveSpeaker(SpeakerIdentity.OWNER, 1f)
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            val res = voicePrintManager.verifyPcm(pcm, vpJson, cfg.ownerVoiceThreshold)
            OrbStateBus.setActiveSpeaker(res.identity, res.similarity)
        }
    }

    fun handleUserInput(rawText: String) {
        val text = rawText.trim()
        if (text.isBlank()) return

        viewModelScope.launch {
            try {
                configStore.recordInteraction()
                val cfg = configStore.getConfig()
                val guardActive = cfg.speakerGuardEnabled && cfg.ownerVoiceEnrolled
                val currentSpeaker = orbState.value.activeSpeaker
                val isGuest = guardActive && currentSpeaker == SpeakerIdentity.GUEST

                val userMood = OrbStateBus.resolveSituationMood(text, isUser = true)
                dao.insertChatMessage(
                    ChatMessageEntity(
                        role = if (isGuest) "guest" else "user",
                        text = text
                    )
                )
                OrbStateBus.setSituation(userMood, detail = if (isGuest) "Guest..." else "Processing...")

                // Guest Speaker Guard: refuse unapproved guests & isolate approved guests from Boss powers
                if (isGuest) {
                    if (!cfg.guestPermissionGranted) {
                        val simPct = (orbState.value.lastSpeakerScore * 100f).toInt().coerceIn(0, 100)
                        val requiresPin = configStore.getSecrets().safetyPin.isNotBlank()
                        _pendingGuestApproval.value = PendingGuestApproval(
                            commandText = text,
                            similarityPct = simPct,
                            requiresPin = requiresPin
                        )
                        val blockMsg = "आपकी आवाज़ Boss से match नहीं हुई। बिना Boss की permission के मैं किसी और की बात नहीं मान सकता — कृपया स्क्रीन पर Boss permission दें।"
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Boss permission required")
                        dao.insertChatMessage(ChatMessageEntity(role = "warning", text = blockMsg))
                        voiceOut.enqueueSentence(blockMsg)
                        return@launch
                    }
                    executeGuestRestrictedCommand(text)
                    return@launch
                }

                // Exit conversation / Stop word -> put SAIM to sleep until wakeWord ("saim") is spoken again
                val lowTrim = text.lowercase().trimEnd('.', '!', '?', '।')
                if (VoiceInputManager.matchesStopWord(text, cfg.stopWord)) {
                    voiceIn.endConversationToStandby()
                    val byeMsg = "ठीक है, जब ज़रूरत हो तब ${cfg.wakeWord} बोलना।"
                    OrbStateBus.setSituation(SituationMood.SLEEPY, detail = "Sleeping...")
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = byeMsg))
                    voiceOut.enqueueSentence(byeMsg)
                    return@launch
                }

                // Boss voice controls for Guest Permission
                if (lowTrim.containsAny("guest permission band", "guest revoke", "guest band", "kisi aur ki baat mat mano", "guest lock")) {
                    revokeGuestPermission()
                    return@launch
                }
                if (lowTrim.containsAny("allow guest", "guest allow", "guest permission de", "guest ki baat maano", "kisi aur ki baat mano")) {
                    grantGuestPermissionManual()
                    return@launch
                }

                // Step 1: Fast Intents (< 5ms, zero LLM unless user-taught rules need output adaptation!)
                when (val fast = fastRouter.tryHandle(text)) {
                    is FastIntentResult.Handled -> {
                        val finalReply = applyLearnedOutputRulesIfNeeded(text, fast.spokenReply, fast.mood)
                        OrbStateBus.setSituation(fast.mood, detail = finalReply)
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = finalReply))
                        dao.insertActivityLog(ActivityLogEntity(category = "VOICE", emoji = "", summary = text))
                        voiceOut.enqueueSentence(finalReply)
                        return@launch
                    }
                    is FastIntentResult.CreatureDemo -> {
                        val finalReply = applyLearnedOutputRulesIfNeeded(text, fast.spokenReply, fast.mood)
                        OrbStateBus.triggerCreatureAction(
                            mood = fast.mood,
                            gesture = fast.gesture,
                            number = fast.number,
                            motion = fast.motion,
                            durationMs = fast.durationMs,
                            detail = fast.detail.ifBlank { finalReply }
                        )
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = finalReply))
                        dao.insertActivityLog(ActivityLogEntity(category = "VOICE", emoji = "", summary = text))
                        voiceOut.enqueueSentence(finalReply)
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
                    is FastIntentResult.TeachLearnedRule -> {
                        saveLearnedRule(fast.ruleText, category = "output_rule")
                        val confirmMsg = "सीख लिया! अब से मैं इस बात का ध्यान रखूँगा: ${fast.ruleText}"
                        OrbStateBus.setSituation(SituationMood.SALUTE, detail = "Rule learned")
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = confirmMsg))
                        dao.insertActivityLog(ActivityLogEntity(category = "LEARN", emoji = "", summary = "Learned rule: ${fast.ruleText}"))
                        voiceOut.enqueueSentence(confirmMsg)
                        return@launch
                    }
                    FastIntentResult.ListLearnedRules -> {
                        val rules = getActiveLearnedRuleTexts()
                        val msg = if (rules.isEmpty()) {
                            "अभी तक कोई custom rule या output preference save नहीं है।"
                        } else {
                            "मैंने आपकी ये बातें सीख रखी हैं: " + rules.take(6).mapIndexed { i, r -> "${i + 1}. $r" }.joinToString("। ")
                        }
                        OrbStateBus.setSituation(SituationMood.FOCUSED, detail = "Learned rules (${rules.size})")
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                        voiceOut.enqueueSentence(msg)
                        return@launch
                    }
                    is FastIntentResult.ClearLearnedRules -> {
                        val removed = if (fast.query.isBlank()) {
                            dao.clearLearnedRules()
                        } else {
                            dao.forgetMemoryMatching(fast.query)
                        }
                        val msg = if (removed > 0) {
                            "ठीक है, मैंने वह सीख हटा दी है।"
                        } else {
                            "ऐसा कोई saved rule नहीं मिला।"
                        }
                        OrbStateBus.setSituation(SituationMood.SUCCESS, detail = "Rules updated")
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                        voiceOut.enqueueSentence(msg)
                        return@launch
                    }
                    is FastIntentResult.SetWakeListening -> {
                        if (!fast.enabled) {
                            manuallyStoppedWake = true
                            configStore.updateConfig { it.copy(wakeWordEnabled = false) }
                            voiceIn.stopAll()
                            if (JarvisService.isRunning && !overlaySettings.value.enabled) {
                                JarvisService.stop(ctx)
                            }
                            val msg = "ठीक है, wake word पूरी तरह बंद कर दिया है।"
                            OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word OFF")
                            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                            voiceOut.enqueueSentence(msg)
                        } else {
                            manuallyStoppedWake = false
                            configStore.updateConfig { it.copy(wakeWordEnabled = true) }
                            if (!JarvisService.isRunning) {
                                JarvisService.start(ctx)
                            }
                            if (hasMicPermission()) {
                                voiceIn.startAlwaysOnWakeWord(cfg.wakeWord)
                            }
                            val msg = "ठीक है, wake word चालू कर दिया है — बोलो ${cfg.wakeWord}।"
                            OrbStateBus.setSituation(SituationMood.HAPPY, detail = "Wake word ON")
                            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                            voiceOut.enqueueSentence(msg)
                        }
                        return@launch
                    }
                    is FastIntentResult.SetGestureMode -> {
                        if (fast.enabled && !hasCameraPermission()) {
                            _pendingCameraPermissionPrompt.value = true
                            val msg = "Hand Gesture Mode chalu karne ke liye screen par Camera permission allow karo."
                            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                            voiceOut.enqueueSentence(msg)
                        } else {
                            toggleGestureMode(enable = fast.enabled, speakFeedback = true)
                        }
                        return@launch
                    }
                    is FastIntentResult.SetLimitsVoice -> {
                        applyVoiceLimits(fast)
                        return@launch
                    }
                    is FastIntentResult.AddVoiceReminder -> {
                        addReminder(fast.title, fast.minutesFromNow)
                        val msg = applyLearnedOutputRulesIfNeeded(
                            text,
                            "Done! ${fast.minutesFromNow} minute बाद '${fast.title}' का reminder set कर दिया।",
                            SituationMood.ALARM_TIMER
                        )
                        OrbStateBus.setSituation(SituationMood.ALARM_TIMER, detail = fast.title)
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                        voiceOut.enqueueSentence(msg)
                        return@launch
                    }
                    is FastIntentResult.AddVoiceTodo -> {
                        addTodo(fast.title)
                        dao.insertMemoryFact(MemoryFactEntity(key = "todo_note", value = fast.title))
                        val msg = applyLearnedOutputRulesIfNeeded(
                            text,
                            "ठीक है, '${fast.title}' मैंने to-do list में याद रख लिया है।",
                            SituationMood.SUCCESS
                        )
                        OrbStateBus.setSituation(SituationMood.SUCCESS, detail = fast.title)
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                        voiceOut.enqueueSentence(msg)
                        return@launch
                    }
                    FastIntentResult.ListVoiceTodosAndReminders -> {
                        val pendingTodos = dao.getPendingTodos()
                        val pendingReminders = dao.getPendingReminders()
                        val parts = buildList {
                            if (pendingTodos.isNotEmpty()) {
                                add("To-do में: ${pendingTodos.take(5).joinToString(", ") { it.title }}")
                            }
                            if (pendingReminders.isNotEmpty()) {
                                add("Reminders में: ${pendingReminders.take(4).joinToString(", ") { it.title }}")
                            }
                        }
                        val rawMsg = if (parts.isEmpty()) "अभी कोई pending to-do या reminder नहीं है।" else parts.joinToString("। ")
                        val msg = applyLearnedOutputRulesIfNeeded(text, rawMsg, SituationMood.CALENDAR)
                        OrbStateBus.setSituation(SituationMood.CALENDAR, detail = "Tasks & Reminders")
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                        voiceOut.enqueueSentence(msg)
                        return@launch
                    }
                    is FastIntentResult.ReplayTrainedTask -> {
                        val task = dao.getAllTrainedTasks().firstOrNull { it.id == fast.taskId }
                        if (task != null) replayTrainedTask(task)
                        return@launch
                    }
                    is FastIntentResult.ReadUnreadMessages -> {
                        handleUnreadMessagesQuery(text, fast.appHint)
                        return@launch
                    }
                    is FastIntentResult.OpenAppBlocked -> {
                        val promptText = "${fast.appName} (${fast.category.title}) अभी App Control checklist में checked नहीं है। मैंने App Control list खोल दी है — '${fast.appName}' या '${fast.category.title}' को check करें।"
                        openAppControlSheet(highlightCategory = fast.category, reason = promptText)
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Check ${fast.appName}")
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = promptText))
                        voiceOut.enqueueSentence(promptText)
                        return@launch
                    }
                    FastIntentResult.ListInstalledApps -> {
                        val apps = kotlinx.coroutines.withContext(Dispatchers.IO) {
                            refreshInstalledAppsAndPrune()
                        }
                        val cfgNow = configStore.getConfig()
                        val permittedCount = apps.count {
                            AppControlRegistry.isPackageAllowed(it.packageName, it.category, cfgNow, ctx.packageName)
                        }
                        val sampleNames = apps.take(6).joinToString(", ") { it.label }
                        val rawReply = if (apps.isEmpty()) {
                            "Phone में अभी कोई launchable app list नहीं मिली।"
                        } else {
                            "आपके phone में total ${apps.size} apps हैं, जिनमें से $permittedCount apps को आपने SAIM control के लिए allow किया है। जैसे $sampleNames और बाकी सब। मैंने पूरी App Control checklist खोल दी है — नई install या delete की गई apps यहाँ अपने-आप update होती रहती हैं।"
                        }
                        val finalReply = applyLearnedOutputRulesIfNeeded(text, rawReply, SituationMood.OPEN_APP)
                        openAppControlSheet(reason = "Live installed apps list (${apps.size} total, $permittedCount allowed). Install/uninstall hone par list apne aap update ho jati hai.")
                        OrbStateBus.setSituation(SituationMood.OPEN_APP, detail = "${apps.size} Installed Apps")
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = finalReply))
                        voiceOut.enqueueSentence(finalReply)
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
                    val rawReport = AiRouter.cleanAiReplyText(monitorManager.buildUsageReportHinglish())
                    val report = applyLearnedOutputRulesIfNeeded(text, rawReport, SituationMood.MONITOR_ALERT)
                    OrbStateBus.setSituation(SituationMood.MONITOR_ALERT)
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = report))
                    voiceOut.enqueueSentence(report)
                    return@launch
                }

                // Morning Brief
                if (lower.containsAny("morning brief", "subah ka update", "aaj ka brief")) {
                    OrbStateBus.setSituation(SituationMood.MORNING_SUN, detail = "Morning Brief...")
                    voiceOut.enqueueSentence("Haan, aaj ka morning brief sunata hu.")
                    val city = locationHelper.getCityNameOrDefault("Delhi")
                    val wx = externalTools.fetchWeatherPrefetch(city)
                    val cal = deviceTools.readTodayCalendarEvents()
                    val headlines = externalTools.fetchNewsHeadlines()
                    val pendingTodos = dao.getPendingTodos()
                    val todoSummary = if (pendingTodos.isEmpty()) "" else "Aaj ke ${pendingTodos.size} pending kaam bhi hai."
                    val rawBrief = AiRouter.cleanAiReplyText("Good morning ${config.value.userName}! $wx. $cal. $todoSummary $headlines")
                    val brief = applyLearnedOutputRulesIfNeeded(text, rawBrief, SituationMood.MORNING_SUN)
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = brief))
                    voiceOut.enqueueSentence(brief.take(320))
                    return@launch
                }

                // Voice-editable UI & Wake Word customization (with undo snapshot)
                if (lower.containsAny("chat chhupao", "hide chat")) {
                    snapshotCurrentUi("Voice hide chat")
                    configStore.updateConfig { it.copy(showChatOnHome = false) }
                    val msg = "showChatOnHome = false"
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                    voiceOut.enqueueSentence("Home screen se chat chhupa di hai.")
                    return@launch
                }
                if (lower.containsAny("chat dikhao", "show chat")) {
                    snapshotCurrentUi("Voice show chat")
                    configStore.updateConfig { it.copy(showChatOnHome = true) }
                    val msg = "showChatOnHome = true"
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                    voiceOut.enqueueSentence("Home screen par chat dikha di hai.")
                    return@launch
                }
                if (lower.containsAny("font bada", "text bada")) {
                    snapshotCurrentUi("Voice font+")
                    val next = (config.value.fontScaleMultiplier + 0.15f).coerceAtMost(1.4f)
                    configStore.updateConfig { it.copy(fontScaleMultiplier = next) }
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "fontScale = ${"%.2f".format(next)}"))
                    voiceOut.enqueueSentence("Font thoda bada kar diya hai.")
                    return@launch
                }
                val wakeMatch = Regex("(?i)wake word\\s+([a-zA-Z]+)").find(text)
                if (wakeMatch != null) {
                    val newWake = wakeMatch.groupValues[1].lowercase().trim()
                    if (newWake.length >= 3) {
                        configStore.updateConfig { it.copy(wakeWord = newWake) }
                        voiceIn.setWakeWord(newWake)
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "wake = $newWake"))
                        voiceOut.enqueueSentence("Wake word ab $newWake set kar diya hai.")
                        return@launch
                    }
                }
                val stopWordMatch = Regex("(?i)stop word\\s+([a-zA-Z0-9]+)(?:\\s+(?:rakho|karo|set))?").find(text)
                if (stopWordMatch != null) {
                    val newStop = stopWordMatch.groupValues[1].lowercase().trim()
                    if (newStop.length >= 2) {
                        configStore.updateConfig { it.copy(stopWord = newStop) }
                        voiceIn.setStopWord(newStop)
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "stopWord = $newStop"))
                        voiceOut.enqueueSentence("Stop word ab '$newStop' set kar diya hai.")
                        return@launch
                    }
                }
                val titleMatch = Regex("(?i)title\\s+(.+?)\\s+(?:rakho|karo|set)$").find(text)
                if (titleMatch != null) {
                    val nextTitle = titleMatch.groupValues[1].trim().take(24)
                    if (nextTitle.isNotBlank()) {
                        snapshotCurrentUi("Voice title change")
                        configStore.updateConfig { it.copy(title = nextTitle) }
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "title = $nextTitle"))
                        voiceOut.enqueueSentence("Title $nextTitle kar diya hai.")
                        return@launch
                    }
                }

                // YouTube OAuth, Analytics & Comments
                if (lower.contains("youtube login")) {
                    OrbStateBus.setSituation(SituationMood.YOUTUBE)
                    voiceOut.enqueueSentence("YouTube login browser khol raha hu, permission allow kar do.")
                    val res = youtubeManager.startLoopbackOAuthFlow()
                    val msg = res.getOrElse { it.message ?: "YouTube login fail hua" }
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                    voiceOut.enqueueSentence(msg)
                    return@launch
                }
                if (lower.contains("youtube") && lower.containsAny("comment", "comments")) {
                    fetchYouTubeComments()
                    return@launch
                }
                if (lower.contains("youtube") && (lower.contains("report") || lower.contains("analytics") || lower.contains("views"))) {
                    OrbStateBus.setSituation(SituationMood.YOUTUBE)
                    voiceOut.enqueueSentence("Haan, channel ka data dekhta hu.")
                    val res = youtubeManager.fetchWeeklyReport()
                    val msg = res.fold(
                        onSuccess = {
                            _youtubeReport.value = it
                            "Pichhle hafte ${it.views} views aur ${it.subscribersGained} naye subscribers aaye. ${it.hinglishSummary}"
                        },
                        onFailure = { it.message ?: "YouTube analytics error" }
                    )
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                    voiceOut.enqueueSentence(msg)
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

                // Video editing coaching via voice (strictly clean coaching—no clutter UI)
                if (lower.containsAny("video edit", "video ko edit", "video editing", "reel edit", "capcut", "vn edit", "retention", "editing me help", "edit krne me help", "edit karne me help", "edit karne me madad")) {
                    OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Editing Coach")
                    voiceOut.enqueueSentence("Haan, video editing tips deta hu.")
                    val coachPrompt = """
                        You are SAIM Viral Video Editing Coach. Output ONLY clean conversational Romanized Hinglish spoken advice (NO markdown, NO bullet symbols, NO arrows, NO brackets, NO emojis).
                        Give crisp practical coaching on 2-second hook, cut rhythm, captions, pacing, and viewer retention for: "$text"
                    """.trimIndent()
                    val reply = AiRouter.cleanAiReplyText(aiRouter.generateCodeOrAnalysis(coachPrompt))
                    _creatorOutput.value = reply
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply))
                    voiceOut.enqueueSentence(reply.take(320))
                    return@launch
                }

                // Coding request (`code_write` / `code_edit`)
                if (lower.containsAny("code likho", "write code", "function banao", "debug karo", "code edit", "ise edit karo", "update last code")) {
                    OrbStateBus.setSituation(SituationMood.CODE, detail = "Coding...")
                    voiceOut.enqueueSentence("Code taiyar kar raha hu.")
                    val prompt = if (lower.containsAny("code edit", "ise edit karo", "update last code") && _lastGeneratedCode.value.isNotBlank()) {
                        "Edit this existing code according to instruction '$text'. Return complete updated code:\n${_lastGeneratedCode.value}"
                    } else {
                        "Write clean, complete code for: $text"
                    }
                    val code = aiRouter.generateCodeOrAnalysis(prompt)
                    _lastGeneratedCode.value = code
                    copyToClipboard(code)
                    val summary = "Code taiyar karke clipboard par copy kar diya hai, Creator tab may bhi dekh sakte ho."
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "$summary\n\n$code"))
                    voiceOut.enqueueSentence(summary)
                    return@launch
                }

                // Memory forget ("bhool jao")
                if (lower.contains("bhool jao") || lower.contains("forget ")) {
                    val target = text.replace(Regex("(?i)(bhool jao|forget)"), "").trim()
                    val removed = if (target.isNotBlank()) dao.forgetMemoryMatching(target) else 0
                    val reply = if (removed > 0) "Theek hai, wo baat maine bhula di." else "Aisi koi baat meri memory may nahi mili."
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply))
                    voiceOut.enqueueSentence(reply)
                    return@launch
                }

                // Phone Agent multi-step task (English + Hinglish + Hindi Devanagari STT UI control)
                val looksLikePureQuestion = lower.containsAny(
                    "kya hai", "kaun hai", "kaise kare", "kaise banaye", "how does", "what is ", "who is ",
                    "how to ", "tips", "explain", "kyu ", "kyun ", "क्या है", "कैसे करें", "क्यों "
                ) && !lower.containsAny(
                    "khol", "open", "tap", "click", "scroll", "swipe", "type", "likh", "bhej", "send",
                    "dabao", "search", "padh", "read", "खोल", "लिख", "भेज", "दबाओ", "स्क्रॉल", "टैप", "क्लिक", "सर्च", "पढ़"
                )
                val isPhoneControlGoal = !looksLikePureQuestion && lower.containsAny(
                    "bhejo", "bhej ", "bhej do", "send ", "message ", "messages", "msg ", "massage ", "reply ",
                    "unread", "अपठित", "व्हाट्सएप", "whatsapp", "मेसेज", "मैसेज", "भेजो", "भेज दो", "रिप्लाई",
                    "order ", "search", "सर्च", "khojo", "dhundo", "play on ", "चलाओ",
                    "tap ", "tap kar", "टैप", "click ", "क्लिक", "dabao", "दबाओ", "press ", "select ", "चुनो",
                    "scroll", "स्क्रॉल", "swipe", "स्वाइप", "niche ja", "upar ja", "नीचे जा", "ऊपर जा",
                    "type ", "टाइप", "likho", "लिखो", "likh ", "लिख ",
                    "open ", "kholo", "khol ke", "खोलो", "खोल के", "chalao", "settings me", "सेटिंग",
                    "on karo", "off karo", "chalu kar", "enable ", "disable ", "band kar",
                    "ऑन कर", "ऑफ कर", "चालू कर", "बंद कर", "बटन",
                    "pinterest", "पिनटेरेस्ट", "instagram", "इंस्टाग्राम", "youtube pe", "youtube par", "यूट्यूब पर", "यूट्यूब पे",
                    "telegram", "टेलीग्राम", "chrome", "क्रोम", "facebook", "फेसबुक", "amazon", "flipkart",
                    "wi-fi", "wifi", "bluetooth", "hotspot"
                )
                if (isPhoneControlGoal) {
                    OrbStateBus.setRunState(JarvisRunState.THINKING, "Planning phone control...")
                    try {
                        val activeRules = getActiveLearnedRuleTexts()
                        if (_installedApps.value.isEmpty()) {
                            _installedApps.value = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                AppControlRegistry.loadInstalledLaunchableApps(ctx)
                            }
                        }
                        val rawAgentResult = AiRouter.cleanAiReplyText(
                            phoneAgent.runGoal(
                                goal = text,
                                maxSteps = config.value.agentMaxSteps,
                                learnedRules = activeRules,
                                runtimeConfig = cfg,
                                installedApps = _installedApps.value,
                                onStepNote = { note -> OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = note) },
                                onNeedsRiskConfirmation = { msg -> requestConfirmation(msg) },
                                onAppControlBlocked = { appName, _, category ->
                                    openAppControlSheet(
                                        highlightCategory = category,
                                        reason = "$appName (${category.title}) control karne ke liye checkbox tick karein."
                                    )
                                }
                            )
                        ).ifBlank { "Phone control action complete नहीं हो पाया।" }
                        val result = applyLearnedOutputRulesIfNeeded(text, rawAgentResult, SituationMood.PHONE_AGENT)
                        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = result))
                        voiceOut.enqueueSentence(result)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Control error")
                        val errMsg = "Phone control me samasya aayi: ${e.localizedMessage ?: "AI provider ya Accessibility check karo."}"
                        configStore.updateConfig { it.copy(lastError = errMsg) }
                        dao.insertChatMessage(ChatMessageEntity(role = "warning", text = errMsg))
                        voiceOut.enqueueSentence(errMsg)
                    }
                    return@launch
                }

                // Step 3: General Streaming Hinglish Chat (with Weather / News Prefetch + Learned Rules)
                OrbStateBus.setRunState(JarvisRunState.THINKING, "Soch raha hu...")
                try {
                    val prefetched = buildPrefetchIfNeeded(lower)
                    val screen = liveScreen.value
                    val hasAccessNow = JarvisAccess.instance != null || JarvisAccess.isEnabledInSystemSettings(ctx)
                    val hasNotifNow = JarvisNotif.instance != null || JarvisNotif.isEnabledInSettings(ctx)
                    val allFacts = dao.getAllMemoryFacts()
                    val activeRules = allFacts
                        .filter { it.category == "output_rule" || it.category == "behavior_rule" }
                        .map { it.value }
                    val personalFacts = allFacts
                        .filter { it.category != "output_rule" && it.category != "behavior_rule" }
                        .take(10)
                        .joinToString("; ") { "${it.key}=${it.value}" }
                    val history = dao.getRecentChatMessages(6).reversed().joinToString("\n") { "${it.role}: ${it.text}" }
                    val dynamicCtx = buildString {
                        appendLine("Time: ${java.text.SimpleDateFormat("h:mm a, EEEE", java.util.Locale.getDefault()).format(java.util.Date())}")
                        appendLine("Current screen: ${screen.appLabel} (${screen.packageName}), isHome=${screen.isHomeScreen}")
                        appendLine("Accessibility active right now: $hasAccessNow")
                        appendLine("Notification access active: $hasNotifNow")
                        appendLine("User name: ${config.value.userName}")
                        if (personalFacts.isNotBlank()) appendLine("User Memory: $personalFacts")
                        if (prefetched.isNotBlank()) appendLine("Prefetched data: $prefetched")
                    }

                    val rawReply = aiRouter.streamChatHinglish(
                        dynamicContext = dynamicCtx,
                        historyText = history,
                        userMessage = text,
                        learnedRules = activeRules,
                        onSentenceReady = { sentence ->
                            val cleanSentence = AiRouter.cleanAiReplyText(sentence)
                            if (cleanSentence.isNotBlank()) {
                                voiceOut.enqueueSentence(cleanSentence)
                            }
                        }
                    )

                    val sayText = AiRouter.cleanAiReplyText(rawReply).ifBlank { rawReply.trim() }
                    val mood = OrbStateBus.resolveSituationMood(sayText)

                    OrbStateBus.setSituation(mood, detail = sayText.take(40))
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = sayText))

                    // Automatically extract subtle ongoing rules or personal facts taught in free conversation
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            aiRouter.extractImplicitRuleOrFact(text)?.let { (cat, ruleVal) ->
                                if (cat == "output_rule" || cat == "behavior_rule") {
                                    saveLearnedRule(ruleVal, category = cat)
                                } else {
                                    dao.insertMemoryFact(MemoryFactEntity(key = buildRuleKey(ruleVal, "fact"), value = ruleVal, category = cat))
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    OrbStateBus.setRunState(JarvisRunState.ERROR, e.message ?: "AI error")
                    val errMsg = "AI response fail hua: ${e.localizedMessage ?: "Network/App Check error"}"
                    configStore.updateConfig { it.copy(lastError = errMsg) }
                    dao.insertChatMessage(ChatMessageEntity(role = "warning", text = errMsg))
                }
            } finally {
                voiceIn.ensureResumeIfConversationIdle(voiceOut.isSpeaking.value)
            }
        }
    }

    private suspend fun handleUnreadMessagesQuery(userText: String, appHint: String) {
        OrbStateBus.setSituation(SituationMood.NOTIFICATION, detail = "Checking unread messages...")
        val cfg = configStore.getConfig()
        val appsCatalog = _installedApps.value.ifEmpty {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                AppControlRegistry.loadInstalledLaunchableApps(ctx)
            }.also { _installedApps.value = it }
        }
        val explicitTarget = if (appHint.isNotBlank()) {
            AppControlRegistry.detectTargetAppInCommand(appHint, appsCatalog)
        } else null

        // 1. Try active Notification Listener first (reads unread messages immediately without needing screen changes)
        val hasNotifAccess = JarvisNotif.instance != null || JarvisNotif.isEnabledInSettings(ctx)
        if (hasNotifAccess) {
            if (JarvisNotif.instance == null) {
                JarvisNotif.requestRebindIfEnabled(ctx)
                delay(450L)
            }
            JarvisNotif.instance?.refreshActive()
            val allNotifs = activeNotifications.value
            val msgNotifs = allNotifs.filter { n ->
                val p = n.packageName.lowercase()
                val textLower = "${n.title} ${n.text}".lowercase()
                val isSummaryNoise = textLower.contains("checking for new messages") ||
                    textLower.contains("backup in progress")
                val matchesTarget = when {
                    explicitTarget != null -> n.packageName == explicitTarget.packageName
                    appHint.isNotBlank() -> p.contains(appHint.lowercase()) || n.appName.contains(appHint, ignoreCase = true)
                    else -> {
                        p.containsAny("whatsapp", "telegram", "messaging", "mms", "sms", "instagram", "discord", "signal", "snapchat", "messenger") ||
                            n.hasReplyAction
                    }
                }
                matchesTarget && !isSummaryNoise && (n.title.isNotBlank() || n.text.isNotBlank())
            }
            if (msgNotifs.isNotEmpty()) {
                val lines = msgNotifs.take(6).joinToString("। ") { n ->
                    val detail = listOf(n.title, n.text.take(120)).filter { it.isNotBlank() }.joinToString(": ")
                    "${n.appName} par $detail"
                }
                val raw = "Unread messages मिले हैं: $lines"
                val finalReply = applyLearnedOutputRulesIfNeeded(userText, raw, SituationMood.NOTIFICATION)
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = finalReply))
                voiceOut.enqueueSentence(finalReply)
                return
            }
        }

        // 2. Fallback: Read directly inside Messaging App via Accessibility (even if notifications were swiped away!)
        val access = JarvisAccess.ensureConnected(ctx)
        if (access == null) {
            val diag = JarvisAccess.diagnoseUnavailable(ctx)
            val fullMsg = if (!hasNotifAccess) {
                "$diag साथ ही unread messages के लिए Notification Access भी Settings में चालू कर सकते हैं।"
            } else {
                "Notification tray में अभी कोई नया unread message नहीं दिखा, और screen से पढ़ने के लिए $diag"
            }
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Enable Access")
            dao.insertChatMessage(ChatMessageEntity(role = "warning", text = fullMsg))
            voiceOut.enqueueSentence(fullMsg)
            return
        }

        val currentScreen = access.refreshScreenTree()
        val currentResolved = if (currentScreen.packageName.isNotBlank() &&
            currentScreen.packageName != ctx.packageName &&
            !JarvisAccess.isSystemNeutralPackage(currentScreen.packageName)
        ) {
            AppControlRegistry.resolveAppForPackage(ctx, currentScreen.packageName, appsCatalog)
        } else null

        val screenTarget = explicitTarget
            ?: currentResolved?.takeIf { it.category == AppControlCategory.MESSAGING }
            ?: appsCatalog.firstOrNull { it.packageName == "com.whatsapp" }
            ?: appsCatalog.firstOrNull { it.packageName == "com.whatsapp.w4b" }
            ?: appsCatalog.firstOrNull { it.category == AppControlCategory.MESSAGING }

        if (screenTarget == null) {
            val msg = "Phone में कोई supported messaging app (जैसे WhatsApp या Messages) नहीं मिला।"
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
            return
        }

        if (!AppControlRegistry.isPackageAllowed(screenTarget.packageName, screenTarget.category, cfg, ctx.packageName)) {
            val blockedMsg = "Notification tray में अभी कोई unread message नहीं मिला। ${screenTarget.label} खोल कर screen से unread messages पढ़ने के लिए App Control checklist में '${screenTarget.label}' या '${screenTarget.category.title}' को check कर दें।"
            openAppControlSheet(highlightCategory = screenTarget.category, reason = blockedMsg)
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Check ${screenTarget.label}")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = blockedMsg))
            voiceOut.enqueueSentence(blockedMsg)
            return
        }

        OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "Reading ${screenTarget.label}...")
        var screenAfter = currentScreen
        if (screenAfter.packageName != screenTarget.packageName) {
            val launched = access.launchAppByPackageOrQuery(screenTarget.label, screenTarget.packageName)
            if (!launched) {
                val msg = "${screenTarget.label} open नहीं हो पाया।"
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg))
                voiceOut.enqueueSentence(msg)
                return
            }
            delay(1300L)
            screenAfter = access.refreshScreenTree()
        }

        // If on Chats list and there is an "Unread" / "अपठित" filter chip that isn't selected, tap it!
        val unreadChip = screenAfter.nodes.firstOrNull { node ->
            val lbl = node.label.lowercase()
            node.clickable && !node.selected &&
                (lbl == "unread" || lbl.startsWith("unread ") || lbl.contains("अपठित"))
        }
        if (unreadChip != null) {
            access.tapNode(unreadChip.index)
            delay(700L)
            screenAfter = access.refreshScreenTree()
        }

        val activeRules = getActiveLearnedRuleTexts()
        val extractPrompt = buildString {
            appendLine("Read ONLY the visible unread messages or unread chats from this ${screenTarget.label} accessibility screen.")
            appendLine("User asked: \"$userText\"")
            if (activeRules.isNotEmpty()) {
                appendLine("USER OUTPUT RULES (MUST FOLLOW):")
                activeRules.forEach { appendLine("- $it") }
            }
            appendLine("Screen elements:")
            appendLine(screenAfter.toPromptTree())
            appendLine()
            appendLine("Reply in clean conversational Hinglish (NO markdown, NO brackets, NO bullet symbols). Clearly list sender name + unread message/count if visible, or honestly state if no unread messages are currently visible on screen.")
        }
        val extracted = AiRouter.cleanAiReplyText(
            aiRouter.generateTextUtility(
                systemPrompt = "You read visible unread messages and unread chat rows accurately from an Android accessibility screen dump. Output ONLY clean Hinglish spoken text.",
                userPrompt = extractPrompt,
                temperature = 0.2
            )
        )
            .ifBlank { "Screen par abhi koi unread message clear nahi dikh raha hai." }
        val finalReply = applyLearnedOutputRulesIfNeeded(userText, extracted, SituationMood.NOTIFICATION)
        OrbStateBus.setSituation(SituationMood.NOTIFICATION, detail = "${screenTarget.label} messages")
        dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = finalReply))
        voiceOut.enqueueSentence(finalReply)
    }

    private suspend fun getActiveLearnedRuleTexts(): List<String> {
        return dao.getAllMemoryFacts()
            .filter { it.category == "output_rule" || it.category == "behavior_rule" }
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
    }

    private suspend fun applyLearnedOutputRulesIfNeeded(
        userText: String,
        rawReply: String,
        mood: SituationMood
    ): String {
        val rules = getActiveLearnedRuleTexts()
        if (rules.isEmpty() || rawReply.isBlank()) return rawReply
        return aiRouter.adaptOutputToUserRules(
            userQuery = userText,
            rawToolOutput = rawReply,
            learnedRules = rules,
            isErrorOrPermissionWarning = (mood == SituationMood.CAUTION)
        )
    }

    private suspend fun saveLearnedRule(rawRule: String, category: String = "output_rule") {
        val clean = rawRule.trim()
        if (clean.isBlank()) return
        val newContentTokens = extractRuleContentTokens(clean)
        val existingRules = dao.getAllMemoryFacts().filter {
            it.category == "output_rule" || it.category == "behavior_rule"
        }
        // Remove near-duplicate OR same-topic updated rules so newest user preference supersedes older ones cleanly
        for (old in existingRules) {
            val oldContentTokens = extractRuleContentTokens(old.value)
            val shared = newContentTokens intersect oldContentTokens
            val unionSize = (newContentTokens + oldContentTokens).size.coerceAtLeast(1)
            val overlapRatio = shared.size.toFloat() / unionSize.toFloat()
            if (old.value.equals(clean, ignoreCase = true) ||
                overlapRatio >= 0.45f ||
                shared.size >= 2
            ) {
                dao.deleteMemoryFact(old.id)
            }
        }
        dao.insertMemoryFact(
            MemoryFactEntity(
                key = buildRuleKey(clean, prefix = "rule"),
                value = clean,
                category = category
            )
        )
    }

    private fun extractRuleContentTokens(text: String): Set<String> {
        val stopWords = setOf(
            "ab", "se", "aaj", "nahi", "mat", "bolo", "bolni", "bolna", "batana", "batao",
            "sirf", "kewal", "keval", "puri", "poori", "pura", "poora", "karo", "kar", "hai", "aur",
            "only", "just", "the", "and", "not", "never", "always", "hamesha", "chahiye", "dena", "me", "ka", "ki", "ke",
            "नहीं", "मत", "बोलो", "बोलना", "बताना", "बताओ", "सिर्फ", "केवल", "करो", "है", "और", "हमेशा", "चाहिए"
        )
        return text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stopWords }
            .toSet()
    }

    private fun buildRuleKey(text: String, prefix: String = "rule"): String {
        val tokens = extractRuleContentTokens(text).take(2)
        val slug = if (tokens.isEmpty()) "custom" else tokens.joinToString("_")
        return "${prefix}_$slug"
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
            voiceOut.enqueueSentence("Emergency SOS 6 second may bhej raha hu, rokne ke liye cancel dabao.")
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
                "EMERGENCY SOS from ${config.value.userName} via SAIM! Please call immediately.$locSuffix"
            )
            val msg = if (sent > 0) "SOS alert $sent contacts ko bhej diya hai." else "SOS contacts settings may save nahi hai!"
            dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg))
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
        val prevKey = configStore.getSecrets().elevenLabsApiKey.trim()
        configStore.saveSecrets(updated)
        val refreshed = configStore.getSecrets()
        _secrets.value = refreshed
        if (refreshed.elevenLabsApiKey.trim() != prevKey) {
            voiceOut.resetWarningState()
        }
    }

    fun updateSecrets(transform: (JarvisSecrets) -> JarvisSecrets) {
        val prev = configStore.getSecrets()
        val next = transform(prev)
        configStore.saveSecrets(next)
        val refreshed = configStore.getSecrets()
        _secrets.value = refreshed
        if (refreshed.elevenLabsApiKey.trim() != prev.elevenLabsApiKey.trim()) {
            voiceOut.resetWarningState()
        }
    }

    fun restoreBundledSecret(field: JarvisConfigStore.BundledSecretField) {
        val prevEleven = configStore.getSecrets().elevenLabsApiKey.trim()
        configStore.restoreBundledSecret(field)
        val refreshed = configStore.getSecrets()
        _secrets.value = refreshed
        if (refreshed.elevenLabsApiKey.trim() != prevEleven) {
            voiceOut.resetWarningState()
        }
    }

    private fun applyVoiceLimits(cmd: FastIntentResult.SetLimitsVoice) {
        viewModelScope.launch {
            val cur = configStore.getConfig()
            if (cmd.queryOnly) {
                val msg = "Tumhari daily screen limit ${cur.dailyScreenLimitMin} minute, Insta limit ${cur.instaLimitMin} minute, aur quiet hours ${cur.quietStartHour} baje se ${cur.quietEndHour} baje tak set hai."
                OrbStateBus.setSituation(SituationMood.MONITOR_ALERT, detail = "Screen Limits")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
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
                cmd.dailyLimitMin != null -> "Daily screen limit ${nextDaily} minute set kar di."
                cmd.instaLimitMin != null -> "Instagram limit ${nextInsta} minute set kar di."
                cmd.quietStartHour == 0 && cmd.quietEndHour == 0 -> "Quiet hours band kar diye hai."
                cmd.quietStartHour != null -> "Quiet hours ${nextQuietStart} baje se ${nextQuietEnd} baje tak set kar diye."
                else -> "Limits update kar di hai."
            }
            OrbStateBus.setSituation(SituationMood.SETTINGS_GEAR, detail = "Limits updated")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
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
            val access = JarvisAccess.ensureConnected(ctx)
            if (access == null) {
                dao.insertChatMessage(ChatMessageEntity(role = "warning", text = JarvisAccess.diagnoseUnavailable(ctx)))
                return@launch
            }
            OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "Control Test: Opening Settings")
            val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            delay(1000L)
            val scrolled = access.scrollDirection("DOWN")
            val msg = if (scrolled) "Control test pass: Settings khol ke scroll kar diya!" else "Control test: Settings khula par scroll fail hua."
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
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

    fun generateThumbnail(title: String, subtitle: String, scale: Float) {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.DESIGN, detail = "Rendering PNG...")
            val res = externalTools.generateThumbnailPng(title, subtitle, titleScale = scale)
            _creatorOutput.value = res.getOrElse { "Thumbnail error: ${it.message}" }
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
            val approved = requestConfirmation("YouTube par video upload karu: '$title'?")
            if (!approved) {
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = "YouTube upload cancel kar diya."))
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
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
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
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = summary))
                    voiceOut.enqueueSentence(summary.take(240))
                },
                onFailure = { err ->
                    val msg = "Comments error: ${err.message}"
                    _creatorOutput.value = msg
                    dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg))
                }
            )
        }
    }

    fun replyToYouTubeComment(commentId: String, replyText: String) {
        if (commentId.isBlank() || replyText.isBlank()) return
        viewModelScope.launch {
            val approved = requestConfirmation("YouTube comment par ye reply post karu: '$replyText'?")
            if (!approved) return@launch
            val msg = youtubeManager.postCommentReply(commentId, replyText)
                .getOrElse { "Reply error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun setYouTubeVideoThumbnail(videoId: String, imageUri: Uri) {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Uploading thumbnail...")
            val msg = youtubeManager.setVideoThumbnail(videoId, imageUri)
                .getOrElse { "Thumbnail upload error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun fetchYouTubePlaylists() {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Fetching playlists...")
            val msg = youtubeManager.fetchPlaylists().getOrElse { "Playlist error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun fetchMetaStats() {
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.FIRE_HYPE, detail = "Fetching Meta stats...")
            val msg = youtubeManager.fetchMetaStats().getOrElse { "Meta error: ${it.message}" }
            _creatorOutput.value = msg
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun generateYouTubeIdeas(topic: String) {
        if (topic.isBlank()) {
            _creatorOutput.value = "Pehle video topic likho, fir Titles/Hooks generate karo."
            return
        }
        viewModelScope.launch {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Generating titles & hooks...")
            _creatorOutput.value = "Generating YouTube titles, hooks & SEO tags..."
            youtubeManager.fetchKeywordAndTitleIdeas(topic.trim()).fold(
                onSuccess = { ideas ->
                    val cleanIdeas = AiRouter.cleanAiReplyText(ideas).ifBlank { ideas.trim() }
                    _creatorOutput.value = cleanIdeas
                    dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = cleanIdeas))
                    voiceOut.enqueueSentence(cleanIdeas.take(260))
                },
                onFailure = { err ->
                    val msg = "YouTube ideas error: ${err.message}"
                    _creatorOutput.value = msg
                    dao.insertChatMessage(ChatMessageEntity(role = "warning", text = msg))
                }
            )
        }
    }

    fun reportCreatorStatus(message: String) {
        if (message.isNotBlank()) {
            _creatorOutput.value = message
        }
    }

    fun refreshJarvisFiles() {
        _jarvisFiles.value = deviceTools.listJarvisFiles()
    }

    fun saveJarvisNoteFile(name: String, content: String) {
        if (name.isBlank() || content.isBlank()) {
            _creatorOutput.value = "File name aur note content dono bharo."
            return
        }
        val path = deviceTools.saveTextFile(name, content)
        _creatorOutput.value = "Saved note file: $path"
        refreshJarvisFiles()
    }

    fun deleteJarvisFile(fileNameWithSize: String) {
        val cleanName = fileNameWithSize.substringBeforeLast(" (").trim()
        deviceTools.deleteJarvisFile(cleanName)
        refreshJarvisFiles()
    }

    fun addCalendarEventQuick(title: String) {
        if (title.isBlank()) return
        val ok = deviceTools.insertCalendarEvent(title.trim(), System.currentTimeMillis() + 3_600_000L)
        val msg = if (ok) "Calendar may '$title' (1 hour baad) add kar diya hai!" else "Calendar write permission allow karo Settings may."
        viewModelScope.launch {
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
        }
    }

    fun previewMood(mood: SituationMood) {
        OrbStateBus.setSituation(mood, detail = mood.name)
    }

    private suspend fun executeGuestRestrictedCommand(text: String) {
        val lower = text.lowercase().trimEnd('.', '!', '?')

        if (VoiceInputManager.matchesStopWord(text, config.value.stopWord)) {
            voiceIn.endConversationToStandby()
            val byeMsg = "जी ठीक है, ज़रूरत हो तो ${config.value.wakeWord} बोलिएगा।"
            OrbStateBus.setSituation(SituationMood.SLEEPY, detail = "Sleeping...")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = byeMsg))
            voiceOut.enqueueSentence(byeMsg)
            return
        }

        if (FastIntentRouter.isQuickGreeting(text)) {
            val greetMsg = "नमस्ते जी! बताइए, मैं आपकी क्या मदद कर सकता हूँ?"
            OrbStateBus.setSituation(SituationMood.HAPPY, detail = "Guest Greeting")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = greetMsg))
            voiceOut.enqueueSentence(greetMsg)
            return
        }

        // Block private Boss data, device automation, calls/SMS, SOS, GitHub/Settings/Limits/Language changes
        val isRestrictedOwnerAction = lower.containsAny(
            "sos", "bachao", "emergency", "call ", "dial", "phone lagao",
            "message", "whatsapp", "sms", "bhejo", "send ", "reminder", "to-do", "todo",
            "diary", "memory", "bhool jao", "forget", "expense", "kharcha", "usage report",
            "screen time", "morning brief", "notification", "train mode", "seekh liya",
            "settings", "limit", "quiet hours", "wake word", "orb ", "overlay", "wallpaper",
            "shortcut", "youtube login", "youtube report", "youtube playlist", "youtube comment",
            "insta stats", "meta stats", "meta report", "github", "commit", "revert",
            "open ", "kholo", "tap ", "scroll ", "click ", "dnd", "brightness",
            "auto rotate", "alarm ", "torch", "flashlight", "local bhasha", "style reset",
            "bolne ka style", "rule", "niyam", "tareeka", "tarika", "mat bol", "nahi bol",
            "allow guest", "guest permission", "guest lock"
        ) && FastIntentRouter.parseMusicCommand(text) == null
        if (isRestrictedOwnerAction) {
            val lockedMsg = "माफ़ कीजिए जी, यह personal data और phone control सिर्फ़ Boss के लिए locked है। मैं आपके लिए सामान्य सवाल, मौसम, ख़बरें, समय या music में मदद कर सकता हूँ।"
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Boss Only Action")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = lockedMsg))
            voiceOut.enqueueSentence(lockedMsg)
            return
        }

        // Safe time / date / timer / music / camera / video coaching
        if (lower.containsAny("kitne baje", "time kya", "samay kya", "what time")) {
            val sdf = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)
            val msg = "जी, अभी ${sdf.format(java.util.Date())} हुए हैं।"
            OrbStateBus.setSituation(SituationMood.ALARM_TIMER, detail = "Time")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
            return
        }
        if (lower.containsAny("kaun sa din", "aaj date", "tarikh", "what day", "today's date")) {
            val sdf = java.text.SimpleDateFormat("EEEE, d MMMM yyyy", java.util.Locale.US)
            val msg = "जी, आज ${sdf.format(java.util.Date())} है।"
            OrbStateBus.setSituation(SituationMood.ALARM_TIMER, detail = "Date")
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
            return
        }
        if (FastIntentRouter.parseMusicCommand(text) != null || lower.containsAny("volume badhao", "volume kam", "awaaz badhao", "awaaz kam")) {
            val fast = fastRouter.tryHandle(text)
            if (fast is FastIntentResult.Handled) {
                val politeReply = "जी, ${fast.spokenReply}"
                OrbStateBus.setSituation(fast.mood, detail = "Guest Media")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = politeReply))
                voiceOut.enqueueSentence(politeReply)
                return
            }
        }
        if (lower.containsAny("video edit", "video editing", "reel edit", "editing me help", "edit karne me madad")) {
            OrbStateBus.setSituation(SituationMood.YOUTUBE, detail = "Guest Editing Tips")
            voiceOut.enqueueSentence("जी, मैं आपको video editing tips बताता हूँ।")
            val coachPrompt = """
                You are SAIM speaking to an approved GUEST politely using 'आप' / 'जी' (NEVER say 'Boss', 'भाई', 'यार').
                Output ONLY clean spoken Hinglish/English advice (NO markdown, NO brackets, NO arrows, NO emojis) for: "$text"
            """.trimIndent()
            val reply = AiRouter.cleanAiReplyText(aiRouter.generateCodeOrAnalysis(coachPrompt))
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = reply))
            voiceOut.enqueueSentence(reply.take(320))
            return
        }

        // General isolated Guest AI Chat (zero personal memory, zero screen/owner data)
        OrbStateBus.setRunState(JarvisRunState.THINKING, "Guest reply...")
        try {
            val prefetched = buildPrefetchIfNeeded(lower)
            val guestCtx = buildString {
                appendLine("Time: ${java.text.SimpleDateFormat("h:mm a, EEEE", java.util.Locale.getDefault()).format(java.util.Date())}")
                appendLine("Speaker role: Approved Guest (NOT Boss — address respectfully with जी / आप, never call Boss/भाई/यार)")
                if (prefetched.isNotBlank()) appendLine("Prefetched data: $prefetched")
            }
            val rawReply = aiRouter.streamChatHinglish(
                dynamicContext = guestCtx,
                historyText = "",
                userMessage = text,
                isGuestSpeaker = true,
                onSentenceReady = { sentence ->
                    val clean = AiRouter.cleanAiReplyText(sentence)
                    if (clean.isNotBlank()) voiceOut.enqueueSentence(clean)
                }
            )
            val sayText = AiRouter.cleanAiReplyText(rawReply).ifBlank { rawReply.trim() }
            OrbStateBus.setSituation(OrbStateBus.resolveSituationMood(sayText), detail = sayText.take(40))
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = sayText))
        } catch (e: Exception) {
            OrbStateBus.setRunState(JarvisRunState.ERROR, e.message ?: "AI error")
            val errMsg = "माफ़ कीजिए जी, अभी उत्तर लाने में समस्या आ रही है।"
            dao.insertChatMessage(ChatMessageEntity(role = "warning", text = errMsg))
        }
    }

    fun resolveGuestApproval(approved: Boolean, enteredPin: String = "") {
        val pending = _pendingGuestApproval.value ?: return
        if (approved && pending.requiresPin && enteredPin != configStore.getSecrets().safetyPin) {
            return
        }
        _pendingGuestApproval.value = null
        viewModelScope.launch {
            if (!approved) {
                val msg = "Guest permission deny कर दी गई है।"
                OrbStateBus.setSituation(SituationMood.STEALTH, detail = "Guest Denied")
                dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
                voiceOut.enqueueSentence(msg)
                return@launch
            }
            configStore.updateConfig { it.copy(guestPermissionGranted = true) }
            OrbStateBus.setActiveSpeaker(SpeakerIdentity.GUEST, pending.similarityPct / 100f)
            val msg = "Boss ने permission दे दी है। अब मैं आपकी safe मदद कर सकता हूँ।"
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
            executeGuestRestrictedCommand(pending.commandText)
        }
    }

    fun revokeGuestPermission() {
        _pendingGuestApproval.value = null
        viewModelScope.launch {
            configStore.updateConfig { it.copy(guestPermissionGranted = false) }
            OrbStateBus.setActiveSpeaker(SpeakerIdentity.OWNER, 1f)
            OrbStateBus.setSituation(SituationMood.STEALTH, detail = "Guest Permission Revoked")
            val msg = "Guest permission बंद कर दी गई है। अब बिना आपकी इजाज़त किसी और की बात नहीं मानूँगा।"
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun grantGuestPermissionManual() {
        viewModelScope.launch {
            configStore.updateConfig { it.copy(guestPermissionGranted = true) }
            OrbStateBus.setSituation(SituationMood.HAPPY, detail = "Guest Allowed (Limited)")
            val msg = "ठीक है Boss, अब guest permission चालू है — पर उनके लिए आपका personal data और phone control lock रहेगा।"
            dao.insertChatMessage(ChatMessageEntity(role = "assistant", text = msg))
            voiceOut.enqueueSentence(msg)
        }
    }

    fun setSpeakerGuardEnabled(enabled: Boolean) {
        viewModelScope.launch {
            configStore.updateConfig { it.copy(speakerGuardEnabled = enabled) }
            if (!enabled) {
                OrbStateBus.setActiveSpeaker(SpeakerIdentity.OWNER, 1f)
            }
        }
    }

    fun setOwnerVoiceThreshold(threshold: Float) {
        viewModelScope.launch {
            configStore.updateConfig { it.copy(ownerVoiceThreshold = threshold.coerceIn(0.60f, 0.92f)) }
        }
    }

    fun enrollOwnerVoice3Samples() {
        if (_isEnrollingVoice.value) return
        if (!hasMicPermission()) {
            _voiceEnrollStatus.value = "Microphone permission allow karo pehle!"
            return
        }
        viewModelScope.launch {
            _isEnrollingVoice.value = true
            _lastVoiceTestResult.value = null
            voiceOut.stopSpeaking()
            voiceIn.suspendMicForEnrollment()
            try {
                val prompts = listOf(
                    "Sample 1/3: Bolo 'Saim, main tumhara Boss hoon'",
                    "Sample 2/3: Bolo 'Saim, aaj ka mausam kaisa hai?'",
                    "Sample 3/3: Bolo 'Saim, mera phone unlock karo'"
                )
                val embeddings = mutableListOf<FloatArray>()
                for ((idx, prompt) in prompts.withIndex()) {
                    _voiceEnrollStatus.value = prompt
                    val pcm = voicePrintManager.recordVoiceSample(durationMs = 2400L) { level ->
                        _voiceEnrollLevel.value = level
                    }
                    val extracted = VoicePrintEngine.extractEmbedding(pcm)
                    if (extracted != null) {
                        embeddings.add(extracted.embedding)
                        _voiceEnrollStatus.value = "Sample ${idx + 1}/3 captured (${extracted.voicedFrames} frames)"
                    } else {
                        _voiceEnrollStatus.value = "Sample ${idx + 1}/3 thoda tez aur saaf bolo..."
                    }
                    delay(500L)
                }

                val averaged = if (embeddings.size >= 2) VoicePrintEngine.averageEmbeddings(embeddings) else null
                if (averaged != null) {
                    val json = VoicePrintEngine.encodeEmbedding(averaged)
                    updateSecrets { it.copy(ownerVoiceprintJson = json) }
                    configStore.updateConfig {
                        it.copy(
                            ownerVoiceEnrolled = true,
                            speakerGuardEnabled = false
                        )
                    }
                    OrbStateBus.setActiveSpeaker(SpeakerIdentity.OWNER, 1f)
                    _voiceEnrollStatus.value = "Boss voiceprint saved (${embeddings.size}/3 samples)! Voice Lock toggle se ON kar sakte ho."
                } else {
                    _voiceEnrollStatus.value = "Voice clara nahi mili — shant jagah par paas se dubara try karo."
                }
            } finally {
                _voiceEnrollLevel.value = 0f
                _isEnrollingVoice.value = false
                voiceIn.resumeMicAfterEnrollment()
            }
        }
    }

    fun testSpeakerVoiceLive() {
        if (_isEnrollingVoice.value) return
        if (!hasMicPermission()) {
            _lastVoiceTestResult.value = "Microphone permission chahiye."
            return
        }
        val vpJson = secrets.value.ownerVoiceprintJson
        if (vpJson.isBlank()) {
            _lastVoiceTestResult.value = "Pehle Boss voice enroll karo (3 samples)."
            return
        }
        viewModelScope.launch {
            _isEnrollingVoice.value = true
            _voiceEnrollStatus.value = "Bol kar check karo (2.4 sec)..."
            voiceOut.stopSpeaking()
            voiceIn.suspendMicForEnrollment()
            try {
                val pcm = voicePrintManager.recordVoiceSample(durationMs = 2400L) { level ->
                    _voiceEnrollLevel.value = level
                }
                val threshold = config.value.ownerVoiceThreshold
                val res = voicePrintManager.verifyPcm(pcm, vpJson, threshold)
                OrbStateBus.setActiveSpeaker(res.identity, res.similarity)
                val pct = (res.similarity * 100f).toInt().coerceIn(0, 100)
                val needPct = (threshold * 100f).toInt()
                _lastVoiceTestResult.value = if (res.identity == SpeakerIdentity.OWNER) {
                    "BOSS MATCH ($pct% >= $needPct%, ${res.voicedFrames} frames)"
                } else {
                    "GUEST / STRANGER ($pct% < $needPct%, ${res.voicedFrames} frames)"
                }
                _voiceEnrollStatus.value = null
            } finally {
                _voiceEnrollLevel.value = 0f
                _isEnrollingVoice.value = false
                voiceIn.resumeMicAfterEnrollment()
            }
        }
    }

    fun clearOwnerVoiceprint() {
        viewModelScope.launch {
            updateSecrets { it.copy(ownerVoiceprintJson = "") }
            configStore.updateConfig {
                it.copy(
                    ownerVoiceEnrolled = false,
                    guestPermissionGranted = false
                )
            }
            OrbStateBus.setActiveSpeaker(SpeakerIdentity.OWNER, 1f)
            _voiceEnrollStatus.value = "Voiceprint deleted."
            _lastVoiceTestResult.value = null
        }
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("jarvis_code", text))
        } catch (_: Exception) {
        }
    }

    private fun String.containsAny(vararg keys: String): Boolean = keys.any { this.contains(it) }

    override fun onCleared() {
        runCatching { ctx.unregisterReceiver(packageMonitorReceiver) }
        super.onCleared()
    }
}
