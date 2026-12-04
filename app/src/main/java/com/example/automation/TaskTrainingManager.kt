package com.example.automation

import com.example.accessibility.JarvisAccess
import com.example.data.ActivityLogEntity
import com.example.data.JarvisDao
import com.example.data.TrainedTaskEntity
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class RecordedStep(
    val action: String, // OPEN_APP, TAP, TYPE, SCROLL, BACK, HOME, WAIT
    val packageName: String = "",
    val appLabel: String = "",
    val viewId: String = "",
    val text: String = "",
    val contentDesc: String = "",
    val inputText: String = "",
    val normX: Float = 0.5f,
    val normY: Float = 0.5f,
    val delayAfterMs: Long = 260L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("action", action)
        put("packageName", packageName)
        put("appLabel", appLabel)
        put("viewId", viewId)
        put("text", text)
        put("contentDesc", contentDesc)
        put("inputText", inputText)
        put("normX", normX.toDouble())
        put("normY", normY.toDouble())
        put("delayAfterMs", delayAfterMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): RecordedStep = RecordedStep(
            action = obj.optString("action", "TAP"),
            packageName = obj.optString("packageName", ""),
            appLabel = obj.optString("appLabel", ""),
            viewId = obj.optString("viewId", ""),
            text = obj.optString("text", ""),
            contentDesc = obj.optString("contentDesc", ""),
            inputText = obj.optString("inputText", ""),
            normX = obj.optDouble("normX", 0.5).toFloat(),
            normY = obj.optDouble("normY", 0.5).toFloat(),
            delayAfterMs = obj.optLong("delayAfterMs", 260L)
        )
    }
}

object TaskTrainingManager {
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _recordedSteps = MutableStateFlow<List<RecordedStep>>(emptyList())
    val recordedSteps: StateFlow<List<RecordedStep>> = _recordedSteps.asStateFlow()

    private val _trainingTitleHint = MutableStateFlow("")
    val trainingTitleHint: StateFlow<String> = _trainingTitleHint.asStateFlow()

    fun startTraining(taskNameHint: String = "") {
        _trainingTitleHint.value = taskNameHint.trim()
        _recordedSteps.value = emptyList()
        _isRecording.value = true
        OrbStateBus.setRunState(JarvisRunState.TRAINING, "Watch & Learn active: perform task now")
    }

    fun recordStep(step: RecordedStep) {
        if (!_isRecording.value) return
        _recordedSteps.update { list ->
            val last = list.lastOrNull()
            // Collapse rapid consecutive typing on the same node into the final string
            if (last != null &&
                last.action == "TYPE" &&
                step.action == "TYPE" &&
                last.packageName == step.packageName &&
                last.viewId == step.viewId
            ) {
                list.dropLast(1) + step
            } else if (last != null &&
                last.action == "OPEN_APP" &&
                step.action == "OPEN_APP" &&
                last.packageName == step.packageName
            ) {
                list
            } else if (last != null &&
                last.action == "SCROLL" &&
                step.action == "SCROLL" &&
                last.inputText == step.inputText &&
                list.count { it.action == "SCROLL" } > 2
            ) {
                list
            } else {
                list + step
            }
        }
    }

    suspend fun stopAndSave(
        dao: JarvisDao,
        taskName: String,
        triggerPhrases: String
    ): TrainedTaskEntity? {
        _isRecording.value = false
        val steps = _recordedSteps.value
        if (steps.isEmpty()) {
            OrbStateBus.setRunState(JarvisRunState.IDLE, "No actions recorded")
            return null
        }
        val primaryAppStep = steps.firstOrNull { it.packageName.isNotBlank() }
        val finalName = taskName.ifBlank {
            _trainingTitleHint.value.ifBlank {
                "${primaryAppStep?.appLabel ?: "App"} Task"
            }
        }
        val finalTriggers = triggerPhrases.ifBlank {
            buildList {
                add(finalName.lowercase())
                val appLower = primaryAppStep?.appLabel?.lowercase().orEmpty()
                if (appLower.isNotBlank() && !finalName.lowercase().contains(appLower)) {
                    add("$appLower task")
                }
            }.distinct().joinToString(", ")
        }
        val array = JSONArray().apply { steps.forEach { put(it.toJson()) } }
        val entity = TrainedTaskEntity(
            name = finalName,
            triggerPhrases = finalTriggers,
            targetPackage = primaryAppStep?.packageName.orEmpty(),
            targetAppLabel = primaryAppStep?.appLabel.orEmpty(),
            stepsJson = array.toString(),
            description = "${steps.size} steps on ${primaryAppStep?.appLabel ?: "phone"}"
        )
        val id = dao.insertTrainedTask(entity)
        dao.insertActivityLog(
            ActivityLogEntity(
                category = "TRAIN",
                emoji = "🎓",
                summary = "Learned task: $finalName (${steps.size} steps)",
                details = finalTriggers
            )
        )
        OrbStateBus.setSituation(SituationMood.TRAINING_SAVED, detail = "Learned $finalName")
        return entity.copy(id = id)
    }

    fun cancelTraining() {
        _isRecording.value = false
        _recordedSteps.value = emptyList()
        OrbStateBus.setRunState(JarvisRunState.IDLE)
    }

