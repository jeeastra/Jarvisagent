package com.example.automation

import android.content.Context
import com.example.accessibility.JarvisAccess
import com.example.ai.AiRouter
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class PhoneAgentLoop(
    private val context: Context,
    private val aiRouter: AiRouter
) {

    suspend fun runGoal(
        goal: String,
        maxSteps: Int = 14,
        onStepNote: (String) -> Unit,
        onNeedsRiskConfirmation: suspend (String) -> Boolean
    ): String = withContext(Dispatchers.IO) {
        val access = JarvisAccess.instance
            ?: return@withContext JarvisAccess.diagnoseUnavailable(context)

        JarvisAccess.isAgentLoopActive = true
        try {
        OrbStateBus.setRunState(JarvisRunState.EXECUTING, "Agent: $goal")
        val history = mutableListOf<String>()
        var succeededActionCount = 0
        var rejectedEarlyDoneCount = 0
        var lastScreenLabel = "Unknown"

        for (step in 1..maxSteps) {
            val screen = access.refreshScreenTree()
            if (screen.appLabel.isNotBlank()) lastScreenLabel = screen.appLabel
            val visionHint = if (screen.nodes.isEmpty()) {
                OrbStateBus.setSituation(SituationMood.VISION, detail = "Vision reading screen...")
                val bmp = access.captureScreenBitmap()
                if (bmp != null) {
                    runCatching {
                        aiRouter.generateVisionAnalysis(
                            "Describe interactive buttons/inputs with approximate normalized (nx, ny) coordinates from 0.0 to 1.0 for goal: $goal",
                            bmp
                        )
                    }.getOrDefault("")
                } else ""
            } else ""

            val inSelfApp = screen.packageName == access.packageName
            val prompt = buildString {
                appendLine("You are SAIM Phone Control Agent. Execute ONE next UI step as strict JSON.")
                appendLine("Goal: $goal")
                appendLine("Current app: ${screen.appLabel} (${screen.packageName}), isHome=${screen.isHomeScreen}, inSaimSelf=$inSelfApp")
                if (inSelfApp) {
                    appendLine("IMPORTANT: SAIM app is currently open on screen. If the goal needs another app, call open_app or home FIRST before tapping anything.")
                }
                appendLine("Executed successful actions so far: $succeededActionCount")
                if (history.isNotEmpty()) {
                    appendLine("Previous steps & REAL outcomes:\n${history.takeLast(5).joinToString("\n")}")
                }
                appendLine("Screen elements (id | label | flags(c=click,e=edit,s=scroll) | x,y | viewId):")
                appendLine(screen.toPromptTree())
                if (visionHint.isNotBlank()) {
                    appendLine("Vision fallback analysis: $visionHint")
                }
                appendLine()
                appendLine("STRICT RULES:")
                appendLine("1. NEVER return action='done' unless you actually observed the goal completed on screen.")
                appendLine("2. NEVER say 'refresh screen' or pretend an action succeeded if previous step shows FAILED.")
                appendLine("3. For 'type', pass submit=true for search bars, OR check the next screen tree after typing in WhatsApp/Telegram/Instagram and tap the 'Send'/'भेजें' button (Enter key adds newline in chat apps).")
                appendLine("4. If the goal is impossible or blocked after retrying, return action='fail' with an honest Hinglish reason in 'say'.")
                appendLine("""Reply JSON ONLY: {"action":"tap|type|scroll|open_app|back|home|recents|notifications|quick_settings|wait|done|fail|confirm","id":0,"text":"","nx":0.5,"ny":0.5,"dir":"DOWN","submit":false,"say":"short honest Hinglish update"}""")
            }

            val raw = aiRouter.generateAgentStep(prompt)
            val json = aiRouter.extractFirstJson(raw)
                ?: return@withContext "Screen का layout समझ नहीं आया, कृपया एक बार फिर बोलिए।"

            val action = json.optString("action", "fail").lowercase().trim()
            val id = json.optInt("id", -1)
            val text = json.optString("text", "").trim()
            val nx = json.optDouble("nx", 0.5).toFloat()
            val ny = json.optDouble("ny", 0.5).toFloat()
            val dir = json.optString("dir", "DOWN")
            val submit = json.optBoolean("submit", false)
            val say = json.optString("say", "").trim()

            val signature = "$action:$id:$text:$dir"
            if (history.takeLast(2).count { it.startsWith("step ") && it.contains(signature) } >= 2) {
                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Loop stopped")
                return@withContext "एक ही step बार-बार repeat हो रहा था, इसलिए मैंने सुरक्षा के लिए रोक दिया।"
            }

            when (action) {
                "done" -> {
                    if (succeededActionCount == 0) {
                        rejectedEarlyDoneCount++
                        if (rejectedEarlyDoneCount >= 2) {
                            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "No action run")
                            return@withContext "Screen ($lastScreenLabel) पर '$goal' के लिए सही option या button नहीं मिल पाया। कृपया target screen खोलकर दोबारा बोलें।"
                        }
                        history.add("step $step: done -> REJECTED (0 actions executed so far; actually use open_app/tap/type/scroll or return fail)")
                        continue
                    }
                    OrbStateBus.setSituation(SituationMood.SUCCESS)
                    return@withContext say.ifBlank { "काम पूरा हो गया।" }
                }
                "fail" -> {
                    OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Could not complete")
                    return@withContext say.ifBlank { "Screen पर यह action पूरा नहीं हो पाया।" }
                }
                "confirm" -> {
                    OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Confirm required")
                    val approved = onNeedsRiskConfirmation(say.ifBlank { "क्या मैं यह action confirm करूँ?" })
                    if (!approved) return@withContext "ठीक है, यह action cancel कर दिया है।"
                    history.add("step $step: confirm($signature) -> OK (approved)")
                }
                "open_app" -> {
                    OrbStateBus.setSituation(SituationMood.OPEN_APP)
                    val appTarget = text.ifBlank { goal }
                    if (say.isNotBlank()) onStepNote(say)
                    val ok = access.launchAppWithFallback(appTarget)
                    val after = access.waitForSettle(1400L)
                    if (ok) {
                        succeededActionCount++
                        history.add("step $step: $signature -> OK (now in ${after.appLabel})")
                    } else {
                        history.add("step $step: $signature -> FAILED (app '$appTarget' could not open, still in ${after.appLabel})")
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "App launch retry")
                    }
                }
                "tap" -> {
                    OrbStateBus.setSituation(SituationMood.TAP)
                    if (say.isNotBlank()) onStepNote(say)
                    val ok = if (id >= 0) access.tapNode(id) else access.tapNormalized(nx, ny)
                    val after = access.waitForSettle(1000L)
                    if (ok) {
                        succeededActionCount++
                        history.add("step $step: $signature -> OK (screen=${after.appLabel})")
                    } else {
                        history.add("step $step: $signature -> FAILED (tap did not succeed, try another id or nx,ny)")
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Tap retry")
                    }
                }
                "type" -> {
                    OrbStateBus.setSituation(SituationMood.TYPE)
                    if (text.contains("otp", true) || text.contains("password", true)) {
                        return@withContext "सुरक्षा के लिए मैं OTP या password खुद से type नहीं करूँगा।"
                    }
                    if (say.isNotBlank()) onStepNote(say)
                    val ok = if (id >= 0) {
                        access.typeIntoNode(id, text, submit = submit)
                    } else {
                        access.typeByHint("", "", text, nx, ny, submit = submit)
                    }
                    delay(350L)
                    val afterType = access.refreshScreenTree()
                    if (ok) {
                        succeededActionCount++
                        history.add("step $step: $signature -> OK (screen=${afterType.appLabel}, nodes=${afterType.nodes.size})")
                    } else {
                        history.add("step $step: $signature -> FAILED (no editable field accepted text; tap input box first)")
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Input retry")
                    }
                }
                "scroll" -> {
                    OrbStateBus.setSituation(SituationMood.SCROLL)
                    if (say.isNotBlank()) onStepNote(say)
                    val ok = access.scrollDirection(dir)
                    access.waitForSettle(850L)
                    if (ok) {
                        succeededActionCount++
                        history.add("step $step: $signature -> OK")
                    } else {
                        history.add("step $step: $signature -> FAILED (scroll gesture cancelled)")
                    }
                }
                "back" -> {
                    val ok = access.globalActionByName("BACK")
                    access.waitForSettle(750L)
                    if (ok) succeededActionCount++
                    history.add("step $step: $signature -> ${if (ok) "OK" else "FAILED"}")
                }
                "home" -> {
                    val ok = access.globalActionByName("HOME")
                    access.waitForSettle(750L)
                    if (ok) succeededActionCount++
                    history.add("step $step: $signature -> ${if (ok) "OK" else "FAILED"}")
                }
                "recents" -> {
                    val ok = access.globalActionByName("RECENTS")
                    access.waitForSettle(750L)
                    if (ok) succeededActionCount++
                    history.add("step $step: $signature -> ${if (ok) "OK" else "FAILED"}")
                }
                "notifications" -> {
                    val ok = access.globalActionByName("NOTIFICATIONS")
                    access.waitForSettle(750L)
                    if (ok) succeededActionCount++
                    history.add("step $step: $signature -> ${if (ok) "OK" else "FAILED"}")
                }
                "quick_settings" -> {
                    val ok = access.globalActionByName("QUICK_SETTINGS")
                    access.waitForSettle(750L)
                    if (ok) succeededActionCount++
                    history.add("step $step: $signature -> ${if (ok) "OK" else "FAILED"}")
                }
                "wait" -> {
                    delay(1000L)
                    history.add("step $step: wait -> OK")
                }
                else -> {
                    history.add("step $step: unknown($action) -> FAILED")
                }
            }
        }
        return@withContext if (succeededActionCount > 0) {
            "मैंने $succeededActionCount steps run किए, लेकिन पूरा task finish होने से पहले max steps पूरे हो गए — कृपया screen check कर लें।"
        } else {
            val currentAvail = JarvisAccess.instance
            if (currentAvail == null) {
                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Accessibility disconnected")
                JarvisAccess.diagnoseUnavailable(context)
            } else {
                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Target not found")
                val reason = history.lastOrNull()?.substringAfter("-> ")?.take(90).orEmpty()
                if (reason.isNotBlank()) {
                    "Screen ($lastScreenLabel) पर यह task पूरा नहीं हो पाया ($reason)।"
                } else {
                    "Screen ($lastScreenLabel) पर यह action पूरा नहीं हो पाया। कृपया target app या screen खोलकर बोलें।"
                }
            }
        }
        } finally {
            JarvisAccess.isAgentLoopActive = false
        }
    }
}
