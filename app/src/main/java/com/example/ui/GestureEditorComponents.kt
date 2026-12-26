package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.JarvisRuntimeConfig
import com.example.gesture.CustomGestureRule
import com.example.gesture.CustomHandPose
import com.example.gesture.GestureCustomizationCodec
import com.example.gesture.GestureOverrideEntry
import com.example.gesture.GesturePoseSlot
import com.example.gesture.GestureTargetAction
import com.example.ui.theme.JarvisDanger
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import com.example.ui.theme.JarvisWarning

@Composable
fun GestureCursorTuningControls(
    config: JarvisRuntimeConfig,
    onSensitivityChange: (Float) -> Unit,
    onSmoothingChange: (Float) -> Unit
) {
    var sensDraft by remember(config.gestureCursorSensitivity) {
        mutableFloatStateOf(config.gestureCursorSensitivity)
    }
    var smoothDraft by remember(config.gestureCursorSmoothing) {
        mutableFloatStateOf(config.gestureCursorSmoothing)
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Cursor Reach / Sensitivity: ${"%.2f".format(sensDraft)}x",
            style = MaterialTheme.typography.bodySmall,
            color = JarvisTextPrimary
        )
        Text(
            text = "Higher value lets you reach all 4 corners with small finger movement",
            style = MaterialTheme.typography.labelSmall,
            color = JarvisTextMuted
        )
        Slider(
            value = sensDraft,
            onValueChange = { sensDraft = it },
            onValueChangeFinished = { onSensitivityChange(sensDraft) },
            valueRange = 0.75f..1.85f,
            modifier = Modifier.testTag("gesture_cursor_sensitivity_slider")
        )

        Text(
            text = "Pointer Stability / Smoothing: ${(smoothDraft * 100).toInt()}%",
            style = MaterialTheme.typography.bodySmall,
            color = JarvisTextPrimary
        )
        Text(
            text = "Removes hand shake when aiming at small buttons",
            style = MaterialTheme.typography.labelSmall,
            color = JarvisTextMuted
        )
        Slider(
            value = smoothDraft,
            onValueChange = { smoothDraft = it },
            onValueChangeFinished = { onSmoothingChange(smoothDraft) },
            valueRange = 0.15f..0.90f,
            modifier = Modifier.testTag("gesture_cursor_smoothing_slider")
        )
    }
}

private sealed interface GestureEditorModalState {
    data class EditBuiltIn(
        val slot: GesturePoseSlot,
        val currentOverride: GestureOverrideEntry?
    ) : GestureEditorModalState

    data class EditOrAddCustom(
        val existing: CustomGestureRule?
    ) : GestureEditorModalState
}

