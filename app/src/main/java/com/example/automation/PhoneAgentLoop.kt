package com.example.automation

import android.content.Context
import com.example.accessibility.JarvisAccess
import com.example.ai.AiRouter
import com.example.data.JarvisRuntimeConfig
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class AgentStepRecord(
    val action: String,
    val targetKey: String,
    val hashBefore: Int,
    val hashAfter: Int,
    val succeeded: Boolean
)

class PhoneAgentLoop(
    private val context: Context,
    private val aiRouter: AiRouter
) {

    suspend fun runGoal(
        goal: String,
        maxSteps: Int = 14,
        learnedRules: List<String> = emptyList(),
        runtimeConfig: JarvisRuntimeConfig = JarvisRuntimeConfig(),
        installedApps: List<InstalledControlApp> = emptyList(),
        onStepNote: (String) -> Unit,
        onNeedsRiskConfirmation: suspend (String) -> Boolean,
        onAppControlBlocked: (String, String, AppControlCategory) -> Unit = { _, _, _ -> }
    ): String = withContext(Dispatchers.IO) {
        val access = JarvisAccess.ensureConnected(context)
            ?: return@withContext JarvisAccess.diagnoseUnavailable(context)

        val appsCatalog = installedApps.ifEmpty { AppControlRegistry.loadInstalledLaunchableApps(context) }

        // Pre-flight check if user goal explicitly targets a specific app that is unchecked in App Control
        val goalTargetApp = AppControlRegistry.detectTargetAppInCommand(goal, appsCatalog)
        if (goalTargetApp != null && !AppControlRegistry.isPackageAllowed(
                packageName = goalTargetApp.packageName,
                category = goalTargetApp.category,
                cfg = runtimeConfig,
                selfPackageName = context.packageName
            )
        ) {
            onAppControlBlocked(goalTargetApp.label, goalTargetApp.packageName, goalTargetApp.category)
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Check ${goalTargetApp.label} in App Control")
            return@withContext "${goalTargetApp.label} (${goalTargetApp.category.title}) अभी App Control checklist में checked नहीं है। मैंने App Control list खोल दी है — वहाँ '${goalTargetApp.label}' या '${goalTargetApp.category.title}' check कर दें, फिर मैं इसे control करूँगा।"
        }

        val quietSteps = learnedRules.any { r ->
            val l = r.lowercase()
            (l.contains("step") || l.contains("beech me") || l.contains("control")) &&
                (l.contains("mat bol") || l.contains("nahi bol") || l.contains("silent") || l.contains("chup"))
        }

        JarvisAccess.isAgentLoopActive = true
        try {
            OrbStateBus.setRunState(JarvisRunState.EXECUTING, "Agent: $goal")
            val history = mutableListOf<String>()
            val stepRecords = mutableListOf<AgentStepRecord>()
            var succeededActionCount = 0
            var rejectedEarlyDoneCount = 0
            var lastScreenLabel = "Unknown"

            for (step in 1..maxSteps) {
                val screen = access.refreshScreenTree()
                if (screen.appLabel.isNotBlank()) lastScreenLabel = screen.appLabel
                val inSelfApp = screen.packageName == access.packageName

                // Enforce per-app / per-category checkbox consent on third-party foreground apps
                val foregroundProfile = if (!inSelfApp && screen.packageName.isNotBlank() && !JarvisAccess.isSystemNeutralPackage(screen.packageName)) {
                    val resolved = AppControlRegistry.resolveAppForPackage(context, screen.packageName, appsCatalog)
                    val allowed = AppControlRegistry.isPackageAllowed(
                        packageName = resolved.packageName,
                        category = resolved.category,
                        cfg = runtimeConfig,
                        selfPackageName = context.packageName
                    )
                    if (!allowed && goalTargetApp == null && succeededActionCount > 0) {
                        onAppControlBlocked(resolved.label, resolved.packageName, resolved.category)
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Check ${resolved.label}")
                        return@withContext "${resolved.label} (${resolved.category.title}) अभी App Control में checked नहीं है। इसे या इसके app type को check करने के बाद बोलें।"
                    }
                    if (allowed) {
                        AppControlRegistry.buildAgentPlaybookPrompt(resolved.packageName, resolved.label, resolved.category)
                    } else ""
                } else ""

                val targetHintProfile = if (foregroundProfile.isBlank() && goalTargetApp != null) {
                    AppControlRegistry.buildAgentPlaybookPrompt(goalTargetApp.packageName, goalTargetApp.label, goalTargetApp.category)
                } else ""

                val sparseInteractiveTree = !screen.isHomeScreen &&
                    !inSelfApp &&
                    screen.nodes.count { it.clickable || it.editable } <= 3
                val visionHint = if (screen.nodes.isEmpty() || sparseInteractiveTree) {
                    OrbStateBus.setSituation(SituationMood.VISION, detail = "Vision reading screen...")
                    val bmp = access.captureScreenBitmap()
                    if (bmp != null) {
                        try {
                            runCatching {
                                aiRouter.generateVisionAnalysis(
                                    "Describe interactive buttons/inputs with approximate normalized (nx, ny) coordinates from 0.0 to 1.0 for goal: $goal",
                                    bmp
                                )
                            }.getOrDefault("")
                        } finally {
                            if (!bmp.isRecycled) runCatching { bmp.recycle() }
                        }
                    } else ""
                } else ""

                val prompt = buildString {
                    appendLine("You are SAIM Phone Control Agent. Execute ONE next UI step as strict JSON.")
                    appendLine("Goal: $goal")
                    if (foregroundProfile.isNotBlank()) {
                        appendLine(foregroundProfile)
                    } else if (targetHintProfile.isNotBlank()) {
                        appendLine(targetHintProfile)
                    }
                    if (learnedRules.isNotEmpty()) {
                        appendLine("USER-TAUGHT RULES (MUST OBEY):")
                        learnedRules.take(8).forEachIndexed { idx, r ->
                            appendLine("R${idx + 1}. $r")
                        }
                    }
                    appendLine("Current app: ${screen.appLabel} (${screen.packageName}), isHome=${screen.isHomeScreen}, inSaimSelf=$inSelfApp, screenHash=${screen.screenHash}")
                    if (inSelfApp) {
                        appendLine("IMPORTANT: SAIM app is currently open on screen. If the goal needs another app, call open_app or home FIRST before tapping anything.")
                    }
                    appendLine("Executed successful actions so far: $succeededActionCount")
                    if (history.isNotEmpty()) {
                        appendLine("Previous steps & REAL outcomes:\n${history.takeLast(6).joinToString("\n")}")
                    }
                    appendLine("Screen elements (id | label [typed=...] | flags(c=click,e=edit,s=scroll,f=focused,chk=ON/OFF,sel,dis) | x,y | viewId):")
                    appendLine(screen.toPromptTree())
                    if (visionHint.isNotBlank()) {
                        appendLine("Vision fallback analysis: $visionHint")
                    }
                    appendLine()
                    appendLine("STRICT RULES:")
                    appendLine("1. NEVER return action='done' unless you actually observed the goal completed on screen (or read the requested messages/info on screen in 'say').")
                    appendLine("2. NEVER pretend an action succeeded if previous step shows FAILED or no screen change.")
                    appendLine("3. Check 'chk=ON'/'chk=OFF' BEFORE toggling any Switch/CheckBox! If it is already in the desired state (e.g. already chk=ON when user asked ON), do NOT toggle it again.")
                    appendLine("4. Typing rule: for in-app live search bars (WhatsApp, Instagram, Telegram, Contacts, Settings), use submit=false because results filter live as you type; use submit=true only for web browsers or YouTube search. Look at 'f' (focused) and '[typed=...]' — if the query is ALREADY typed inside the box, do NOT type it again or close search; tap the matching result row!")
                    appendLine("5. ANTI-LOOP / CONTINUITY RULE: NEVER press 'back', tap Clear/Close, or call 'open_app' if the target app, search bar, or target chat is ALREADY open on screen. Always move forward from the current screen.")
                    appendLine("6. If typing inside a chat (WhatsApp/Telegram/Instagram), check the screen after typing and tap the Send button (Enter key adds newline).")
                    appendLine("7. If the goal is impossible or blocked after trying, return action='fail' with an honest Hinglish reason in 'say'.")
                    appendLine("""Reply JSON ONLY: {"action":"tap|type|scroll|open_app|back|home|recents|notifications|quick_settings|wait|done|fail|confirm","id":0,"text":"","nx":0.5,"ny":0.5,"dir":"DOWN","submit":false,"say":"short honest Hinglish update"}""")
                }

                val raw = try {
                    aiRouter.generateAgentStep(prompt)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    OrbStateBus.setSituation(SituationMood.CAUTION, detail = "AI provider error")
                    return@withContext "AI step planning fail hui: ${e.localizedMessage ?: "AI Provider key ya network check karein."}"
                }
                val json = aiRouter.extractFirstJson(raw)
                    ?: return@withContext "Screen का layout समझ नहीं आया, कृपया एक बार फिर बोलिए।"

                val rawAction = json.optString("action", "fail").lowercase().trim()
                val action = normalizeAgentAction(rawAction)
                val id = json.optInt("id", -1)
                val text = json.optString("text", "").trim()
                    .ifBlank { json.optString("target", "").trim() }
                    .ifBlank { json.optString("query", "").trim() }
                val nxRaw = when {
                    json.has("nx") -> json.optDouble("nx", 0.5).toFloat()
                    json.has("x") -> json.optDouble("x", 0.5).toFloat()
                    else -> 0.5f
                }
                val nyRaw = when {
                    json.has("ny") -> json.optDouble("ny", 0.5).toFloat()
                    json.has("y") -> json.optDouble("y", 0.5).toFloat()
                    else -> 0.5f
                }
                val nx = if (nxRaw > 1.0f) 0.5f else nxRaw.coerceIn(0.02f, 0.98f)
                val ny = if (nyRaw > 1.0f) 0.5f else nyRaw.coerceIn(0.02f, 0.98f)
                val dir = json.optString("dir", "")
                    .ifBlank { json.optString("direction", "") }
                    .ifBlank { "DOWN" }
                val submit = json.optBoolean("submit", false)
                val say = json.optString("say", "").trim()

                val targetNode = if (id >= 0) screen.nodes.getOrNull(id) else null
                val targetLabel = targetNode?.label?.take(32).orEmpty()
                val targetKey = buildTargetKey(action, id, targetLabel, text, dir, nx, ny)
                val signature = "$action:$id:$text:$dir"

                if (action !in setOf("done", "fail", "confirm", "wait")) {
                    val loopReason = detectLoopCycle(stepRecords, action, targetKey, screen.screenHash)
                    if (loopReason != null) {
                        OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Loop stopped")
                        return@withContext loopReason
                    }
                }

                when (action) {
                    "done" -> {
                        if (succeededActionCount == 0 && !goal.contains("padh", true) && !goal.contains("read", true)) {
                            rejectedEarlyDoneCount++
                            if (rejectedEarlyDoneCount >= 2) {
                                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "No action run")
                                return@withContext "Screen ($lastScreenLabel) पर '$goal' के लिए सही option या button नहीं मिल पाया। कृपया target screen खोलकर दोबारा बोलें।"
                            }
                            history.add("step $step: done -> REJECTED (0 actions executed so far; use open_app/tap/type/scroll or return fail)")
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
                        val appTarget = text.ifBlank { goal }
                        val resolvedOpenApp = AppControlRegistry.detectTargetAppInCommand(appTarget, appsCatalog)
                        if (resolvedOpenApp != null && !AppControlRegistry.isPackageAllowed(
                                packageName = resolvedOpenApp.packageName,
                                category = resolvedOpenApp.category,
                                cfg = runtimeConfig,
                                selfPackageName = context.packageName
                            )
                        ) {
                            onAppControlBlocked(resolvedOpenApp.label, resolvedOpenApp.packageName, resolvedOpenApp.category)
                            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Check ${resolvedOpenApp.label}")
                            return@withContext "${resolvedOpenApp.label} (${resolvedOpenApp.category.title}) अभी App Control checklist में checked नहीं है। वहाँ check करने के बाद बोलें!"
                        }
                        val resolvedPkg = JarvisAccess.resolveKnownPackage(appTarget)
                        val alreadyInTargetApp = !screen.isHomeScreen && screen.packageName.isNotBlank() && (
                            (resolvedPkg != null && screen.packageName == resolvedPkg) ||
                                screen.appLabel.equals(appTarget.trim(), ignoreCase = true)
                            )
                        if (alreadyInTargetApp) {
                            stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, screen.screenHash, false))
                            history.add("step $step: open_app($appTarget) -> SKIPPED (${screen.appLabel} is ALREADY open on screen; do NOT call open_app again — tap/type directly here!)")
                            continue
                        }
                        OrbStateBus.setSituation(SituationMood.OPEN_APP)
                        if (!quietSteps && say.isNotBlank()) onStepNote(say)
                        val ok = access.launchAppWithFallback(appTarget)
                        val after = access.waitForSettle(1500L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) {
                            succeededActionCount++
                            history.add("step $step: open_app($appTarget) -> OK (now in ${after.appLabel})")
                        } else {
                            history.add("step $step: open_app($appTarget) -> FAILED (could not open, still in ${after.appLabel})")
                            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "App launch retry")
                        }
                    }
                    "tap" -> {
                        OrbStateBus.setSituation(SituationMood.TAP)
                        if (!quietSteps && say.isNotBlank()) onStepNote(say)
                        var ok = when {
                            rawAction == "click_coords" || rawAction == "tap_coords" -> access.clickCoords(nxRaw, nyRaw)
                            rawAction == "click_text" || rawAction == "tap_text" -> access.clickText(text, nx, ny)
                            id >= 0 -> access.tapNode(id)
                            text.isNotBlank() -> access.clickText(text, nx, ny)
                            else -> access.clickCoords(nxRaw, nyRaw)
                        }
                        var after = access.waitForSettle(950L, beforeHash = screen.screenHash)
                        var changed = after.screenHash != screen.screenHash
                        // Many Compose/custom/WebView buttons report ACTION_CLICK=true without firing; retry with physical gesture tap
                        if (id >= 0 && !changed && targetNode != null) {
                            val gestureOk = access.tapNormalized(targetNode.normX, targetNode.normY)
                            after = access.waitForSettle(950L, beforeHash = screen.screenHash)
                            changed = after.screenHash != screen.screenHash
                            if (changed || gestureOk) ok = gestureOk || ok
                        }
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        val desc = targetLabel.ifBlank { text.take(28) }.ifBlank { "id=$id" }
                        if (ok) {
                            succeededActionCount++
                            val changeNote = if (changed) "screen changed" else "screen unchanged — tap a specific child row or use (nx,ny)"
                            history.add("step $step: tap($desc) -> OK ($changeNote, app=${after.appLabel})")
                        } else {
                            history.add("step $step: tap($desc) -> FAILED (tap did not succeed, try another element)")
                            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Tap retry")
                        }
                    }
                    "type" -> {
                        OrbStateBus.setSituation(SituationMood.TYPE)
                        if (text.contains("otp", true) || text.contains("password", true)) {
                            return@withContext "सुरक्षा के लिए मैं OTP या password खुद से type नहीं करूँगा।"
                        }
                        if (!quietSteps && say.isNotBlank()) onStepNote(say)
                        val ok = if (id >= 0) {
                            access.typeIntoNode(id, text, submit = submit)
                        } else {
                            access.typeByHint("", "", text, nx, ny, submit = submit)
                        }
                        delay(450L)
                        val afterType = access.waitForSettle(1050L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, afterType.screenHash, ok))
                        if (ok) {
                            succeededActionCount++
                            history.add("step $step: type('$text' submit=$submit) -> OK (now tap result row or Send button, do NOT re-type or go back)")
                        } else {
                            history.add("step $step: type('$text') -> FAILED (tap the editable input field first)")
                            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Input retry")
                        }
                    }
                    "scroll" -> {
                        OrbStateBus.setSituation(SituationMood.SCROLL)
                        if (!quietSteps && say.isNotBlank()) onStepNote(say)
                        val ok = access.scrollDirection(dir)
                        val after = access.waitForSettle(950L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) {
                            succeededActionCount++
                            history.add("step $step: scroll($dir) -> OK (changed=${after.screenHash != screen.screenHash})")
                        } else {
                            history.add("step $step: scroll($dir) -> FAILED (scroll gesture cancelled)")
                        }
                    }
                    "back" -> {
                        val prevRecord = stepRecords.lastOrNull()
                        val ok = access.globalActionByName("BACK")
                        val after = access.waitForSettle(950L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) succeededActionCount++
                        val undoWarning = if (prevRecord != null && after.screenHash == prevRecord.hashBefore) {
                            " WARNING: you just undid '${prevRecord.action}' back to the same screen; DO NOT repeat that action again!"
                        } else ""
                        history.add("step $step: back -> ${if (ok) "OK" else "FAILED"} (app=${after.appLabel}).$undoWarning")
                    }
                    "home" -> {
                        val ok = access.globalActionByName("HOME")
                        val after = access.waitForSettle(950L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) succeededActionCount++
                        history.add("step $step: home -> ${if (ok) "OK" else "FAILED"}")
                    }
                    "recents" -> {
                        val ok = access.globalActionByName("RECENTS")
                        val after = access.waitForSettle(850L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) succeededActionCount++
                        history.add("step $step: recents -> ${if (ok) "OK" else "FAILED"}")
                    }
                    "notifications" -> {
                        val ok = access.globalActionByName("NOTIFICATIONS")
                        val after = access.waitForSettle(850L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) succeededActionCount++
                        history.add("step $step: notifications -> ${if (ok) "OK" else "FAILED"}")
                    }
                    "quick_settings" -> {
                        val ok = access.globalActionByName("QUICK_SETTINGS")
                        val after = access.waitForSettle(850L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, ok))
                        if (ok) succeededActionCount++
                        history.add("step $step: quick_settings -> ${if (ok) "OK" else "FAILED"}")
                    }
                    "global" -> {
                        val globalName = json.optString("global", "")
                            .ifBlank { text }
                            .ifBlank { json.optString("action_name", "") }
                            .uppercase()
                            .trim()
                        val ok = access.globalActionByName(globalName)
                        val after = access.waitForSettle(900L, beforeHash = screen.screenHash)
                        stepRecords.add(AgentStepRecord(action, "$action:$globalName", screen.screenHash, after.screenHash, ok))
                        if (ok) succeededActionCount++
                        history.add("step $step: global($globalName) -> ${if (ok) "OK" else "FAILED"}")
                    }
                    "wait" -> {
                        delay(1000L)
                        val after = access.refreshScreenTree()
                        stepRecords.add(AgentStepRecord(action, targetKey, screen.screenHash, after.screenHash, true))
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

    companion object {
        fun normalizeAgentAction(rawAction: String): String {
            return when (rawAction.lowercase().trim()) {
                "click_text", "tap_text", "click_coords", "tap_coords", "click" -> "tap"
                "type_text", "input_text", "set_text" -> "type"
                "open", "launch_app", "open_app" -> "open_app"
                "global_action", "global" -> "global"
                else -> rawAction.lowercase().trim()
            }
        }

        fun buildTargetKey(
            action: String,
            id: Int,
            targetLabel: String,
            text: String,
            dir: String,
            nx: Float,
            ny: Float
        ): String {
            return when (action) {
                "tap" -> "tap:${targetLabel.lowercase().ifBlank { text.lowercase() }.ifBlank { "id$id@${(nx * 10).toInt()},${(ny * 10).toInt()}" }}"
                "type" -> "type:${text.lowercase()}"
                "scroll" -> "scroll:${dir.uppercase()}"
                "open_app" -> "open_app:${text.lowercase()}"
                else -> action
            }
        }

        /**
         * Detects both direct repeats (A -> A) and 2-step / 3-step ping-pong cycles
         * (e.g., Search -> Back -> Search -> Back, or Open Chat -> Back -> Open Chat).
         */
        fun detectLoopCycle(
            history: List<AgentStepRecord>,
            candidateAction: String,
            candidateTargetKey: String,
            currentHash: Int
        ): String? {
            if (history.size < 2) return null

            // 1. Immediate repeat on the exact same screen hash (no progress made twice in a row)
            val last1 = history.last()
            val last2 = history[history.size - 2]
            if (last1.targetKey == candidateTargetKey &&
                last2.targetKey == candidateTargetKey &&
                last1.hashBefore == currentHash &&
                candidateAction != "scroll"
            ) {
                return "एक ही step बार-बार repeat हो रहा था, इसलिए मैंने उसे रोक दिया।"
            }

            // 2. Period-2 ping-pong cycle: [..., A, B, A] and candidate == B (or same targetKey on same hash twice)
            if (history.size >= 3) {
                val a = history[history.size - 3]
                val b = history[history.size - 2]
                val c = history[history.size - 1]
                if (a.targetKey == c.targetKey &&
                    b.targetKey == candidateTargetKey &&
                    a.targetKey != b.targetKey &&
                    a.hashBefore == c.hashBefore
                ) {
                    return "Action और screen बार-बार वापस एक ही cycle ($candidateTargetKey) में घूम रहे थे, इसलिए मैंने सुरक्षा के लिए रोक दिया।"
                }
            }

            // 3. Period-3 cycle: [..., A, B, C, A, B] and candidate == C
            if (history.size >= 5) {
                val n = history.size
                if (history[n - 5].targetKey == history[n - 2].targetKey &&
                    history[n - 4].targetKey == history[n - 1].targetKey &&
                    history[n - 3].targetKey == candidateTargetKey
                ) {
                    return "Screen पर वही sequence बार-बार repeat हो रहा था, इसलिए मैंने रोक दिया।"
                }
            }

            // 4. Same exact (targetKey + hashBefore) executed 2+ times already in non-scroll steps
            if (candidateAction != "scroll") {
                val sameStateCount = history.count { it.targetKey == candidateTargetKey && it.hashBefore == currentHash }
                if (sameStateCount >= 2) {
                    return "उसी screen पर वही action पहले ही try हो चुका था, इसलिए loop रोक दिया।"
                }
            }

            return null
        }
    }
}

