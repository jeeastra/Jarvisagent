package com.example.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.accessibility.JarvisAccess
import com.example.ai.ModelDiscoveryReport
import com.example.automation.AppControlRegistry
import com.example.data.ActivityLogEntity
import com.example.data.JarvisConfigStore
import com.example.data.JarvisRuntimeConfig
import com.example.data.JarvisSecrets
import com.example.data.MemoryFactEntity
import com.example.gesture.GestureService
import com.example.orb.OverlaySettings
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisDanger
import com.example.ui.theme.JarvisSuccess
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import com.example.ui.theme.JarvisWarning
import com.example.voice.VoiceTestResult
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    viewModel: JarvisViewModel,
    config: JarvisRuntimeConfig,
    secrets: JarvisSecrets,
    overlay: OverlaySettings,
    memoryFacts: List<MemoryFactEntity>,
    activityLogs: List<ActivityLogEntity>,
    voiceTestResult: VoiceTestResult?,
    modelReport: ModelDiscoveryReport?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onClose() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var wakeWord by remember(config.wakeWord) { mutableStateOf(config.wakeWord) }
    var stopWord by remember(config.stopWord) { mutableStateOf(config.stopWord) }
    var userName by remember(config.userName) { mutableStateOf(config.userName) }
    var voiceId by remember(config.elevenLabsVoiceId) { mutableStateOf(config.elevenLabsVoiceId) }
    var elevenKey by remember(secrets.elevenLabsApiKey) { mutableStateOf(secrets.elevenLabsApiKey) }
    var geminiKey by remember(secrets.geminiApiKey) { mutableStateOf(secrets.geminiApiKey) }
    var groqKey by remember(secrets.groqApiKey) { mutableStateOf(secrets.groqApiKey) }
    var openRouterKey by remember(secrets.openRouterApiKey) { mutableStateOf(secrets.openRouterApiKey) }
    var ytClientId by remember(secrets.youtubeClientId) { mutableStateOf(secrets.youtubeClientId) }
    var ytClientSecret by remember(secrets.youtubeClientSecret) { mutableStateOf(secrets.youtubeClientSecret) }
    var ytApiKey by remember(secrets.youtubeApiKey) { mutableStateOf(secrets.youtubeApiKey) }
    var metaToken by remember(secrets.metaAccessToken) { mutableStateOf(secrets.metaAccessToken) }
    var metaAccountId by remember(secrets.metaAccountId) { mutableStateOf(secrets.metaAccountId) }
    var safetyPin by remember(secrets.safetyPin) { mutableStateOf(secrets.safetyPin) }
    var sosContacts by remember(config.sosTrustedContacts) { mutableStateOf(config.sosTrustedContacts) }
    var keepInvalidVoice by remember(config.keepInvalidVoiceId) { mutableStateOf(config.keepInvalidVoiceId) }
    var memKey by remember { mutableStateOf("") }
    var memVal by remember { mutableStateOf("") }

    val lifecycleOwner = LocalLifecycleOwner.current
    var permRefreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permRefreshTick++
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(JarvisBackground)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp).testTag("settings_back_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Settings", tint = MaterialTheme.colorScheme.primary)
            }
            Text(
                text = "SETTINGS & DIAGNOSTICS",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { viewModel.undoUiChange() }) {
                Text("UNDO UI", style = MaterialTheme.typography.labelSmall)
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Floating Untouchable Rounded-Square Overlay Adjuster
            item {
                SettingsCard("FLOATING EYES SQUARE OVERLAY (ALL APPS)") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Enable Floating Square", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                            Text("Shows over every app as a rounded-corner square matching Home", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        Switch(
                            checked = overlay.enabled,
                            onCheckedChange = { enable ->
                                if (enable && !Settings.canDrawOverlays(context)) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }.onFailure { viewModel.reportDiagnosticError("Overlay settings error: ${it.localizedMessage}") }
                                } else {
                                    viewModel.updateOverlay { it.copy(enabled = enable) }
                                }
                            },
                            modifier = Modifier.testTag("overlay_enable_switch")
                        )
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Untouchable Pass-Through", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                            Text("Taps pass straight through so phone operation never blocks", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        Switch(
                            checked = overlay.untouchable,
                            onCheckedChange = { v -> viewModel.updateOverlay { it.copy(untouchable = v) } }
                        )
                    }

                    Text("Position Preset:", style = MaterialTheme.typography.labelSmall, color = JarvisTextMuted)
                    val presets = listOf("TOP_LEFT", "TOP_CENTER", "TOP_RIGHT", "CENTER_RIGHT", "BOTTOM_LEFT", "BOTTOM_RIGHT", "CUSTOM")
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        presets.forEach { preset ->
                            FilterChip(
                                selected = overlay.positionPreset == preset,
                                onClick = { viewModel.updateOverlay { it.copy(positionPreset = preset) } },
                                label = { Text(preset.replace("_", " "), style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    if (overlay.positionPreset == "CUSTOM") {
                        Text("Horizontal X: ${(overlay.offsetXFraction * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        Slider(value = overlay.offsetXFraction, onValueChange = { x -> viewModel.updateOverlay { it.copy(offsetXFraction = x) } }, valueRange = 0f..1f)
                        Text("Vertical Y: ${(overlay.offsetYFraction * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        Slider(value = overlay.offsetYFraction, onValueChange = { y -> viewModel.updateOverlay { it.copy(offsetYFraction = y) } }, valueRange = 0f..1f)
                    }

                    Text("Square Size: ${overlay.sizeDp.toInt()} dp", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = overlay.sizeDp, onValueChange = { s -> viewModel.updateOverlay { it.copy(sizeDp = s) } }, valueRange = 56f..200f)

                    Text("Opacity: ${(overlay.opacity * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = overlay.opacity, onValueChange = { o -> viewModel.updateOverlay { it.copy(opacity = o) } }, valueRange = 0.2f..1.0f)
                }
            }

            // 1b. App Control Checkboxes & Touchless Hand Gesture Control
            item {
                val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
                val orbState by viewModel.orbState.collectAsStateWithLifecycle()
                val allowedCount = remember(installedApps, config) {
                    installedApps.count {
                        AppControlRegistry.isPackageAllowed(it.packageName, it.category, config, context.packageName)
                    }
                }
                val gesturePdfStatus by viewModel.gestureTutorialStatus.collectAsStateWithLifecycle()
                val activeWakePreset = com.example.gesture.GestureWakePreset.fromKey(config.gestureWakeWord)
                SettingsCard("PHONE CONTROL & HAND GESTURES") {
                    OutlinedButton(
                        onClick = { viewModel.openAppControlSheet() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("settings_open_app_control_button")
                    ) {
                        Text(
                            text = "APP & CATEGORY CHECKBOXES ($allowedCount/${installedApps.size})",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Touchless Silent Gesture Control",
                                style = MaterialTheme.typography.bodyMedium,
                                color = JarvisTextPrimary
                            )
                            Text(
                                text = when {
                                    orbState.gestureModeActive && orbState.handDetected && orbState.gestureWakeUnlocked ->
                                        "Hand tracked (UNLOCKED) • Full silent phone control active"
                                    orbState.gestureModeActive && orbState.handDetected ->
                                        "Hand tracked (LOCKED) • Perform ${activeWakePreset.label} to unlock"
                                    else ->
                                        "Zero-voice control: Cursor Pinch Tap, Middle-Pinch Long Press, Swipes, 2/3/4 Fingers, Thumbs"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    orbState.handDetected && orbState.gestureWakeUnlocked -> JarvisSuccess
                                    orbState.handDetected -> JarvisWarning
                                    else -> JarvisTextMuted
                                }
                            )
                        }
                        Switch(
                            checked = config.gestureModeEnabled || GestureService.isRunning,
                            onCheckedChange = { enable -> viewModel.toggleGestureMode(enable) },
                            modifier = Modifier.testTag("gesture_mode_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Live Air Cursor Pointer", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                            Text("Show floating reticle at your finger position over any app", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        Switch(
                            checked = config.gestureCursorEnabled,
                            onCheckedChange = { viewModel.setGestureCursorEnabled(it) },
                            modifier = Modifier.testTag("gesture_cursor_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Gesture Wake Word Guard", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                            Text("Require wake pose before gestures act (Closed Fist locks & goes Home)", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        Switch(
                            checked = config.gestureWakeRequired,
                            onCheckedChange = { viewModel.setGestureWakeRequired(it) },
                            modifier = Modifier.testTag("gesture_wake_required_switch")
                        )
                    }

                    if (config.gestureWakeRequired) {
                        Text(
                            text = "Gesture Wake Word: ${activeWakePreset.shortGuide}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            com.example.gesture.GestureWakePreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = preset == activeWakePreset,
                                    onClick = { viewModel.setGestureWakeWord(preset.key) },
                                    modifier = Modifier.testTag("wake_preset_${preset.key.lowercase()}"),
                                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }

                    Text(
                        text = "Silent Cheat-Sheet: Pinch=Tap • Middle-Pinch=Long Press • Swipe L/R=Back/Recents • Swipe U/D=Scroll • Peace=Notifs • 3-Fingers=Quick Settings • 4-Fingers=Screenshot • ThumbsUp/Shaka=Vol +/- • Fist=Home",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = JarvisTextMuted
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.openGestureTutorialPdf(shareOnly = false) },
                            modifier = Modifier
                                .weight(1.4f)
                                .height(48.dp)
                                .testTag("open_gesture_pdf_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PictureAsPdf,
                                contentDescription = "Open Gesture Tutorial PDF",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("GESTURE TUTORIAL PDF", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { viewModel.openGestureTutorialPdf(shareOnly = true) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("share_gesture_pdf_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share Gesture Tutorial PDF",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("SHARE PDF", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }

                    gesturePdfStatus?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = if (status.contains("error", ignoreCase = true)) JarvisDanger else JarvisSuccess
                        )
                    }
                }
            }

            // 2. Voice & ElevenLabs (Exactly ONE Voice ID field + Paste + Real Synth Test)
            item {
                SettingsCard("VOICE & ELEVENLABS") {
                    OutlinedTextField(value = userName, onValueChange = { userName = it }, label = { Text("Your Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = wakeWord, onValueChange = { wakeWord = it }, label = { Text("Wake Word (Latin for offline Vosk)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = stopWord, onValueChange = { stopWord = it }, label = { Text("Stop Word (Sunna band karke sleep mode)") }, modifier = Modifier.fillMaxWidth().testTag("stop_word_input"), singleLine = true)
                    EditableSecretField(
                        value = elevenKey,
                        onValueChange = { elevenKey = it },
                        label = "ElevenLabs API Key",
                        inputTestTag = "elevenlabs_api_key_input",
                        clearTestTag = "clear_elevenlabs_key_button",
                        restoreTestTag = "restore_elevenlabs_key_button",
                        onClear = {
                            elevenKey = ""
                            viewModel.updateSecrets { it.copy(elevenLabsApiKey = "") }
                        },
                        canRestoreBundled = viewModel.configStore.hasBundledSecret(JarvisConfigStore.BundledSecretField.ELEVENLABS) &&
                            !viewModel.configStore.isUsingBundledDefault(JarvisConfigStore.BundledSecretField.ELEVENLABS),
                        onRestoreBundled = {
                            viewModel.restoreBundledSecret(JarvisConfigStore.BundledSecretField.ELEVENLABS)
                        }
                    )

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = voiceId,
                            onValueChange = { voiceId = it },
                            label = { Text("ElevenLabs Voice ID") },
                            modifier = Modifier.weight(1f).testTag("elevenlabs_voice_id_input"),
                            singleLine = true
                        )
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val pasted = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                                if (pasted.isNotBlank()) voiceId = pasted
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Paste Voice ID", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                viewModel.updateSecrets { it.copy(elevenLabsApiKey = elevenKey.trim()) }
                                viewModel.testElevenLabsVoice(voiceId, elevenKey)
                            },
                            modifier = Modifier.weight(1f).testTag("test_voice_button")
                        ) {
                            Text("SAVE & TEST VOICE")
                        }
                        OutlinedButton(
                            onClick = {
                                val trimmedVoice = voiceId.trim()
                                val cleanWake = wakeWord.lowercase().trim().ifBlank { "saim" }
                                val cleanStop = stopWord.lowercase().trim().ifBlank { "stop" }
                                viewModel.voiceOut.setActiveVoiceIdImmediate(trimmedVoice)
                                viewModel.updateSecrets { it.copy(elevenLabsApiKey = elevenKey.trim()) }
                                scope.launch {
                                    viewModel.configStore.updateConfig {
                                        it.copy(
                                            userName = userName.trim().ifBlank { "Boss" },
                                            wakeWord = cleanWake,
                                            stopWord = cleanStop,
                                            elevenLabsVoiceId = trimmedVoice
                                        )
                                    }
                                    viewModel.voiceIn.setWakeWord(cleanWake)
                                    viewModel.voiceIn.setStopWord(cleanStop)
                                }
                            }
                        ) {
                            Text("SAVE")
                        }
                    }

                    val loadedVoices by viewModel.elevenVoices.collectAsStateWithLifecycle()
                    OutlinedButton(
                        onClick = {
                            viewModel.updateSecrets { it.copy(elevenLabsApiKey = elevenKey.trim()) }
                            viewModel.loadElevenLabsVoices(elevenKey)
                        },
                        modifier = Modifier.fillMaxWidth().testTag("load_eleven_voices_button")
                    ) {
                        Text("LOAD MY VOICES FROM ELEVENLABS")
                    }
                    if (loadedVoices.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            loadedVoices.forEach { (id, label) ->
                                FilterChip(
                                    selected = voiceId.trim() == id,
                                    onClick = {
                                        voiceId = id
                                        viewModel.updateSecrets { it.copy(elevenLabsApiKey = elevenKey.trim()) }
                                        viewModel.testElevenLabsVoice(id, elevenKey)
                                    },
                                    label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Keep Voice ID even if test fails", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        Switch(
                            checked = keepInvalidVoice,
                            onCheckedChange = { v ->
                                keepInvalidVoice = v
                                scope.launch { viewModel.configStore.updateConfig { it.copy(keepInvalidVoiceId = v) } }
                            }
                        )
                    }

                    val statusText = voiceTestResult?.messageHinglish ?: config.elevenLabsVoiceStatus
                    val statusOk = voiceTestResult?.ok ?: config.elevenLabsVoiceOk
                    Text(
                        text = "Voice Status: $statusText",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusOk) JarvisSuccess else JarvisWarning
                    )

                    val wakeModelReady by viewModel.voskModelReady.collectAsStateWithLifecycle()
                    val wakeProgress by viewModel.voskProgress.collectAsStateWithLifecycle()
                    val wakeError by viewModel.voskDownloadError.collectAsStateWithLifecycle()
                    val wakeModelText = when {
                        wakeProgress != null -> "Wake Model: $wakeProgress"
                        wakeModelReady -> "Wake Model: Ready (Offline Vosk)"
                        !wakeError.isNullOrBlank() -> "Wake Model Error: $wakeError"
                        else -> "Wake Model: Download required"
                    }
                    Text(
                        text = wakeModelText,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            wakeModelReady -> JarvisSuccess
                            !wakeError.isNullOrBlank() -> JarvisDanger
                            else -> JarvisWarning
                        }
                    )
                    if (!wakeModelReady && wakeProgress == null) {
                        OutlinedButton(
                            onClick = { viewModel.downloadWakeModelNow() },
                            modifier = Modifier.fillMaxWidth().testTag("download_wake_model_button")
                        ) {
                            Text(if (wakeError.isNullOrBlank()) "DOWNLOAD WAKE MODEL" else "RETRY WAKE MODEL DOWNLOAD")
                        }
                    }
                }
            }

            // 2b. On-Device Voiceprint & Guest Speaker Guard
            item {
                val enrollStatus by viewModel.voiceEnrollStatus.collectAsStateWithLifecycle()
                val enrollLevel by viewModel.voiceEnrollLevel.collectAsStateWithLifecycle()
                val isEnrolling by viewModel.isEnrollingVoice.collectAsStateWithLifecycle()
                val speakerTestResult by viewModel.lastVoiceTestResult.collectAsStateWithLifecycle()

                SettingsCard("VOICEPRINT & SPEAKER GUARD") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Boss Voice Lock", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                            Text("Sirf Boss ki awaaz par full access — bina permission guest ko block karega", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        Switch(
                            checked = config.speakerGuardEnabled,
                            onCheckedChange = { viewModel.setSpeakerGuardEnabled(it) },
                            modifier = Modifier.testTag("speaker_guard_switch")
                        )
                    }

                    Text(
                        text = if (config.ownerVoiceEnrolled) "Voiceprint Status: Boss voice enrolled & active" else "Voiceprint Status: Not enrolled yet (tap below)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (config.ownerVoiceEnrolled) JarvisSuccess else JarvisWarning
                    )

                    if (isEnrolling || enrollStatus != null) {
                        enrollStatus?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        if (isEnrolling) {
                            LinearProgressIndicator(
                                progress = { enrollLevel.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(8.dp)
                            )
                        }
                    }

                    speakerTestResult?.let { resText ->
                        Text(
                            text = resText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (resText.startsWith("BOSS")) JarvisSuccess else JarvisDanger
                        )
                    }

                    Button(
                        onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                viewModel.enrollOwnerVoice3Samples()
                            } else {
                                runtimePermLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                            }
                        },
                        enabled = !isEnrolling,
                        modifier = Modifier.fillMaxWidth().testTag("enroll_voice_button")
                    ) {
                        Text(if (config.ownerVoiceEnrolled) "RE-ENROLL MY VOICE (3 SAMPLES)" else "ENROLL MY VOICE (3 SAMPLES)")
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.testSpeakerVoiceLive() },
                            enabled = !isEnrolling && config.ownerVoiceEnrolled,
                            modifier = Modifier.weight(1f).testTag("test_speaker_button")
                        ) {
                            Text("TEST SPEAKER", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(
                            onClick = { viewModel.clearOwnerVoiceprint() },
                            enabled = !isEnrolling && config.ownerVoiceEnrolled,
                            modifier = Modifier.weight(1f).testTag("clear_voiceprint_button")
                        ) {
                            Text("CLEAR VOICE", style = MaterialTheme.typography.labelSmall, color = JarvisDanger)
                        }
                    }

                    Text(
                        text = "Voice Match Strictness: ${(config.ownerVoiceThreshold * 100).toInt()}% (higher = stricter)",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    Slider(
                        value = config.ownerVoiceThreshold,
                        onValueChange = { viewModel.setOwnerVoiceThreshold(it) },
                        valueRange = 0.65f..0.90f
                    )

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (config.guestPermissionGranted) "Guest Mode: ALLOWED (Safe Mode Only)" else "Guest Mode: LOCKED (Ask Boss First)",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (config.guestPermissionGranted) JarvisWarning else JarvisSuccess
                            )
                            Text("Approved guest ko kabhi Boss ya bhai ki tarah treat nahi karega.", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        if (config.guestPermissionGranted) {
                            Button(
                                onClick = { viewModel.revokeGuestPermission() },
                                colors = ButtonDefaults.buttonColors(containerColor = JarvisDanger),
                                modifier = Modifier.testTag("settings_revoke_guest_button")
                            ) {
                                Text("REVOKE", style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { viewModel.grantGuestPermissionManual() },
                                modifier = Modifier.testTag("settings_allow_guest_button")
                            ) {
                                Text("ALLOW", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            // 3. AI Providers & Auto Model Selection Diagnostics
            item {
                SettingsCard("AI PROVIDERS & MODEL DIAGNOSTICS") {
                    Text(
                        text = "Built-in Firebase AI Logic active hai. Pre-configured keys automatically judi rehti hain; aap neeche se kisi bhi key ko edit ya delete button se hata sakte ho:",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    EditableSecretField(
                        value = geminiKey,
                        onValueChange = { geminiKey = it },
                        label = "Gemini API Key (Google AI Studio)",
                        inputTestTag = "gemini_api_key_input",
                        clearTestTag = "clear_gemini_key_button",
                        restoreTestTag = "restore_gemini_key_button",
                        onClear = {
                            geminiKey = ""
                            viewModel.updateSecrets { it.copy(geminiApiKey = "") }
                        },
                        canRestoreBundled = false,
                        onRestoreBundled = {}
                    )
                    EditableSecretField(
                        value = groqKey,
                        onValueChange = { groqKey = it },
                        label = "Groq API Key (Optional)",
                        inputTestTag = "groq_api_key_input",
                        clearTestTag = "clear_groq_key_button",
                        restoreTestTag = "restore_groq_key_button",
                        onClear = {
                            groqKey = ""
                            viewModel.updateSecrets { it.copy(groqApiKey = "") }
                        },
                        canRestoreBundled = viewModel.configStore.hasBundledSecret(JarvisConfigStore.BundledSecretField.GROQ) &&
                            !viewModel.configStore.isUsingBundledDefault(JarvisConfigStore.BundledSecretField.GROQ),
                        onRestoreBundled = {
                            viewModel.restoreBundledSecret(JarvisConfigStore.BundledSecretField.GROQ)
                        }
                    )
                    EditableSecretField(
                        value = openRouterKey,
                        onValueChange = { openRouterKey = it },
                        label = "OpenRouter API Key (Optional)",
                        inputTestTag = "openrouter_api_key_input",
                        clearTestTag = "clear_openrouter_key_button",
                        restoreTestTag = "restore_openrouter_key_button",
                        onClear = {
                            openRouterKey = ""
                            viewModel.updateSecrets { it.copy(openRouterApiKey = "") }
                        },
                        canRestoreBundled = viewModel.configStore.hasBundledSecret(JarvisConfigStore.BundledSecretField.OPENROUTER) &&
                            !viewModel.configStore.isUsingBundledDefault(JarvisConfigStore.BundledSecretField.OPENROUTER),
                        onRestoreBundled = {
                            viewModel.restoreBundledSecret(JarvisConfigStore.BundledSecretField.OPENROUTER)
                        }
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                viewModel.updateSecrets {
                                    it.copy(
                                        geminiApiKey = geminiKey.trim(),
                                        groqApiKey = groqKey.trim(),
                                        openRouterApiKey = openRouterKey.trim()
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("save_ai_keys_button")
                        ) {
                            Text("SAVE KEYS")
                        }
                        Button(
                            onClick = {
                                viewModel.updateSecrets {
                                    it.copy(
                                        geminiApiKey = geminiKey.trim(),
                                        groqApiKey = groqKey.trim(),
                                        openRouterApiKey = openRouterKey.trim()
                                    )
                                }
                                viewModel.runModelDiscovery()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("HEALTH CHECK")
                        }
                    }
                    Text("chat_fast: ${config.activeChatFastModel}", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    Text("code_strong: ${config.activeCodeStrongModel}", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    Text("vision: ${config.activeVisionModel}", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    Text("agent: ${config.activeAgentModel}", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    if (modelReport != null) {
                        Text(modelReport.details, style = MaterialTheme.typography.bodySmall, color = JarvisSuccess)
                    }
                    if (config.lastError.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = JarvisDanger.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, JarvisDanger.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "ERR> ${config.lastError}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    fontFamily = FontFamily.Monospace,
                                    color = JarvisDanger,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                OutlinedButton(
                                    onClick = { viewModel.clearLastError() },
                                    modifier = Modifier.height(48.dp).testTag("clear_last_error_button")
                                ) {
                                    Text("CLEAR", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }

            // 4. YouTube OAuth & Meta Setup
            item {
                SettingsCard("YOUTUBE & META SETUP") {
                    Text(
                        text = "YouTube Guide: Google Cloud -> Enable YouTube Data API v3 & Analytics API -> OAuth Consent Production -> Desktop App Client -> Redirect http://127.0.0.1:8765",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    OutlinedTextField(value = ytClientId, onValueChange = { ytClientId = it }, label = { Text("YouTube OAuth Client ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = ytClientSecret, onValueChange = { ytClientSecret = it }, label = { Text("YouTube OAuth Client Secret") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = ytApiKey, onValueChange = { ytApiKey = it }, label = { Text("YouTube Data API Key") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = metaToken, onValueChange = { metaToken = it }, label = { Text("Meta Graph API Access Token (IG/FB)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = metaAccountId, onValueChange = { metaAccountId = it }, label = { Text("Meta IG/FB Business Account ID") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

                    Button(
                        onClick = {
                            viewModel.updateSecrets {
                                it.copy(
                                    youtubeClientId = ytClientId,
                                    youtubeClientSecret = ytClientSecret,
                                    youtubeApiKey = ytApiKey,
                                    metaAccessToken = metaToken,
                                    metaAccountId = metaAccountId,
                                    safetyPin = safetyPin
                                )
                            }
                            scope.launch {
                                viewModel.configStore.updateConfig {
                                    it.copy(
                                        sosTrustedContacts = sosContacts
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("SAVE INTEGRATIONS & SAFETY")
                    }
                }
            }

            // 5. Guided Permissions & Control Test ("Check")
            item {
                // Re-evaluated automatically whenever user returns from System Settings (ON_RESUME) or grants runtime permissions
                val refreshTrigger = permRefreshTick
                fun isPermGranted(perm: String): Boolean =
                    ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

                val hasMic = refreshTrigger >= 0 && isPermGranted(Manifest.permission.RECORD_AUDIO)
                val hasPhoneCall = isPermGranted(Manifest.permission.CALL_PHONE) && isPermGranted(Manifest.permission.READ_PHONE_STATE)
                val hasSms = isPermGranted(Manifest.permission.SEND_SMS) && isPermGranted(Manifest.permission.READ_SMS)
                val hasContacts = isPermGranted(Manifest.permission.READ_CONTACTS)
                val hasCalendar = isPermGranted(Manifest.permission.READ_CALENDAR) && isPermGranted(Manifest.permission.WRITE_CALENDAR)
                val hasLocation = isPermGranted(Manifest.permission.ACCESS_FINE_LOCATION)
                val hasPostNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    isPermGranted(Manifest.permission.POST_NOTIFICATIONS)
                } else true
                val hasBluetooth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    isPermGranted(Manifest.permission.BLUETOOTH_CONNECT)
                } else true

                val hasCamera = isPermGranted(Manifest.permission.CAMERA)
                val hasOverlay = Settings.canDrawOverlays(context)
                val hasAccess = JarvisAccess.instance != null || JarvisAccess.isEnabledInSystemSettings(context)
                val hasUsage = viewModel.monitorManager.hasUsageStatsPermission()
                val hasWriteSettings = Settings.System.canWrite(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val hasDnd = nm?.isNotificationPolicyAccessGranted ?: false
                val hasNotifListener = com.example.notifications.JarvisNotif.instance != null ||
                    Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                        .orEmpty()
                        .contains(context.packageName, ignoreCase = true)
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val hasBattery = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false

                val allRuntimePerms = buildList {
                    add(Manifest.permission.RECORD_AUDIO)
                    add(Manifest.permission.CAMERA)
                    add(Manifest.permission.CALL_PHONE)
                    add(Manifest.permission.SEND_SMS)
                    add(Manifest.permission.RECEIVE_SMS)
                    add(Manifest.permission.READ_SMS)
                    add(Manifest.permission.READ_CONTACTS)
                    add(Manifest.permission.READ_PHONE_STATE)
                    add(Manifest.permission.READ_CALL_LOG)
                    add(Manifest.permission.READ_CALENDAR)
                    add(Manifest.permission.WRITE_CALENDAR)
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        add(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }.toTypedArray()

                SettingsCard("PERMISSIONS CHECK & CONTROL TEST") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { runtimePermLauncher.launch(allRuntimePerms) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("GRANT ALL RUNTIME PERMS", style = MaterialTheme.typography.labelSmall)
                        }
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = { permRefreshTick++ },
                            modifier = Modifier.size(48.dp).testTag("refresh_permissions_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh permissions", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    PermissionCheckRow("Microphone (Voice & Wake)", hasMic) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    }
                    PermissionCheckRow("Camera (Touchless Hand Gestures)", hasCamera) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                    }
                    PermissionCheckRow("Phone & Call Log", hasPhoneCall) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG))
                    }
                    PermissionCheckRow("SMS (Read & SOS Alerts)", hasSms) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
                    }
                    PermissionCheckRow("Contacts (Caller Name)", hasContacts) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
                    }
                    PermissionCheckRow("Calendar (Brief & Events)", hasCalendar) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                    }
                    PermissionCheckRow("Location (Weather & SOS Maps)", hasLocation) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        PermissionCheckRow("Notifications (Service & Alerts)", hasPostNotif) {
                            runtimePermLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PermissionCheckRow("Bluetooth Connect", hasBluetooth) {
                            runtimePermLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
                        }
                    }
                    PermissionCheckRow("Display Over Apps (Floating Orb)", hasOverlay) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure { viewModel.reportDiagnosticError("Overlay settings error: ${it.localizedMessage}") }
                    }
                    PermissionCheckRow("Accessibility (Screen Watch & Control)", hasAccess) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure { viewModel.reportDiagnosticError("Accessibility settings unavailable: ${it.localizedMessage}") }
                    }
                    PermissionCheckRow("Notification Listener (Read & Announce Alerts)", hasNotifListener) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure { viewModel.reportDiagnosticError("Notification listener settings unavailable: ${it.localizedMessage}") }
                    }
                    PermissionCheckRow("Usage Access (Screen Time)", hasUsage) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure { viewModel.reportDiagnosticError("Usage access settings unavailable: ${it.localizedMessage}") }
                    }
                    PermissionCheckRow("Write Settings (Brightness / Rotation)", hasWriteSettings) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure { viewModel.reportDiagnosticError("Write settings unavailable: ${it.localizedMessage}") }
                    }
                    PermissionCheckRow("DND Access (Silent Mode)", hasDnd) {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure { viewModel.reportDiagnosticError("DND settings unavailable: ${it.localizedMessage}") }
                    }
                    PermissionCheckRow("Battery Unrestricted", hasBattery) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure { viewModel.reportDiagnosticError("Battery optimization settings unavailable: ${it.localizedMessage}") }
                    }

                    Text(
                        text = "Tip (Restricted Settings): Agar Accessibility blocked dikhe to App Info -> top-right 3 dots -> 'Allow restricted settings' tap karo. System Settings se wapas aate hi tick update ho jayega.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )

                    Button(
                        onClick = { viewModel.runAccessibilityControlTest() },
                        modifier = Modifier.fillMaxWidth().testTag("control_test_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = JarvisBackground)
                    ) {
                        Text("RUN CONTROL TEST (OPEN SETTINGS & SCROLL)")
                    }
                }
            }

            // 6. Safety PIN, SOS, Memory & UI Reset
            item {
                SettingsCard("MEMORY, SAFETY & UI RESET") {
                    OutlinedTextField(value = safetyPin, onValueChange = { safetyPin = it }, label = { Text("Safety PIN for Risky Actions (Optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = sosContacts, onValueChange = { sosContacts = it }, label = { Text("SOS Trusted Numbers (comma-separated)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = memKey, onValueChange = { memKey = it }, label = { Text("Fact Key") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(value = memVal, onValueChange = { memVal = it }, label = { Text("Fact Value") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.addMemoryFact(memKey, memVal)
                            memKey = ""
                            memVal = ""
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("ADD MEMORY FACT")
                    }
                    memoryFacts.take(6).forEach { fact ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${fact.key}: ${fact.value}",
                                style = MaterialTheme.typography.bodySmall,
                                color = JarvisTextPrimary,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            IconButton(
                                onClick = { viewModel.deleteMemoryFact(fact.id) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Forget", tint = JarvisDanger)
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text("Recent Activity Log (${activityLogs.size})", style = MaterialTheme.typography.labelSmall, color = JarvisTextMuted)
                    activityLogs.take(5).forEach { log ->
                        Text("[${log.category}] ${log.summary}", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    }

                    OutlinedButton(
                        onClick = { viewModel.saveUiSnapshotAndReset() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("RESET UI TO DEFAULT", color = JarvisWarning)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun PermissionCheckRow(
    label: String,
    granted: Boolean,
    onGrant: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Close,
                contentDescription = null,
                tint = if (granted) JarvisSuccess else JarvisDanger,
                modifier = Modifier.size(18.dp)
            )
            Text(label, style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
        }
        OutlinedButton(onClick = onGrant, modifier = Modifier.height(48.dp)) {
            Text(if (granted) "OK" else "GRANT", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun EditableSecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    inputTestTag: String,
    clearTestTag: String,
    restoreTestTag: String,
    onClear: () -> Unit,
    canRestoreBundled: Boolean,
    onRestoreBundled: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            modifier = Modifier.weight(1f).testTag(inputTestTag),
            singleLine = true
        )
        if (value.isNotBlank()) {
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(48.dp).testTag(clearTestTag)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Remove $label",
                    tint = JarvisDanger
                )
            }
        }
        if (canRestoreBundled) {
            IconButton(
                onClick = onRestoreBundled,
                modifier = Modifier.size(48.dp).testTag(restoreTestTag)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Restore built-in $label",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