    fun parseSteps(stepsJson: String): List<RecordedStep> {
        return try {
            val arr = JSONArray(stepsJson)
            List(arr.length()) { idx -> RecordedStep.fromJson(arr.getJSONObject(idx)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseTrainingVoiceCommand(utterance: String, isCurrentlyRecording: Boolean): Pair<Boolean, String>? {
        val text = utterance.trim()
        val lower = text.lowercase()

        val stopTriggers = listOf(
            "train mode off", "training mode off", "train mode band", "training band",
            "normal mode", "seekh liya", "stop training", "save task", "ho gaya save", "done training"
        )
        if (isCurrentlyRecording && stopTriggers.any { lower.contains(it) }) {
            var hint = text
            for (t in stopTriggers) {
                hint = hint.replace(Regex("(?i)${Regex.escape(t)}"), "")
            }
            hint = hint.replace(Regex("(?i)^[:\\s,-]*(karo|kar do|ho gaya|save as|naam)?[:\\s,-]*"), "").trim()
            return false to hint
        }

        val startTriggers = listOf(
            "train mode on", "training mode on", "train mode chalu", "training chalu",
            "seekhna shuru", "naya task seekho", "task train karo", "watch and learn",
            "seekho ye", "learn this task", "sikhao", "train mode"
        )
        val matchedStart = startTriggers.firstOrNull { lower.contains(it) }
        if (matchedStart != null && !lower.contains("off") && !lower.contains("band")) {
            var hint = text
            for (t in startTriggers) {
                hint = hint.replace(Regex("(?i)${Regex.escape(t)}"), "")
            }
            hint = hint.replace(Regex("(?i)^[:\\s,-]*(karo|kar do|on|mode)?[:\\s,-]*"), "").trim()
            return true to hint
        }
        return null
    }

    fun findMatchingTask(utterance: String, tasks: List<TrainedTaskEntity>): TrainedTaskEntity? {
        val norm = utterance.lowercase().trim()
        if (norm.length < 3) return null
        return tasks.firstOrNull { task ->
            val phrases = task.triggerPhrases.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
            phrases.any { phrase -> norm.contains(phrase) || phrase.contains(norm) } ||
                norm.contains(task.name.lowercase())
        }
    }

    suspend fun replayTask(
        task: TrainedTaskEntity,
        dao: JarvisDao,
        onProgress: (String) -> Unit
    ): Pair<Boolean, String> {
        val access = JarvisAccess.instance
            ?: return false to "Accessibility service band hai, Settings me Jarvis Accessibility on karo."
        val steps = parseSteps(task.stepsJson)
        if (steps.isEmpty()) return false to "Is task me koi steps saved nahi hain."

        val startMs = System.currentTimeMillis()
        OrbStateBus.setRunState(JarvisRunState.EXECUTING, "Replaying ${task.name}")

        for ((idx, step) in steps.withIndex()) {
            when (step.action) {
                "OPEN_APP" -> {
                    OrbStateBus.setSituation(SituationMood.OPEN_APP, detail = "Opening ${step.appLabel}")
                    onProgress("Opening ${step.appLabel}...")
                    val target = step.packageName.ifBlank { step.appLabel }
                    if (target.isNotBlank()) {
                        access.launchAppWithFallback(target)
                        access.waitForSettle(1400L)
                    }
                }
                "TAP" -> {
                    OrbStateBus.setSituation(SituationMood.TAP, detail = "Step ${idx + 1}/${steps.size}")
                    val ok = access.tapByHint(step.viewId, step.text, step.contentDesc, step.normX, step.normY)
                    if (!ok) return false to "Step ${idx + 1} (${step.text.ifBlank { step.viewId }}) screen pe nahi mila."
                    access.waitForSettle(900L)
                }
                "TYPE" -> {
                    OrbStateBus.setSituation(SituationMood.TYPE, detail = "Typing ${step.inputText.take(16)}")
                    val ok = access.typeByHint(step.viewId, step.text, step.inputText, step.normX, step.normY)
                    if (!ok) return false to "Type field step ${idx + 1} nahi mila."
                    delay(220L)
                }
                "SCROLL" -> {
                    OrbStateBus.setSituation(SituationMood.SCROLL, detail = "Scrolling ${step.inputText}")
                    access.scrollDirection(step.inputText.ifBlank { "DOWN" })
                    access.waitForSettle(800L)
                }
                "BACK" -> {
                    access.globalActionByName("BACK")
                    access.waitForSettle(700L)
                }
                "HOME" -> {
                    access.globalActionByName("HOME")
                    access.waitForSettle(700L)
                }
            }
        }

        val elapsed = System.currentTimeMillis() - startMs
        val newCount = task.runCount + 1
        val newAvg = if (task.avgDurationMs == 0L) elapsed else ((task.avgDurationMs * task.runCount) + elapsed) / newCount
        dao.updateTrainedTask(task.copy(runCount = newCount, avgDurationMs = newAvg))
        dao.insertActivityLog(
            ActivityLogEntity(
                category = "TRAIN",
                emoji = "⚡",
                summary = "Fast replay: ${task.name} in ${elapsed}ms"
            )
        )
        OrbStateBus.setSituation(SituationMood.SUCCESS, detail = "Done in ${elapsed}ms")
        return true to "${task.name} ${elapsed}ms me complete ho gaya!"
    }
}
