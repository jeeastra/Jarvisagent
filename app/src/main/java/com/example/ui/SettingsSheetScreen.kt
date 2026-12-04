package com.example.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.accessibility.JarvisAccess
import com.example.ai.ModelDiscoveryReport
import com.example.data.ActivityLogEntity
import com.example.data.JarvisRuntimeConfig
import com.example.data.JarvisSecrets
import com.example.data.MemoryFactEntity
import com.example.notifications.JarvisNotif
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
    var ghPat by remember(secrets.githubPat) { mutableStateOf(secrets.githubPat) }
    var ghRepo by remember(config.githubOwnerRepo) { mutableStateOf(config.githubOwnerRepo) }
    var ghBranch by remember(config.githubBranch) { mutableStateOf(config.githubBranch) }
    var ghDirectMain by remember(config.githubDirectToMain) { mutableStateOf(config.githubDirectToMain) }
    var safetyPin by remember(secrets.safetyPin) { mutableStateOf(secrets.safetyPin) }
    var sosContacts by remember(config.sosTrustedContacts) { mutableStateOf(config.sosTrustedContacts) }
    var keepInvalidVoice by remember(config.keepInvalidVoiceId) { mutableStateOf(config.keepInvalidVoiceId) }
    var quietStart by remember(config.quietStartHour) { mutableStateOf(config.quietStartHour.toFloat()) }
    var quietEnd by remember(config.quietEndHour) { mutableStateOf(config.quietEndHour.toFloat()) }
    var dailyLimit by remember(config.dailyScreenLimitMin) { mutableStateOf(config.dailyScreenLimitMin.toFloat()) }
    var instaLimit by remember(config.instaLimitMin) { mutableStateOf(config.instaLimitMin.toFloat()) }
    var morningHour by remember(config.morningBriefHour) { mutableStateOf(config.morningBriefHour.toFloat()) }
    var freeTimeCheckin by remember(config.freeTimeCheckinEnabled) { mutableStateOf(config.freeTimeCheckinEnabled) }
    var speakNotifs by remember(config.speakNotifications) { mutableStateOf(config.speakNotifications) }
    var memKey by remember { mutableStateOf("") }
    var memVal by remember { mutableStateOf("") }
    var speakingStyleKey by remember(config.speakingLanguageStyle) { mutableStateOf(config.speakingLanguageStyle) }
    var customSpeakingPrompt by remember(config.customSpeakingPrompt) { mutableStateOf(config.customSpeakingPrompt) }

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
            // 1. Floating Untouchable Overlay Adjuster
            item {
                SettingsCard("FLOATING ORB OVERLAY (ALL APPS)") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Enable Floating Orb", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                            Text("Shows over every app with live situation emojis", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                        }
                        Switch(
                            checked = overlay.enabled,
                            onCheckedChange = { enable ->
                                if (enable && !Settings.canDrawOverlays(context)) {
                                    context.startActivity(
                                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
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

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Situation & Expression Emojis", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                        Switch(
                            checked = overlay.showEmoji,
                            onCheckedChange = { v -> viewModel.updateOverlay { it.copy(showEmoji = v) } }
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

                    Text("Orb Size: ${overlay.sizeDp.toInt()} dp", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = overlay.sizeDp, onValueChange = { s -> viewModel.updateOverlay { it.copy(sizeDp = s) } }, valueRange = 48f..180f)

                    Text("Opacity: ${(overlay.opacity * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = overlay.opacity, onValueChange = { o -> viewModel.updateOverlay { it.copy(opacity = o) } }, valueRange = 0.2f..1.0f)

                    Text("Orb Hue Rotate: ${overlay.hueDegrees.toInt()}°", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = overlay.hueDegrees, onValueChange = { h -> viewModel.updateOverlay { it.copy(hueDegrees = h) } }, valueRange = 0f..360f)

                    Text("Emoji Size Scale: ${"%.1f".format(overlay.emojiScale)}x", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = overlay.emojiScale, onValueChange = { sc -> viewModel.updateOverlay { it.copy(emojiScale = sc) } }, valueRange = 0.6f..1.6f)
                }
            }

            // 2. Voice & ElevenLabs (Exactly ONE Voice ID field + Paste + Real Synth Test)
            item {
                SettingsCard("VOICE & ELEVENLABS") {
                    OutlinedTextField(value = userName, onValueChange = { userName = it }, label = { Text("Your Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = wakeWord, onValueChange = { wakeWord = it }, label = { Text("Wake Word (Latin for offline Vosk)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = elevenKey, onValueChange = { elevenKey = it }, label = { Text("ElevenLabs API Key") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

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
                                scope.launch {
                                    viewModel.configStore.updateConfig {
                                        it.copy(userName = userName, wakeWord = wakeWord, elevenLabsVoiceId = voiceId)
                                    }
                                    viewModel.voiceIn.setWakeWord(wakeWord)
                                }
                            }
                        ) {
                            Text("SAVE")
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
                }
            }

            // 2a. Speaking Style, Hinglish & Local Bhasha Trainer
            item {
                SettingsCard("HINGLISH, DIALECT & LOCAL BHASHA") {
                    Text(
                        text = "Preset chuno ya apni local bhasha / bolne ka tareeka neeche likh kar (ya voice me 'Meri local bhasha seekho: ...' bolkar) sikhao:",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        com.example.ai.SpeakingStylePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = speakingStyleKey == preset.key,
                                onClick = { speakingStyleKey = preset.key },
                                label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customSpeakingPrompt,
                        onValueChange = { customSpeakingPrompt = it },
                        label = { Text("Custom Local Bhasha / Style Instructions") },
                        placeholder = { Text("e.g. 'Ram ram bhai' bolke start karo, aur Desi Haryanvi/Awadhi words use karo") },
                        modifier = Modifier.fillMaxWidth().testTag("custom_speaking_style_input"),
                        minLines = 2,
                        maxLines = 4
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.saveSpeakingStyle(speakingStyleKey, customSpeakingPrompt) },
                            modifier = Modifier.weight(1f).testTag("save_speaking_style_button")
                        ) {
                            Text("SAVE STYLE")
                        }
                        OutlinedButton(
                            onClick = {
                                speakingStyleKey = com.example.ai.SpeakingStylePreset.HINGLISH_NATURAL.key
                                customSpeakingPrompt = ""
                                viewModel.saveSpeakingStyle(speakingStyleKey, "")
                            }
                        ) {
                            Text("RESET")
                        }
                    }
                }
            }

            // 2b. Monitoring Limits, Morning Brief & Quiet Hours
            item {
                SettingsCard("MONITORING, LIMITS & QUIET HOURS") {
                    Text("Quiet Hours Start: ${quietStart.toInt()}:00  |  End: ${quietEnd.toInt()}:00", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    Slider(value = quietStart, onValueChange = { quietStart = it }, valueRange = 0f..23f)
                    Slider(value = quietEnd, onValueChange = { quietEnd = it }, valueRange = 0f..23f)
                    Text("Daily Screen Limit: ${dailyLimit.toInt()} min  |  Insta Limit: ${instaLimit.toInt()} min", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    Slider(value = dailyLimit, onValueChange = { dailyLimit = it }, valueRange = 60f..600f)
                    Slider(value = instaLimit, onValueChange = { instaLimit = it }, valueRange = 15f..240f)
                    Text("Morning Brief Hour: ${morningHour.toInt()}:00", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    Slider(value = morningHour, onValueChange = { morningHour = it }, valueRange = 4f..11f)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Speak Important Notifications", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                        Switch(checked = speakNotifs, onCheckedChange = { speakNotifs = it })
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Free-Time Check-in (max 3/day)", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                        Switch(checked = freeTimeCheckin, onCheckedChange = { freeTimeCheckin = it })
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                viewModel.configStore.updateConfig {
                                    it.copy(
                                        quietStartHour = quietStart.toInt(),
                                        quietEndHour = quietEnd.toInt(),
                                        dailyScreenLimitMin = dailyLimit.toInt(),
                                        instaLimitMin = instaLimit.toInt(),
                                        morningBriefHour = morningHour.toInt(),
                                        speakNotifications = speakNotifs,
                                        freeTimeCheckinEnabled = freeTimeCheckin
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("SAVE MONITOR SETTINGS")
                    }
                }
            }

            // 3. AI Providers & Auto Model Selection Diagnostics
            item {
                SettingsCard("AI PROVIDERS & MODEL DIAGNOSTICS") {
                    Text(
                        text = "Built-in Firebase AI Logic active hai. Agar real phone APK me App Check fail ho to neeche apni Gemini API Key (Google AI Studio) daal kar SAVE KEYS dabao:",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    OutlinedTextField(
                        value = geminiKey,
                        onValueChange = { geminiKey = it },
                        label = { Text("Gemini API Key (Google AI Studio)") },
                        modifier = Modifier.fillMaxWidth().testTag("gemini_api_key_input"),
                        singleLine = true
                    )
                    OutlinedTextField(value = groqKey, onValueChange = { groqKey = it }, label = { Text("Groq API Key (Optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = openRouterKey, onValueChange = { openRouterKey = it }, label = { Text("OpenRouter API Key (Optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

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
                        Text("Last Error: ${config.lastError}", style = MaterialTheme.typography.bodySmall, color = JarvisDanger)
                    }
                }
            }

            // 4. YouTube OAuth, Meta & GitHub Self-Mod Keys
            item {
                SettingsCard("YOUTUBE, META & GITHUB SETUP") {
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
                    OutlinedTextField(value = ghPat, onValueChange = { ghPat = it }, label = { Text("GitHub PAT (contents R/W + actions R)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = ghRepo, onValueChange = { ghRepo = it }, label = { Text("GitHub owner/repo") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = ghBranch, onValueChange = { ghBranch = it }, label = { Text("Default Branch") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Commit straight to main", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                        Switch(checked = ghDirectMain, onCheckedChange = { ghDirectMain = it })
                    }

                    Button(
                        onClick = {
                            viewModel.updateSecrets {
                                it.copy(
                                    youtubeClientId = ytClientId,
                                    youtubeClientSecret = ytClientSecret,
                                    youtubeApiKey = ytApiKey,
                                    metaAccessToken = metaToken,
                                    metaAccountId = metaAccountId,
                                    githubPat = ghPat,
                                    safetyPin = safetyPin
                                )
                            }
                            scope.launch {
                                viewModel.configStore.updateConfig {
                                    it.copy(
                                        githubOwnerRepo = ghRepo.trim(),
                                        githubBranch = ghBranch.trim().ifBlank { "main" },
                                        githubDirectToMain = ghDirectMain,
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

                val hasOverlay = Settings.canDrawOverlays(context)
                val hasAccess = JarvisAccess.instance != null || isAccessibilityEnabledInSettings(context)
                val hasNotif = JarvisNotif.instance != null ||
                    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                val hasUsage = viewModel.monitorManager.hasUsageStatsPermission()
                val hasWriteSettings = Settings.System.canWrite(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val hasDnd = nm?.isNotificationPolicyAccessGranted ?: false
                val hasInstallPkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.packageManager.canRequestPackageInstalls()
                } else true
                val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else true
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val hasBattery = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false

                val allRuntimePerms = buildList {
                    add(Manifest.permission.RECORD_AUDIO)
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
                            modifier = Modifier.size(44.dp).testTag("refresh_permissions_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh permissions", tint = MaterialTheme.colorScheme.primary)
                        }
                    }

                    PermissionCheckRow("Microphone (Voice & Wake)", hasMic) {
                        runtimePermLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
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
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    PermissionCheckRow("Accessibility (Screen Watch & Control)", hasAccess) {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PermissionCheckRow("Notification Access", hasNotif) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PermissionCheckRow("Usage Access (Screen Time)", hasUsage) {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PermissionCheckRow("Write Settings (Brightness / Rotation)", hasWriteSettings) {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    PermissionCheckRow("DND Access (Silent Mode)", hasDnd) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PermissionCheckRow("Battery Unrestricted", hasBattery) {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        PermissionCheckRow("Install Unknown Apps (APK Self-Update)", hasInstallPkgs) {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        PermissionCheckRow("All-Files Access (Shared Storage)", hasAllFiles) {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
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
                            Text("${fact.key}: ${fact.value}", style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                            IconButton(onClick = { viewModel.deleteMemoryFact(fact.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Forget", tint = JarvisDanger)
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text("Recent Activity Log (${activityLogs.size})", style = MaterialTheme.typography.labelSmall, color = JarvisTextMuted)
                    activityLogs.take(5).forEach { log ->
                        Text("${log.emoji} [${log.category}] ${log.summary}", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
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
        OutlinedButton(onClick = onGrant, modifier = Modifier.height(36.dp)) {
            Text(if (granted) "OK" else "GRANT", style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun isAccessibilityEnabledInSettings(context: Context): Boolean {
    return try {
        val enabled = Settings.Secure.getInt(
            context.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0
        ) == 1
        if (!enabled) return false
        val services = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        services.contains(context.packageName, ignoreCase = true)
    } catch (_: Exception) {
        false
    }
}
