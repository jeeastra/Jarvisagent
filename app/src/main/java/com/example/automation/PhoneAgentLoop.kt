package com.example.automation

import com.example.accessibility.JarvisAccess
import com.example.ai.AiRouter
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.delay
import org.json.JSONObject

class PhoneAgentLoop(private val aiRouter: AiRouter) {

    suspend fun runGoal(
        goal: String,
        maxSteps: Int = 14,
        onStepNote: (String) -> Unit,
        onNeedsRiskConfirmation: suspend (String) -> Boolean
    ): String {
        val access = JarvisAccess.instance
            ?: return "Accessibility service chalu nahi hai. Pehle Settings me Jarvis Accessibility enable karo."

        OrbStateBus.setRunState(JarvisRunState.EXECUTING, "Agent: $goal")
        val history = mutableListOf<String>()

        for (step in 1..maxSteps) {
            val screen = access.refreshScreenTree()
            val visionHint = if (screen.nodes.isEmpty()) {
                com.example.orb.OrbStateBus.setSituation(SituationMood.VISION, detail = "Vision reading screen...")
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

            val prompt = buildString {
                appendLine("You are Jarvis Phone Control Agent. Execute ONE next UI step as strict JSON.")
                appendLine("Goal: $goal")
                appendLine("Current app: ${screen.appLabel} (${screen.packageName}), isHome=${screen.isHomeScreen}")
                appendLine("Previous steps: ${history.takeLast(4).joinToString(" -> ")}")
                appendLine("Screen elements (id | label | flags(c=click,e=edit,s=scroll) | x,y | viewId):")
                appendLine(screen.toPromptTree())
                if (visionHint.isNotBlank()) {
                    appendLine("Vision fallback analysis: $visionHint")
                }
                appendLine()
                appendLine("""Reply JSON ONLY: {"action":"tap|type|scroll|open_app|back|home|wait|done|confirm","id":0,"text":"","nx":0.5,"ny":0.5,"dir":"DOWN","say":"short Hinglish update"}""")
            }

            val raw = aiRouter.generateAgentStep(prompt)
            val json = aiRouter.extractFirstJson(raw)
                ?: return "Screen samajh nahi aayi, ek baar phir try karo."

            val action = json.optString("action", "done").lowercase()
            val id = json.optInt("id", -1)
            val text = json.optString("text", "")
            val nx = json.optDouble("nx", 0.5).toFloat()
            val ny = json.optDouble("ny", 0.5).toFloat()
            val dir = json.optString("dir", "DOWN")
            val say = json.optString("say", "")

            val signature = "$action:$id:$text:$dir"
            if (history.takeLast(2).count { it == signature } >= 2) {
                OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Loop stopped")
                return "Ek hi step bar-bar repeat ho raha tha, safety ke liye rok diya."
            }
            history.add(signature)

            if (say.isNotBlank()) onStepNote(say)

            when (action) {
                "done" -> {
                    OrbStateBus.setSituation(SituationMood.SUCCESS)
                    return say.ifBlank { "Kaam ho gaya!" }
                }
                "confirm" -> {
                    OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Confirm required")
                    val approved = onNeedsRiskConfirmation(say.ifBlank { "Ye risky action confirm karun?" })
                    if (!approved) return "Theek hai, cancel kar diya."
                }
                "open_app" -> {
                    OrbStateBus.setSituation(SituationMood.OPEN_APP)
                    access.launchAppWithFallback(text)
                    access.waitForSettle(1500L)
                }
                "tap" -> {
                    OrbStateBus.setSituation(SituationMood.TAP)
                    if (id >= 0) access.tapNode(id) else access.tapNormalized(nx, ny)
                    access.waitForSettle(1100L)
                }
                "type" -> {
                    OrbStateBus.setSituation(SituationMood.TYPE)
                    // Never auto-type passwords/OTPs
                    if (text.contains("otp", true) || text.contains("password", true)) {
                        return "Security ke liye main OTP ya password type nahi karunga."
                    }
                    if (id >= 0) access.typeIntoNode(id, text) else access.typeByHint("", "", text, nx, ny)
                    delay(350L)
                }
                "scroll" -> {
                    OrbStateBus.setSituation(SituationMood.SCROLL)
                    access.scrollDirection(dir)
                    access.waitForSettle(900L)
                }
                "back" -> {
                    access.globalActionByName("BACK")
                    access.waitForSettle(800L)
                }
                "home" -> {
                    access.globalActionByName("HOME")
                    access.waitForSettle(800L)
                }
                "wait" -> delay(1000L)
            }
        }
        return "Max steps poore ho gaye, ab aage tum check kar lo."
    }
}
