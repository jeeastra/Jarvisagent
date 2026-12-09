package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.configureAppCheck
import com.example.automation.AppControlRegistry
import com.example.data.JarvisConfigStore
import com.example.service.JarvisService
import com.example.ui.AppControlSheetScreen
import com.example.ui.ChatScreen
import com.example.ui.CreatorAndToolsScreen
import com.example.ui.HomeScreen
import com.example.ui.JarvisViewModel
import com.example.ui.SettingsScreen
import com.example.ui.TrainAndMonitorScreen
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisDanger
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import com.example.ui.theme.JarvisTheme

class MainActivity : ComponentActivity() {

    private val viewModel: JarvisViewModel by viewModels {
        object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                return JarvisViewModel(application) as T
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or ViewModel work
        configureAppCheck(this, intent)

        // Global crash capture so next launch displays any crash trace
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                JarvisConfigStore(applicationContext).saveCrashLog(throwable.stackTraceToString().take(800))
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }

        enableEdgeToEdge()
        setContent {
            val config by viewModel.config.collectAsStateWithLifecycle()
            JarvisTheme(accentHueShift = config.orbHueDegrees) {
                JarvisRootShell(viewModel = viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisRootShell(viewModel: JarvisViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val config by viewModel.config.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.ensureWakeWordAutoStartedIfPermitted()
    }
    var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micOk = results[android.Manifest.permission.RECORD_AUDIO] == true || viewModel.hasMicPermission()
        if (micOk) {
            pendingMicAction?.invoke()
        } else {
            viewModel.onMicPermissionDenied()
        }
        pendingMicAction = null
    }
    fun ensureMicThen(action: () -> Unit) {
        if (viewModel.hasMicPermission()) {
            action()
        } else {
            pendingMicAction = action
            val perms = buildList {
                add(android.Manifest.permission.RECORD_AUDIO)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    add(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }.toTypedArray()
            micPermLauncher.launch(perms)
        }
    }

    val cameraPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onCameraPermissionResult(granted)
    }
    val pendingCameraPrompt by viewModel.pendingCameraPermissionPrompt.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(pendingCameraPrompt) {
        if (pendingCameraPrompt) {
            viewModel.consumeCameraPermissionPrompt()
            cameraPermLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.loadInstalledApps()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showSettings by rememberSaveable { mutableStateOf(false) }

    val pendingConfirm by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val pendingGuestApproval by viewModel.pendingGuestApproval.collectAsStateWithLifecycle()
    val sosCountdown by viewModel.sosCountdown.collectAsStateWithLifecycle()
    val crashBanner by viewModel.crashLogBanner.collectAsStateWithLifecycle()
    val showAppControlSheet by viewModel.showAppControlSheet.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val highlightedControlCategory by viewModel.highlightedControlCategory.collectAsStateWithLifecycle()
    val appControlPromptMessage by viewModel.appControlPromptMessage.collectAsStateWithLifecycle()

    if (showAppControlSheet) {
        AppControlSheetScreen(
            installedApps = installedApps,
            config = config,
            highlightedCategory = highlightedControlCategory,
            promptMessage = appControlPromptMessage,
            onTogglePackage = { pkg, cat -> viewModel.toggleAppControlPackage(pkg, cat) },
            onToggleCategory = { cat, en -> viewModel.toggleAppControlCategory(cat, en) },
            onSelectAll = { viewModel.selectAllControlApps() },
            onClearAll = { viewModel.clearAllControlApps() },
            onRefreshApps = { viewModel.loadInstalledApps() },
            onClose = { viewModel.dismissAppControlSheet() },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        )
        return
    }

    if (showSettings) {
        val secrets by viewModel.secrets.collectAsStateWithLifecycle()
        val overlay by viewModel.overlaySettings.collectAsStateWithLifecycle()
        val memoryFacts by viewModel.memoryFacts.collectAsStateWithLifecycle()
        val activityLogs by viewModel.activityLogs.collectAsStateWithLifecycle()
        val voiceTestResult by viewModel.voiceTestResult.collectAsStateWithLifecycle()
        val modelReport by viewModel.modelReport.collectAsStateWithLifecycle()

        SettingsScreen(
            viewModel = viewModel,
            config = config,
            secrets = secrets,
            overlay = overlay,
            memoryFacts = memoryFacts,
            activityLogs = activityLogs,
            voiceTestResult = voiceTestResult,
            modelReport = modelReport,
            onClose = { showSettings = false },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        )
        return
    }

    val navItems = listOf(
        Triple("Home", Icons.Default.Home, 0),
        Triple("Chat", Icons.AutoMirrored.Filled.Chat, 1),
        Triple("Train", Icons.Default.RemoveRedEye, 2),
        Triple("Creator", Icons.Default.Build, 3)
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(JarvisBackground)) {
        val isWide = maxWidth >= 640.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = JarvisBackground,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text(
                                    text = config.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "System for Automated Interface Management",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = JarvisTextMuted
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showSettings = true },
                            modifier = Modifier.size(48.dp).testTag("open_settings_button")
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = MaterialTheme.colorScheme.primary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = JarvisBackground)
                )
            },
            bottomBar = {
                if (!isWide) {
                    NavigationBar(
                        containerColor = JarvisSurface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        navItems.forEach { (label, icon, idx) ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    unselectedIconColor = JarvisTextMuted,
                                    unselectedTextColor = JarvisTextMuted,
                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                ),
                                modifier = Modifier.testTag("nav_tab_$label")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isWide) {
                    NavigationRail(
                        containerColor = JarvisSurface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        navItems.forEach { (label, icon, idx) ->
                            NavigationRailItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    // Crash log notice from previous session if any
                    if (!crashBanner.isNullOrBlank()) {
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                            border = BorderStroke(1.dp, JarvisDanger),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Previous crash logged: ${crashBanner!!.take(110)}", style = MaterialTheme.typography.bodySmall, color = JarvisDanger, modifier = Modifier.weight(1f))
                                TextButton(onClick = { viewModel.dismissCrashBanner() }) { Text("DISMISS") }
                            }
                        }
                    }

                    // SOS 6s Cancel Banner
                    if (sosCountdown != null) {
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = JarvisDanger.copy(alpha = 0.2f)),
                            border = BorderStroke(1.dp, JarvisDanger),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("SOS sending in ${sosCountdown}s", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary, modifier = Modifier.weight(1f))
                                Button(
                                    onClick = { viewModel.cancelSos() },
                                    colors = ButtonDefaults.buttonColors(containerColor = JarvisDanger)
                                ) {
                                    Text("CANCEL SOS")
                                }
                            }
                        }
                    }

                    when (selectedTab) {
                        0 -> {
                            val orbState by viewModel.orbState.collectAsStateWithLifecycle()
                            val overlay by viewModel.overlaySettings.collectAsStateWithLifecycle()
                            val liveScreen by viewModel.liveScreen.collectAsStateWithLifecycle()
                            val messages by viewModel.chatMessages.collectAsStateWithLifecycle()
                            val isListeningActive by viewModel.isListeningActive.collectAsStateWithLifecycle()
                            val isTraining by viewModel.isTraining.collectAsStateWithLifecycle()
                            val voskProgress by viewModel.voskProgress.collectAsStateWithLifecycle()
                            HomeScreen(
                                orbState = orbState,
                                config = config,
                                liveScreen = liveScreen,
                                messages = messages,
                                isRunning = isListeningActive,
                                isTraining = isTraining,
                                voskProgress = voskProgress,
                                onOrbTap = {
                                    if (viewModel.isSpeaking.value) viewModel.onOrbTapped()
                                    else ensureMicThen { viewModel.onOrbTapped() }
                                },
                                onToggleStartStop = {
                                    if (isListeningActive) {
                                        viewModel.toggleAssistantService()
                                    } else {
                                        ensureMicThen { viewModel.toggleAssistantService() }
                                    }
                                },
                                onToggleOverlay = {
                                    if (!overlay.enabled && !android.provider.Settings.canDrawOverlays(context)) {
                                        showSettings = true
                                    } else {
                                        viewModel.updateOverlay { it.copy(enabled = !it.enabled) }
                                    }
                                },
                                onStartTraining = { viewModel.startWatchAndLearnTraining("") },
                                onStopTraining = { viewModel.stopAndSaveTraining("", "") },
                                onRevokeGuest = { viewModel.revokeGuestPermission() },
                                onToggleGestureMode = {
                                    val nextEnable = !(config.gestureModeEnabled || com.example.gesture.GestureService.isRunning)
                                    viewModel.toggleGestureMode(nextEnable)
                                }
                            )
                        }
                        1 -> {
                            val messages by viewModel.chatMessages.collectAsStateWithLifecycle()
                            ChatScreen(
                                messages = messages,
                                onSendText = { viewModel.handleUserInput(it) },
                                onMicWake = { ensureMicThen { viewModel.onOrbTapped() } }
                            )
                        }
                        2 -> {
                            val isTraining by viewModel.isTraining.collectAsStateWithLifecycle()
                            val recordedSteps by viewModel.recordedTrainingSteps.collectAsStateWithLifecycle()
                            val trainedTasks by viewModel.trainedTasks.collectAsStateWithLifecycle()
                            val liveScreen by viewModel.liveScreen.collectAsStateWithLifecycle()
                            val phoneHealth by viewModel.phoneHealth.collectAsStateWithLifecycle()
                            val triggers by viewModel.triggers.collectAsStateWithLifecycle()
                            val allowedCount = remember(installedApps, config) {
                                installedApps.count {
                                    AppControlRegistry.isPackageAllowed(it.packageName, it.category, config, context.packageName)
                                }
                            }
                            TrainAndMonitorScreen(
                                isTraining = isTraining,
                                recordedSteps = recordedSteps,
                                trainedTasks = trainedTasks,
                                liveScreen = liveScreen,
                                phoneHealth = phoneHealth,
                                triggers = triggers,
                                onStartTraining = { viewModel.startWatchAndLearnTraining(it) },
                                onSaveTraining = { name, trig -> viewModel.stopAndSaveTraining(name, trig) },
                                onCancelTraining = { com.example.automation.TaskTrainingManager.cancelTraining() },
                                onReplayTask = { viewModel.replayTrainedTask(it) },
                                onDeleteTask = { viewModel.deleteTrainedTask(it) },
                                onAddTrigger = { ev, match, say -> viewModel.addTriggerRule(ev, match, say) },
                                onToggleTrigger = { id, en -> viewModel.toggleTriggerRule(id, en) },
                                allowedControlAppsCount = allowedCount,
                                totalInstalledAppsCount = installedApps.size,
                                onOpenAppControl = { viewModel.openAppControlSheet() }
                            )
                        }
                        else -> {
                            val youtubeReport by viewModel.youtubeReport.collectAsStateWithLifecycle()
                            val lastCode by viewModel.lastGeneratedCode.collectAsStateWithLifecycle()
                            val creatorOutput by viewModel.creatorOutput.collectAsStateWithLifecycle()
                            CreatorAndToolsScreen(
                                viewModel = viewModel,
                                config = config,
                                youtubeReport = youtubeReport,
                                creatorOutput = creatorOutput,
                                lastCode = lastCode
                            )
                        }
                    }
                }
            }
        }
    }

    // Risky Action Confirmation + Optional PIN Dialog
    pendingConfirm?.let { pending ->
        var pinInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { viewModel.resolveConfirmation(false) },
            containerColor = JarvisSurface,
            title = { Text("Confirm Risky Action", color = MaterialTheme.colorScheme.primary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pending.message, color = JarvisTextPrimary)
                    if (pending.requiresPin) {
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { pinInput = it },
                            label = { Text("Enter Safety PIN") },
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.resolveConfirmation(true, pinInput) }) {
                    Text("CONFIRM")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.resolveConfirmation(false) }) {
                    Text("CANCEL", color = JarvisDanger)
                }
            }
        )
    }

    // Unknown Speaker / Guest Permission Dialog for Boss
    pendingGuestApproval?.let { guestReq ->
        var pinInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { viewModel.resolveGuestApproval(false) },
            containerColor = JarvisSurface,
            title = { Text("Boss Permission Required", color = MaterialTheme.colorScheme.primary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Voice match: ${guestReq.similarityPct}% (Unknown / Guest Speaker)",
                        style = MaterialTheme.typography.labelMedium,
                        color = JarvisDanger
                    )
                    Text(
                        text = "Unrecognized voice ne kaha: \"${guestReq.commandText}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = JarvisTextPrimary
                    )
                    Text(
                        text = "Allow karne par SAIM inki safe baatein maanega, par aapka personal data aur phone control lock rahega.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    if (guestReq.requiresPin) {
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { pinInput = it },
                            label = { Text("Enter Safety PIN") },
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.resolveGuestApproval(true, pinInput) },
                    modifier = Modifier.testTag("allow_guest_button")
                ) {
                    Text("ALLOW GUEST")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.resolveGuestApproval(false) },
                    modifier = Modifier.testTag("deny_guest_button")
                ) {
                    Text("DENY", color = JarvisDanger)
                }
            }
        )
    }
}
