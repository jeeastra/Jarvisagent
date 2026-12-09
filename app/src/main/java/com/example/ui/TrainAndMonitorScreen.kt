package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.accessibility.LiveScreenState
import com.example.automation.RecordedStep
import com.example.automation.TaskTrainingManager
import com.example.data.TrainedTaskEntity
import com.example.data.TriggerRuleEntity
import com.example.monitor.PhoneHealthSnapshot
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisDanger
import com.example.ui.theme.JarvisSuccess
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary

@Composable
fun TrainAndMonitorScreen(
    isTraining: Boolean,
    recordedSteps: List<RecordedStep>,
    trainedTasks: List<TrainedTaskEntity>,
    liveScreen: LiveScreenState,
    phoneHealth: PhoneHealthSnapshot,
    triggers: List<TriggerRuleEntity>,
    onStartTraining: (String) -> Unit,
    onSaveTraining: (String, String) -> Unit,
    onCancelTraining: () -> Unit,
    onReplayTask: (TrainedTaskEntity) -> Unit,
    onDeleteTask: (Long) -> Unit,
    onAddTrigger: (String, String, String) -> Unit,
    onToggleTrigger: (Long, Boolean) -> Unit,
    allowedControlAppsCount: Int = 0,
    totalInstalledAppsCount: Int = 0,
    onOpenAppControl: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var taskNameInput by remember { mutableStateOf("") }
    var triggerPhraseInput by remember { mutableStateOf("") }
    var newTriggerMatch by remember { mutableStateOf("") }
    var newTriggerSay by remember { mutableStateOf("") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(JarvisBackground)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 0. Per-App & Category Control Permissions (Zero-typing Checkboxes)
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Apps,
                            contentDescription = "App Control Permissions",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "PHONE CONTROL APPS ($allowedControlAppsCount / $totalInstalledAppsCount)",
                            style = MaterialTheme.typography.titleMedium,
                            color = JarvisTextPrimary
                        )
                    }
                    Text(
                        text = "Phone control ko har app aur app-category ke hisab se set karein. Bina kuch type kiye sirf checkboxes tick karke SAIM ko permission dein.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    Button(
                        onClick = onOpenAppControl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("train_open_app_control_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = JarvisBackground
                        )
                    ) {
                        Text("SELECT APPS & TYPES (CHECKBOXES)", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // 1. Teach-by-Watching Task Trainer Card
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, if (isTraining) JarvisSuccess else MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Default.RemoveRedEye,
                            contentDescription = "Continuous Screen Watcher",
                            tint = if (isTraining) JarvisSuccess else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (isTraining) "WATCH & LEARN ACTIVE (${recordedSteps.size} steps)" else "TEACH NEW APP / TASK",
                            style = MaterialTheme.typography.titleMedium,
                            color = JarvisTextPrimary
                        )
                    }
                    Text(
                        text = "1) Voice se 'Train mode on' bolo (ya niche Start dabao).\n2) Koi bhi app khol kar apna task normally operate karo — SAIM screen dekh ke har step record karega.\n3) Ho jane par 'Train mode off' ya 'Seekh liya' bolo — task save hoke SAIM normal mode me wapas aa jayega.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )

                    OutlinedTextField(
                        value = taskNameInput,
                        onValueChange = { taskNameInput = it },
                        label = { Text("Task Name (e.g. Insta Reels Check)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("train_task_name_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedTextColor = JarvisTextPrimary,
                            unfocusedTextColor = JarvisTextPrimary
                        )
                    )

                    if (isTraining) {
                        OutlinedTextField(
                            value = triggerPhraseInput,
                            onValueChange = { triggerPhraseInput = it },
                            label = { Text("Voice Trigger (comma-separated, e.g. reels chalao, insta check)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("train_trigger_input"),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = JarvisSuccess,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                focusedTextColor = JarvisTextPrimary,
                                unfocusedTextColor = JarvisTextPrimary
                            )
                        )
                        if (recordedSteps.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                recordedSteps.takeLast(4).forEachIndexed { i, st ->
                                    Text(
                                        text = "• ${st.action} [${st.appLabel}] ${st.text.ifBlank { st.inputText }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = JarvisSuccess
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = {
                                    onSaveTraining(taskNameInput, triggerPhraseInput)
                                    taskNameInput = ""
                                    triggerPhraseInput = ""
                                },
                                modifier = Modifier.weight(1f).height(48.dp).testTag("save_training_button"),
                                colors = ButtonDefaults.buttonColors(containerColor = JarvisSuccess, contentColor = JarvisBackground)
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Save Task")
                                Spacer(Modifier.width(6.dp))
                                Text("STOP & SAVE", style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = onCancelTraining,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("CANCEL", color = JarvisDanger)
                            }
                        }
                    } else {
                        Button(
                            onClick = { onStartTraining(taskNameInput) },
                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("start_training_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = JarvisBackground
                            )
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Start Watch and Learn")
                            Spacer(Modifier.width(8.dp))
                            Text("START WATCH & LEARN", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    Text(
                        text = "Live Watcher: ${liveScreen.appLabel} • ${liveScreen.nodes.size} UI nodes tracked",
                        style = MaterialTheme.typography.labelSmall,
                        color = JarvisTextMuted
                    )
                }
            }
        }

        // 2. Trained Tasks Library (Fast Zero-LLM Replay)
        item {
            Text(
                text = "LEARNED TASKS (${trainedTasks.size})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (trainedTasks.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = "Abhi koi trained task nahi hai. Upar START WATCH & LEARN dabake ek task sikhao!",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(trainedTasks, key = { it.id }) { task ->
                val stepCount = remember(task.stepsJson) { TaskTrainingManager.parseSteps(task.stepsJson).size }
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(task.name, style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                            Text(
                                text = "$stepCount steps • ${task.targetAppLabel.ifBlank { "Phone" }} • Voice: “${task.triggerPhrases}”",
                                style = MaterialTheme.typography.bodySmall,
                                color = JarvisTextMuted
                            )
                            if (task.avgDurationMs > 0) {
                                Text(
                                    text = "AVG REPLAY: ${task.avgDurationMs}ms (${task.runCount} runs)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = JarvisSuccess
                                )
                            }
                        }
                        IconButton(
                            onClick = { onReplayTask(task) },
                            modifier = Modifier.size(48.dp).testTag("replay_task_${task.id}")
                        ) {
                            Icon(Icons.Default.Bolt, contentDescription = "Fast Replay", tint = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(
                            onClick = { onDeleteTask(task.id) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Task", tint = JarvisDanger)
                        }
                    }
                }
            }
        }

        // 3. Phone Health & Usage Monitor
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("PHONE HEALTH & USAGE MONITOR", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("BAT ${phoneHealth.batteryPercent}% ${if (phoneHealth.isCharging) "(CHG)" else ""}", color = JarvisTextPrimary, style = MaterialTheme.typography.bodyMedium)
                        Text("TEMP ${phoneHealth.batteryTempC}°C", color = if (phoneHealth.batteryTempC >= 42f) JarvisDanger else JarvisTextPrimary, style = MaterialTheme.typography.bodyMedium)
                        Text("FREE ${"%.1f".format(phoneHealth.freeStorageGb)} GB", color = JarvisTextPrimary, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        text = if (phoneHealth.usagePermissionGranted) "Screen Time Today: ${phoneHealth.totalScreenMinutesToday} min"
                        else "Usage Access off — enable in Settings for app screen time",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    phoneHealth.topAppsToday.take(4).forEach { item ->
                        Column {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(item.appLabel, style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                                Text("${item.minutesToday}m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                            LinearProgressIndicator(
                                progress = { (item.minutesToday / 90f).coerceIn(0.05f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(5.dp),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        // 4. Trigger Engine
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TRIGGER ENGINE RULES", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newTriggerMatch,
                            onValueChange = { newTriggerMatch = it },
                            label = { Text("App/Event match") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = newTriggerSay,
                            onValueChange = { newTriggerSay = it },
                            label = { Text("SAIM bole...") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                    Button(
                        onClick = {
                            if (newTriggerMatch.isNotBlank() && newTriggerSay.isNotBlank()) {
                                onAddTrigger("app_open", newTriggerMatch, newTriggerSay)
                                newTriggerMatch = ""
                                newTriggerSay = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("ADD TRIGGER RULE")
                    }
                    triggers.forEach { rule ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${rule.eventType}: ${rule.matchPattern}", style = MaterialTheme.typography.bodyMedium, color = JarvisTextPrimary)
                                Text(rule.actionSay, style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                            }
                            Switch(checked = rule.enabled, onCheckedChange = { onToggleTrigger(rule.id, it) })
                        }
                    }
                }
            }
        }
    }
}
