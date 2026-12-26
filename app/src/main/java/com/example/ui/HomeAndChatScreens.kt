package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.accessibility.LiveScreenState
import com.example.data.ChatMessageEntity
import com.example.data.JarvisRuntimeConfig
import com.example.orb.JarvisOrbCanvas
import com.example.orb.OrbSnapshot
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisDanger
import com.example.ui.theme.JarvisOrange
import com.example.ui.theme.JarvisOrangeDim
import com.example.ui.theme.JarvisSuccess
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import com.example.ui.theme.JarvisWarning

@Composable
fun HomeScreen(
    orbState: OrbSnapshot,
    config: JarvisRuntimeConfig,
    liveScreen: LiveScreenState,
    messages: List<ChatMessageEntity>,
    isRunning: Boolean,
    isTraining: Boolean,
    voskProgress: String?,
    onOrbTap: () -> Unit,
    onToggleStartStop: () -> Unit,
    onToggleOverlay: () -> Unit,
    onStartTraining: () -> Unit,
    onStopTraining: () -> Unit,
    onRevokeGuest: () -> Unit = {},
    onToggleGestureMode: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(JarvisBackground)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Telemetry strip: live screen awareness + gesture control pill + floating orb pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = JarvisSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Text(
                    text = "SCREEN: ${liveScreen.appLabel.take(14)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = JarvisTextMuted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            AssistChip(
                onClick = onToggleGestureMode,
                modifier = Modifier.testTag("toggle_gesture_mode_chip"),
                label = {
                    Text(
                        text = when {
                            orbState.gestureModeActive && orbState.handDetected && orbState.gestureWakeUnlocked ->
                                "HAND: UNLOCKED"
                            orbState.gestureModeActive && orbState.handDetected ->
                                "HAND: LOCKED"
                            orbState.gestureModeActive ->
                                "GESTURE: ON"
                            else -> "GESTURE: OFF"
                        },
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.PanTool,
                        contentDescription = "Touchless Hand Gesture Mode Toggle",
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = when {
                        orbState.gestureModeActive && orbState.handDetected && orbState.gestureWakeUnlocked ->
                            JarvisSuccess.copy(alpha = 0.22f)
                        orbState.gestureModeActive && orbState.handDetected ->
                            JarvisWarning.copy(alpha = 0.22f)
                        orbState.gestureModeActive ->
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        else -> JarvisSurface
                    },
                    labelColor = when {
                        orbState.gestureModeActive && orbState.handDetected && orbState.gestureWakeUnlocked -> JarvisSuccess
                        orbState.gestureModeActive && orbState.handDetected -> JarvisWarning
                        orbState.gestureModeActive -> MaterialTheme.colorScheme.primary
                        else -> JarvisTextMuted
                    },
                    leadingIconContentColor = when {
                        orbState.gestureModeActive && orbState.handDetected && orbState.gestureWakeUnlocked -> JarvisSuccess
                        orbState.gestureModeActive && orbState.handDetected -> JarvisWarning
                        orbState.gestureModeActive -> MaterialTheme.colorScheme.primary
                        else -> JarvisTextMuted
                    }
                )
            )

            AssistChip(
                onClick = onToggleOverlay,
                modifier = Modifier.testTag("toggle_floating_orb_chip"),
                label = {
                    Text(
                        text = if (config.overlay.enabled) "FLOAT SQUARE: ON" else "FLOAT SQUARE: OFF",
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Layers,
                        contentDescription = "Floating Square Overlay Toggle",
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (config.overlay.enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else JarvisSurface,
                    labelColor = if (config.overlay.enabled) MaterialTheme.colorScheme.primary else JarvisTextMuted,
                    leadingIconContentColor = if (config.overlay.enabled) MaterialTheme.colorScheme.primary else JarvisTextMuted
                )
            )
        }

        if (config.speakerGuardEnabled && config.ownerVoiceEnrolled) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                when {
                    config.guestPermissionGranted -> {
                        AssistChip(
                            onClick = onRevokeGuest,
                            modifier = Modifier.testTag("revoke_guest_chip"),
                            label = {
                                Text(
                                    text = "GUEST APPROVED (LIMITED) • TAP TO REVOKE",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = JarvisWarning.copy(alpha = 0.14f),
                                labelColor = JarvisWarning
                            )
                        )
                    }
                    orbState.activeSpeaker == com.example.voice.SpeakerIdentity.GUEST -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = JarvisDanger.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, JarvisDanger)
                        ) {
                            Text(
                                text = "VOICE GUARD: GUEST LOCKED (${(orbState.lastSpeakerScore * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvisDanger,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                    else -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = JarvisSuccess.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, JarvisSuccess.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = "VOICE GUARD: BOSS VERIFIED",
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvisSuccess,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        // Expressive SAIM Eyes inside rounded-corner black square (identical to overlay)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            JarvisOrbCanvas(
                snapshot = orbState,
                modifier = Modifier
                    .fillMaxSize(0.88f)
                    .testTag("main_jarvis_orb"),
                onTap = onOrbTap
            )
        }

        val context = LocalContext.current
        val accessConnected = com.example.accessibility.JarvisAccess.instance != null
        val accessEnabled = accessConnected || com.example.accessibility.JarvisAccess.isEnabledInSystemSettings(context)
        if (!accessConnected || config.lastError.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = JarvisSurface,
                border = BorderStroke(1.dp, if (!accessConnected) JarvisWarning.copy(alpha = 0.7f) else JarvisDanger.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth().testTag("home_diagnostic_console")
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    if (!accessConnected) {
                        Text(
                            text = if (accessEnabled) {
                                "[SYS] Accessibility binding... Toggle OFF->ON if stuck"
                            } else {
                                "[SYS] Accessibility OFF: Enable in Settings for phone & gesture control"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            fontFamily = FontFamily.Monospace,
                            color = JarvisWarning,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (config.lastError.isNotBlank()) {
                        Text(
                            text = "[API] ${config.lastError}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            fontFamily = FontFamily.Monospace,
                            color = JarvisDanger,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Status Line & Vosk Progress
        Text(
            text = "${orbState.runState.label}  •  ${voskProgress ?: orbState.statusDetail}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        if (orbState.liveTranscript.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "“${orbState.liveTranscript}”",
                style = MaterialTheme.typography.bodyMedium,
                color = JarvisTextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Compact latest chat bubbles
        if (config.showChatOnHome && messages.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                messages.takeLast(2).forEach { msg ->
                    ChatBubbleCard(msg = msg)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Primary Action Row: Big START/STOP + Watch & Learn Quick Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onToggleStartStop,
                modifier = Modifier
                    .weight(1.3f)
                    .height(54.dp)
                    .testTag("start_stop_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) JarvisDanger else MaterialTheme.colorScheme.primary,
                    contentColor = JarvisBackground
                )
            ) {
                Icon(
                    imageVector = if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = if (isRunning) "Stop Wake Word" else "Start Wake Word"
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isRunning) "WAKE ON • STOP" else "START WAKE",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedButton(
                onClick = { if (isTraining) onStopTraining() else onStartTraining() },
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .testTag("quick_train_button"),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (isTraining) JarvisSuccess else MaterialTheme.colorScheme.outline)
            ) {
                Icon(
                    imageVector = Icons.Default.RemoveRedEye,
                    contentDescription = "Watch and Learn",
                    tint = if (isTraining) JarvisSuccess else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isTraining) "SAVE TASK" else "TEACH ME",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isTraining) JarvisSuccess else MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
fun ChatScreen(
    messages: List<ChatMessageEntity>,
    onSendText: (String) -> Unit,
    onMicWake: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(JarvisBackground)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        // Quick Hinglish command chips
        val quickCommands = listOf(
            "Kitne baje hain?",
            "English me bolo",
            "Daily limit 2 ghante kar do",
            "Video edit help",
            "Mera to-do list batao",
            "Usage report"
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            quickCommands.forEach { cmd ->
                AssistChip(
                    onClick = { onSendText(cmd) },
                    label = { Text(cmd, style = MaterialTheme.typography.bodySmall) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = JarvisSurface,
                        labelColor = MaterialTheme.colorScheme.primary
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 6.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "अरे यार, मैं तैयार हूँ! बोलो या नीचे टाइप करो — या ऊपर दिए शॉर्टकट्स ट्राई करो।",
                            style = MaterialTheme.typography.bodyMedium,
                            color = JarvisTextMuted,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
            items(messages, key = { it.id }) { msg ->
                ChatBubbleCard(msg = msg)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = onMicWake,
                modifier = Modifier
                    .size(50.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .background(JarvisSurface, CircleShape)
                    .testTag("chat_mic_button")
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Voice Command", tint = MaterialTheme.colorScheme.primary)
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text("SAIM se bolo ya likho...", color = JarvisTextMuted) },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("chat_text_input"),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    focusedContainerColor = JarvisSurface,
                    unfocusedContainerColor = JarvisSurface,
                    focusedTextColor = JarvisTextPrimary,
                    unfocusedTextColor = JarvisTextPrimary
                )
            )

            IconButton(
                onClick = {
                    if (inputText.isNotBlank()) {
                        onSendText(inputText)
                        inputText = ""
                    }
                },
                modifier = Modifier
                    .size(50.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .testTag("chat_send_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = JarvisBackground)
            }
        }
    }
}

@Composable
fun ChatBubbleCard(msg: ChatMessageEntity) {
    val isUser = msg.role == "user"
    val isGuest = msg.role == "guest"
    val isWarning = msg.role == "warning"
    val borderColor = when {
        isWarning -> JarvisDanger
        isGuest -> JarvisWarning
        isUser -> JarvisOrangeDim.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Text(
                text = when {
                    isGuest -> "GUEST"
                    isUser -> "YOU"
                    isWarning -> "ALERT"
                    else -> "SAIM"
                },
                style = MaterialTheme.typography.labelSmall,
                color = borderColor
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = msg.text,
                style = MaterialTheme.typography.bodyMedium,
                color = JarvisTextPrimary
            )
        }
    }
}