@Composable
fun GestureCustomizationCards(
    config: JarvisRuntimeConfig,
    onUpdateBuiltIn: (GesturePoseSlot, GestureTargetAction, String) -> Unit,
    onResetBuiltIns: () -> Unit,
    onUpsertCustom: (CustomGestureRule) -> Unit,
    onToggleCustom: (String, Boolean) -> Unit,
    onDeleteCustom: (String) -> Unit
) {
    val overrides = remember(config.gestureOverridesRaw) {
        GestureCustomizationCodec.decodeOverrides(config.gestureOverridesRaw)
    }
    val customRules = remember(config.customGesturesRaw) {
        GestureCustomizationCodec.decodeCustomRules(config.customGesturesRaw)
    }
    var modalState by remember { mutableStateOf<GestureEditorModalState?>(null) }

    // 1. User-Added Custom Gestures Card
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "CUSTOM GESTURES (${customRules.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Create your own hand pose shortcuts",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                }
                Button(
                    onClick = { modalState = GestureEditorModalState.EditOrAddCustom(existing = null) },
                    modifier = Modifier.height(48.dp).testTag("add_custom_gesture_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add Gesture", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("ADD GESTURE", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (customRules.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Tap 'ADD GESTURE' to map poses like Rock Horns, Finger Gun, Ring Pinch, or Pinky Up to open any app or run a SAIM command.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                customRules.forEach { rule ->
                    val pose = CustomHandPose.fromKey(rule.poseKey)
                    val target = GestureTargetAction.fromKey(rule.actionKey)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = rule.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = JarvisTextPrimary
                                )
                                Text(
                                    text = "${pose?.title ?: rule.poseKey} -> ${
                                        if (target != null) GestureCustomizationCodec.formatActionSummary(target, rule.payload) else rule.actionKey
                                    }",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Switch(
                                checked = rule.enabled,
                                onCheckedChange = { onToggleCustom(rule.id, it) }
                            )
                            IconButton(
                                onClick = { modalState = GestureEditorModalState.EditOrAddCustom(existing = rule) }
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "Edit ${rule.name}",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { onDeleteCustom(rule.id) }
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete ${rule.name}",
                                    tint = JarvisDanger,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    // 2. Built-In Gestures Remap / Disable Card
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "EDIT BUILT-IN GESTURES",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Change or turn off any default hand gesture",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                }
                if (overrides.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onResetBuiltIns,
                        modifier = Modifier.height(48.dp).testTag("reset_gestures_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reset Gestures", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("RESET", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            GesturePoseSlot.entries.forEachIndexed { idx, slot ->
                val ov = overrides[slot.key]
                val activeTarget = ov?.let { GestureTargetAction.fromKey(it.actionKey) } ?: slot.defaultAction
                val payload = ov?.payload.orEmpty()
                val isModified = ov != null

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { modalState = GestureEditorModalState.EditBuiltIn(slot, ov) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = slot.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = JarvisTextPrimary
                        )
                        Text(
                            text = GestureCustomizationCodec.formatActionSummary(activeTarget, payload),
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                activeTarget == GestureTargetAction.DISABLED -> JarvisDanger
                                isModified -> JarvisWarning
                                else -> JarvisTextMuted
                            }
                        )
                    }
                    IconButton(
                        onClick = { modalState = GestureEditorModalState.EditBuiltIn(slot, ov) },
                        modifier = Modifier.testTag("edit_slot_${slot.key.lowercase()}")
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit ${slot.title}",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (idx < GesturePoseSlot.entries.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }

    // Modal Editor Dialog
    when (val active = modalState) {
        is GestureEditorModalState.EditBuiltIn -> {
            BuiltInGestureEditDialog(
                slot = active.slot,
                currentOverride = active.currentOverride,
                onDismiss = { modalState = null },
                onSave = { target, payload ->
                    onUpdateBuiltIn(active.slot, target, payload)
                    modalState = null
                }
            )
        }
        is GestureEditorModalState.EditOrAddCustom -> {
            CustomGestureEditDialog(
                existing = active.existing,
                onDismiss = { modalState = null },
                onSave = { rule ->
                    onUpsertCustom(rule)
                    modalState = null
                }
            )
        }
        null -> Unit
    }
}

@Composable
private fun BuiltInGestureEditDialog(
    slot: GesturePoseSlot,
    currentOverride: GestureOverrideEntry?,
    onDismiss: () -> Unit,
    onSave: (GestureTargetAction, String) -> Unit
) {
    val initialTarget = currentOverride?.let { GestureTargetAction.fromKey(it.actionKey) } ?: slot.defaultAction
    var selectedTarget by remember(slot) { mutableStateOf(initialTarget) }
    var payloadText by remember(slot) { mutableStateOf(currentOverride?.payload.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Edit: ${slot.title}", style = MaterialTheme.typography.titleMedium)
                Text(slot.poseHint, style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose Action:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(GestureTargetAction.entries) { action ->
                        val selected = action == selectedTarget
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedTarget = action }
                        ) {
                            Text(
                                text = action.label + if (action == slot.defaultAction) " (Default)" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (action == GestureTargetAction.DISABLED) JarvisDanger else JarvisTextPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                            )
                        }
                    }
                }
                if (selectedTarget.needsPayload) {
                    OutlinedTextField(
                        value = payloadText,
                        onValueChange = { payloadText = it },
                        label = { Text(selectedTarget.payloadHint) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(selectedTarget, payloadText.trim()) },
                enabled = !selectedTarget.needsPayload || payloadText.isNotBlank()
            ) {
                Text("SAVE")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL")
            }
        }
    )
}

@Composable
private fun CustomGestureEditDialog(
    existing: CustomGestureRule?,
    onDismiss: () -> Unit,
    onSave: (CustomGestureRule) -> Unit
) {
    var selectedPose by remember(existing) {
        mutableStateOf(CustomHandPose.fromKey(existing?.poseKey) ?: CustomHandPose.ROCK_HORNS)
    }
    var customName by remember(existing) {
        mutableStateOf(existing?.name ?: selectedPose.title)
    }
    var selectedTarget by remember(existing) {
        mutableStateOf(
            GestureTargetAction.fromKey(existing?.actionKey) ?: GestureTargetAction.OPEN_APP
        )
    }
    var payloadText by remember(existing) {
        mutableStateOf(existing?.payload.orEmpty())
    }
    var holdMs by remember(existing) {
        mutableLongStateOf(existing?.holdMs ?: selectedPose.defaultHoldMs)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existing == null) "Add Custom Gesture" else "Edit Custom Gesture",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("1. Pick Hand Pose:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CustomHandPose.entries.forEach { pose ->
                        FilterChip(
                            selected = pose == selectedPose,
                            onClick = {
                                val prevDefaultTitle = selectedPose.title
                                selectedPose = pose
                                if (customName.isBlank() || customName == prevDefaultTitle) {
                                    customName = pose.title
                                }
                                holdMs = pose.defaultHoldMs
                            },
                            label = { Text(pose.title, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Text(selectedPose.guide, style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)

                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("Gesture Name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Text("2. Choose Action:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                val customTargets = remember {
                    GestureTargetAction.entries.filter { it != GestureTargetAction.DISABLED }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    customTargets.forEach { action ->
                        val selected = action == selectedTarget
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedTarget = action }
                        ) {
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = JarvisTextPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }

                if (selectedTarget.needsPayload) {
                    OutlinedTextField(
                        value = payloadText,
                        onValueChange = { payloadText = it },
                        label = { Text(selectedTarget.payloadHint) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                val isPinchPose = selectedPose == CustomHandPose.RING_PINCH || selectedPose == CustomHandPose.PINKY_PINCH
                if (!isPinchPose) {
                    Text("Hold Time: ${holdMs}ms", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(
                        value = holdMs.toFloat(),
                        onValueChange = { holdMs = it.toLong() },
                        valueRange = 250f..1500f
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val rule = CustomGestureRule(
                        id = existing?.id ?: "cg_${System.currentTimeMillis()}",
                        name = customName.trim().ifBlank { selectedPose.title },
                        poseKey = selectedPose.key,
                        actionKey = selectedTarget.key,
                        payload = payloadText.trim(),
                        holdMs = holdMs,
                        enabled = existing?.enabled ?: true
                    )
                    onSave(rule)
                },
                enabled = !selectedTarget.needsPayload || payloadText.isNotBlank()
            ) {
                Text("SAVE")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL")
            }
        }
    )
}
