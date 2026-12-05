package com.example.ai

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import android.provider.Settings
import android.view.KeyEvent
import com.example.accessibility.JarvisAccess
import com.example.automation.TaskTrainingManager
import com.example.data.JarvisConfigStore
import com.example.data.JarvisDao
import com.example.features.DeviceToolsHelper
import com.example.notifications.JarvisNotif
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface FastIntentResult {
    data class Handled(
        val spokenReply: String,
        val mood: SituationMood
    ) : FastIntentResult

    data class StartTraining(val taskHint: String) : FastIntentResult
    data class StopAndSaveTraining(val taskNameHint: String = "") : FastIntentResult
    data class TeachSpeakingStyle(
        val presetKey: String?,
        val customRule: String,
        val isReset: Boolean = false
    ) : FastIntentResult
    data class SetLimitsVoice(
        val dailyLimitMin: Int? = null,
        val instaLimitMin: Int? = null,
        val quietStartHour: Int? = null,
        val quietEndHour: Int? = null,
        val queryOnly: Boolean = false
    ) : FastIntentResult
    data class AddVoiceReminder(val title: String, val minutesFromNow: Int) : FastIntentResult
    data class AddVoiceTodo(val title: String) : FastIntentResult
    data object ListVoiceTodosAndReminders : FastIntentResult
    data class ReplayTrainedTask(val taskId: Long) : FastIntentResult
    data object TriggerSos : FastIntentResult
    data object NotMatched : FastIntentResult
}

class FastIntentRouter(
    private val context: Context,
    private val configStore: JarvisConfigStore,
    private val dao: JarvisDao,
    private val deviceTools: DeviceToolsHelper = DeviceToolsHelper(context)
) {
    suspend fun tryHandle(rawText: String): FastIntentResult {
        val text = rawText.trim()
        val lower = text.lowercase()

        // 1. SOS Emergency
        if (lower == "sos" || lower.contains("bachao") || lower.contains("emergency help")) {
            return FastIntentResult.TriggerSos
        }

        // 2. Teach-by-Watching Training Controls ("train mode on" / "train mode off" / "normal mode" / "seekh liya")
        TaskTrainingManager.parseTrainingVoiceCommand(text, TaskTrainingManager.isRecording.value)?.let { (isStart, hint) ->
            return if (isStart) {
                FastIntentResult.StartTraining(hint)
            } else {
                FastIntentResult.StopAndSaveTraining(hint)
            }
        }

        // 2b. Voice Language / Speaking Style control
        parseSpeakingStyleVoiceCommand(text)?.let { return it }

        // 2c. Voice Limits & Quiet Hours control
        parseLimitsVoiceCommand(text)?.let { return it }

        // 2d. Voice To-Do & Reminders control
        parseTodoOrReminderVoiceCommand(text)?.let { return it }

        // 3. Check Learned Trained Tasks FIRST (ultra-fast zero-LLM replay!)
        val trainedTasks = dao.getAllTrainedTasks()
        val matchedTask = TaskTrainingManager.findMatchingTask(lower, trainedTasks)
        if (matchedTask != null) {
            return FastIntentResult.ReplayTrainedTask(matchedTask.id)
        }

        // 4. Live screen / current app query (never guess)
        if (lower.containsAny("kaun sa app khula", "kis app me hoon", "which app is open", "home screen pe hoon", "screen pe kya hai")) {
            val state = JarvisAccess.liveState.value
            val reply = when {
                state.isHomeScreen -> "अभी तुम home screen पर हो।"
                state.appLabel.isNotBlank() && state.appLabel != "Unknown" -> "अभी ${state.appLabel} खुला हुआ है।"
                else -> "Screen का पता नहीं चल पा रहा, एक बार Accessibility check कर लो।"
            }
            return FastIntentResult.Handled(reply, SituationMood.FOCUSED)
        }

        // 4a. Read Notifications cleanly with explicit Notification Listener permission check
        if (lower.containsAny(
                "notification batao", "notifications batao", "notification padho", "notifications padho",
                "kya notification", "koi notification", "read notification", "check notification",
                "नोटिफिकेशन बताओ", "नोटिफिकेशन पढ़ो", "कोई नोटिफिकेशन", "क्या नोटिफिकेशन"
            )
        ) {
            val enabledListeners = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            val hasNotifAccess = JarvisNotif.instance != null || enabledListeners.contains(context.packageName, ignoreCase = true)
            if (!hasNotifAccess) {
                return FastIntentResult.Handled(
                    "जी, Notification Access permission अभी चालू नहीं है। पहले Settings में जाकर SAIM को Notification Access दें, तभी मैं notifications पढ़ पाऊँगा।",
                    SituationMood.CAUTION
                )
            }
            JarvisNotif.instance?.refreshActive()
            return FastIntentResult.Handled(JarvisNotif.buildReadableSummary(), SituationMood.NOTIFICATION)
        }

        // 4b. Alarm, Timer, Calendar, Phone Call, Pin Shortcut, Wallpaper
        val alarmMatch = Regex("(?i)alarm\\s+(\\d{1,2})(?::(\\d{2}))?").find(lower)
        if (alarmMatch != null) {
            val hr = alarmMatch.groupValues[1].toIntOrNull() ?: 7
            val min = alarmMatch.groupValues[2].toIntOrNull() ?: 0
            val ok = deviceTools.setSystemAlarm(hr, min)
            val reply = if (ok) "$hr बजकर $min मिनट का alarm लगा दिया।" else "Alarm set नहीं हो पाया।"
            return FastIntentResult.Handled(reply, if (ok) SituationMood.ALARM_TIMER else SituationMood.CAUTION)
        }
        val timerMatch = Regex("(?i)timer\\s+(\\d+)\\s*(min|minute|minutes|sec|second|seconds)?").find(lower)
        if (timerMatch != null) {
            val value = timerMatch.groupValues[1].toIntOrNull() ?: 1
            val isSec = timerMatch.groupValues[2].startsWith("sec")
            val secs = if (isSec) value else value * 60
            val ok = deviceTools.setSystemTimer(secs)
            val reply = if (ok) "$value ${if (isSec) "सेकंड" else "मिनट"} का timer चालू कर दिया।" else "Timer set नहीं हो पाया।"
            return FastIntentResult.Handled(reply, if (ok) SituationMood.ALARM_TIMER else SituationMood.CAUTION)
        }
        if (lower.containsAny("aaj calendar", "calendar events", "aaj ki meeting", "schedule kya hai")) {
            return FastIntentResult.Handled(deviceTools.readTodayCalendarEvents(), SituationMood.CALENDAR)
        }
        if (lower.containsAny("shortcut pin", "home screen shortcut")) {
            val ok = deviceTools.pinJarvisQuickShortcut()
            return FastIntentResult.Handled(
                if (ok) "Home screen पर सैम shortcut pin करने का option भेज दिया।" else "Shortcut pin support नहीं है।",
                SituationMood.DESIGN
            )
        }
        if (lower.containsAny("wallpaper badlo", "saim wallpaper", "jarvis wallpaper")) {
            val ok = deviceTools.setJarvisWallpaper()
            return FastIntentResult.Handled(
                if (ok) "Wallpaper सैम theme पर set कर दिया।" else "Wallpaper set नहीं हो पाया।",
                SituationMood.DESIGN
            )
        }
        val callNumMatch = Regex("(?i)(?:call|dial|phone lagao)\\s+([+0-9][0-9\\s-]{5,})").find(text)
        if (callNumMatch != null) {
            val num = callNumMatch.groupValues[1].replace(" ", "")
            val ok = deviceTools.placeCall(num)
            return FastIntentResult.Handled(
                if (ok) "$num पर call लगा रहा हूँ।" else "Call नहीं लग पायी।",
                SituationMood.CALL
            )
        }

        // 5. Time & Date
        if (lower.containsAny("kitne baje", "time kya", "samay kya", "what time")) {
            val sdf = SimpleDateFormat("h:mm a", Locale.US)
            return FastIntentResult.Handled("अभी ${sdf.format(Date())} हुए हैं।", SituationMood.ALARM_TIMER)
        }
        if (lower.containsAny("kaun sa din", "aaj date", "tarikh", "what day", "today's date")) {
            val sdf = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.US)
            return FastIntentResult.Handled("आज ${sdf.format(Date())} है।", SituationMood.ALARM_TIMER)
        }

        // 6. Battery
        if (lower.containsAny("battery kitni", "battery status", "charge kitna")) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = bm?.isCharging ?: false
            val msg = when {
                pct < 0 -> "Battery status नहीं मिल पाया।"
                charging -> "Battery $pct percent है और charge हो रही है।"
                else -> "Battery $pct percent बची है।"
            }
            return FastIntentResult.Handled(msg, SituationMood.BATTERY)
        }

        // 7. Torch / Flashlight / Brightness / Rotation / DND
        if (lower.containsAny("torch on", "torch jalao", "flashlight on", "light jalao")) {
            setTorch(true)
            return FastIntentResult.Handled("जी, टॉर्च ऑन कर दी है।", SituationMood.SUCCESS)
        }
        if (lower.containsAny("torch off", "torch band", "flashlight off", "light band")) {
            setTorch(false)
            return FastIntentResult.Handled("जी, टॉर्च बंद कर दी है।", SituationMood.SUCCESS)
        }
        if (lower.containsAny("brightness badhao", "brightness zyada", "screen bright", "brightness up")) {
            if (!deviceTools.hasWriteSettingsAccess()) {
                return FastIntentResult.Handled("जी, ब्राइटनेस बदलने के लिए मेरे पास System Write permission नहीं है। कृपया Settings में जाकर allow कर दीजिए।", SituationMood.CAUTION)
            }
            val (ok, msg) = deviceTools.adjustScreenBrightness(true)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.DESIGN else SituationMood.CAUTION)
        }
        if (lower.containsAny("brightness kam", "brightness ghatao", "brightness down", "dim screen")) {
            if (!deviceTools.hasWriteSettingsAccess()) {
                return FastIntentResult.Handled("जी, ब्राइटनेस बदलने के लिए मेरे पास System Write permission नहीं है। कृपया Settings में जाकर allow कर दीजिए।", SituationMood.CAUTION)
            }
            val (ok, msg) = deviceTools.adjustScreenBrightness(false)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.STEALTH else SituationMood.CAUTION)
        }
        if (lower.containsAny("auto rotate on", "rotation on")) {
            if (!deviceTools.hasWriteSettingsAccess()) {
                return FastIntentResult.Handled("जी, रोटेशन बदलने के लिए Write Settings permission चाहिए।", SituationMood.CAUTION)
            }
            val (ok, msg) = deviceTools.setAutoRotate(true)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.SETTINGS_GEAR else SituationMood.CAUTION)
        }
        if (lower.containsAny("auto rotate off", "rotation lock", "rotate band")) {
            if (!deviceTools.hasWriteSettingsAccess()) {
                return FastIntentResult.Handled("जी, रोटेशन बदलने के लिए Write Settings permission चाहिए।", SituationMood.CAUTION)
            }
            val (ok, msg) = deviceTools.setAutoRotate(false)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.SETTINGS_GEAR else SituationMood.CAUTION)
        }
        if (lower.containsAny("dnd on", "do not disturb on", "silent mode on")) {
            if (!deviceTools.hasNotificationPolicyAccess()) {
                return FastIntentResult.Handled("जी, Do Not Disturb (DND) बदलने के लिए मेरे पास DND Access permission नहीं है। कृपया Settings में allow कर दीजिए।", SituationMood.CAUTION)
            }
            val (ok, msg) = deviceTools.setDndEnabled(true)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.STEALTH else SituationMood.CAUTION)
        }
        if (lower.containsAny("dnd off", "do not disturb off", "dnd band")) {
            if (!deviceTools.hasNotificationPolicyAccess()) {
                return FastIntentResult.Handled("जी, Do Not Disturb (DND) बदलने के लिए मेरे पास DND Access permission नहीं है। कृपया Settings में allow कर दीजिए।", SituationMood.CAUTION)
            }
            val (ok, msg) = deviceTools.setDndEnabled(false)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.SUCCESS else SituationMood.CAUTION)
        }

        // 8. Volume / Media
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null && lower.containsAny("volume badhao", "awaaz badhao", "volume up")) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return FastIntentResult.Handled("आवाज़ थोड़ी बढ़ा दी।", SituationMood.COOL)
        }
        if (am != null && lower.containsAny("volume kam", "awaaz kam", "volume down")) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return FastIntentResult.Handled("आवाज़ कम कर दी।", SituationMood.COOL)
        }
        if (am != null && lower.containsAny("next song", "agla gaana", "next track")) {
            sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
            return FastIntentResult.Handled("अगला गाना लगा दिया।", SituationMood.MUSIC)
        }
        if (am != null && lower.containsAny("pause music", "gaana roko", "music band", "play music", "gaana chalao")) {
            sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            return FastIntentResult.Handled("Music toggle कर दिया।", SituationMood.MUSIC)
        }

        // 9. Floating Overlay & Orb Appearance voice adjustments
        if (lower.containsAny("floating orb on", "overlay on", "floating orb chalao")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(enabled = true)) }
            OrbStateBus.updateOverlaySettings { it.copy(enabled = true) }
            return FastIntentResult.Handled("Floating orb ऑन कर दिया, अब ये हर app के ऊपर दिखेगा।", SituationMood.COOL)
        }
        if (lower.containsAny("floating orb off", "overlay off", "floating orb band")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(enabled = false)) }
            OrbStateBus.updateOverlaySettings { it.copy(enabled = false) }
            return FastIntentResult.Handled("Floating orb बंद कर दिया।", SituationMood.STEALTH)
        }
        if (lower.contains("orb") && lower.containsAny("blue", "neela")) {
            configStore.updateConfig { it.copy(orbHueDegrees = 190f, overlay = it.overlay.copy(hueDegrees = 190f)) }
            OrbStateBus.setHue(190f)
            return FastIntentResult.Handled("Orb का रंग blue कर दिया।", SituationMood.DESIGN)
        }
        if (lower.contains("orb") && lower.containsAny("green", "hara")) {
            configStore.updateConfig { it.copy(orbHueDegrees = 100f, overlay = it.overlay.copy(hueDegrees = 100f)) }
            OrbStateBus.setHue(100f)
            return FastIntentResult.Handled("Orb का रंग green कर दिया।", SituationMood.DESIGN)
        }
        if (lower.contains("orb") && lower.containsAny("white", "silver", "monochrome", "orange", "default", "reset color")) {
            configStore.updateConfig { it.copy(orbHueDegrees = 0f, overlay = it.overlay.copy(hueDegrees = 0f)) }
            OrbStateBus.setHue(0f)
            return FastIntentResult.Handled("Orb वापस monochrome white look में आ गया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb bada", "overlay bada", "orb size badhao")) {
            val nextSize = (OrbStateBus.overlaySettings.value.sizeDp + 24f).coerceAtMost(180f)
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(sizeDp = nextSize)) }
            OrbStateBus.updateOverlaySettings { it.copy(sizeDp = nextSize) }
            return FastIntentResult.Handled("Floating orb थोड़ा बड़ा कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb chhota", "overlay chhota", "orb size kam")) {
            val nextSize = (OrbStateBus.overlaySettings.value.sizeDp - 24f).coerceAtLeast(48f)
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(sizeDp = nextSize)) }
            OrbStateBus.updateOverlaySettings { it.copy(sizeDp = nextSize) }
            return FastIntentResult.Handled("Floating orb छोटा कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb left", "overlay left")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(positionPreset = "TOP_LEFT")) }
            OrbStateBus.updateOverlaySettings { it.copy(positionPreset = "TOP_LEFT") }
            return FastIntentResult.Handled("Orb को ऊपर left side shift कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb right", "overlay right")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(positionPreset = "TOP_RIGHT")) }
            OrbStateBus.updateOverlaySettings { it.copy(positionPreset = "TOP_RIGHT") }
            return FastIntentResult.Handled("Orb को ऊपर right side shift कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb halka", "overlay transparent", "opacity kam")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(opacity = 0.55f)) }
            OrbStateBus.updateOverlaySettings { it.copy(opacity = 0.55f) }
            return FastIntentResult.Handled("Floating orb को हल्का transparent कर दिया।", SituationMood.DESIGN)
        }

        // 10. Global navigation & fast UI gestures (verified against JarvisAccess — NEVER fake success)
        if (lower.containsAny("accessibility settings", "accessibility kholo", "accessibility on karo", "एक्सेसिबिलिटी")) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return FastIntentResult.Handled("Accessibility settings खोल दी हैं, वहाँ से SAIM को ऑन कर दीजिए।", SituationMood.SETTINGS_GEAR)
        }
        if (lower in setOf("back", "back jao", "peeche jao", "पीछे जाओ", "बैक", "बैक जाओ")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("जी, बैक जाने के लिए पहले Settings में SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.globalActionByName("BACK")
            return FastIntentResult.Handled(
                if (ok) "पीछे आ गए।" else "बैक action अभी screen पर काम नहीं किया।",
                if (ok) SituationMood.PHONE_AGENT else SituationMood.CAUTION
            )
        }
        if (lower in setOf("home", "home screen", "home jao", "होम जाओ", "होम स्क्रीन")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Home screen पर जाने के लिए पहले SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.globalActionByName("HOME")
            return FastIntentResult.Handled(
                if (ok) "Home screen पर आ गए।" else "Home पर जाना अभी काम नहीं किया।",
                if (ok) SituationMood.PHONE_AGENT else SituationMood.CAUTION
            )
        }
        if (lower in setOf("recent apps", "recents", "recent kholo", "रीसेंट ऐप्स")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Recent apps दिखाने के लिए SAIM Accessibility ऑन होना ज़रूरी है।", SituationMood.CAUTION)
            val ok = access.globalActionByName("RECENTS")
            return FastIntentResult.Handled(
                if (ok) "Recent apps खोल दिए।" else "Recent apps नहीं खुल पाए।",
                if (ok) SituationMood.PHONE_AGENT else SituationMood.CAUTION
            )
        }
        if (lower in setOf("notifications kholo", "notification panel", "notifications dikhao", "नोटिफिकेशन खोलो", "नोटिफिकेशन दिखाओ")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Notification panel खोलने के लिए SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.globalActionByName("NOTIFICATIONS")
            return FastIntentResult.Handled(
                if (ok) "Notification panel नीचे कर दिया।" else "Notification panel नहीं खुल पाया।",
                if (ok) SituationMood.NOTIFICATION else SituationMood.CAUTION
            )
        }
        if (lower in setOf("quick settings", "control center", "क्विक सेटिंग्स")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Quick settings खोलने के लिए SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.globalActionByName("QUICK_SETTINGS")
            return FastIntentResult.Handled(
                if (ok) "Quick settings खोल दी।" else "Quick settings नहीं खुल पाई।",
                if (ok) SituationMood.SETTINGS_GEAR else SituationMood.CAUTION
            )
        }
        if (lower.containsAny("screenshot lo", "take screenshot", "screen shot lo", "स्क्रीनशॉट लो", "स्क्रीनशॉट ले")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Screenshot लेने के लिए SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.globalActionByName("SCREENSHOT")
            return FastIntentResult.Handled(
                if (ok) "Screenshot ले लिया।" else "इस device पर Accessibility screenshot काम नहीं किया।",
                if (ok) SituationMood.SUCCESS else SituationMood.CAUTION
            )
        }
        if (lower in setOf("scroll down", "niche scroll karo", "neeche scroll karo", "niche karo", "नीचे स्क्रॉल करो", "नीचे करो")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Scroll करने के लिए SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.scrollDirection("DOWN")
            return FastIntentResult.Handled(
                if (ok) "नीचे scroll कर दिया।" else "Screen पर scroll नहीं हो पाया।",
                if (ok) SituationMood.SCROLL else SituationMood.CAUTION
            )
        }
        if (lower in setOf("scroll up", "upar scroll karo", "oopar scroll karo", "upar karo", "ऊपर स्क्रॉल करो", "ऊपर करो")) {
            val access = JarvisAccess.instance
                ?: return FastIntentResult.Handled("Scroll करने के लिए SAIM Accessibility ऑन करें।", SituationMood.CAUTION)
            val ok = access.scrollDirection("UP")
            return FastIntentResult.Handled(
                if (ok) "ऊपर scroll कर दिया।" else "Screen पर scroll नहीं हो पाया।",
                if (ok) SituationMood.SCROLL else SituationMood.CAUTION
            )
        }

        // 11. Direct Single-App Open ("WhatsApp kholo", "व्हाट्सएप खोलो", "open Pinterest")
        // Compound multi-step commands ("WhatsApp kholo aur Amit ko hi bhejo") bypass here to PhoneAgentLoop
        val isCompoundAppAction = lower.containsAny(
            " aur ", " and ", " ke ", " ko ", " me ", " pe ", " par ", " से ", " और ", " को ", " में ", " पर ",
            "bhejo", "भेजो", "send", "search", "सर्च", "likho", "लिखो", "type", "play", "scroll", "स्क्रॉल",
            "message", "मैसेज", "मेसेज", "call", "tap", "click"
        )
        val openMatch = if (!isCompoundAppAction) {
            Regex(
                "^(?:open|kholo|khol do|chalao|ओपन|खोलो|खोल दो|चलाओ)\\s+(.+)|(.+?)\\s+(?:kholo|khol do|open karo|open|chalao|ओपन करो|खोलो|खोल दो|चलाओ)$",
                RegexOption.IGNORE_CASE
            ).find(text)
        } else null
        if (openMatch != null) {
            val rawTarget = (openMatch.groupValues[1].ifBlank { openMatch.groupValues[2] }).trim()
            val appName = rawTarget
                .replace(Regex("(?i)\\b(karo|kar do|please|app)\\b"), " ")
                .replace(Regex("(करो|कर दो|ऐप)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (appName.isNotBlank()) {
                val ok = JarvisAccess.instance?.launchAppWithFallback(appName) ?: launchPackageByName(appName)
                return if (ok) {
                    FastIntentResult.Handled("$appName खोल दिया।", SituationMood.OPEN_APP)
                } else {
                    FastIntentResult.Handled("$appName app phone में नहीं मिला या open नहीं हो पाया।", SituationMood.CAUTION)
                }
            }
        }

        // 12. Quick Greetings (English + Hinglish + Hindi Devanagari STT)
        if (isQuickGreeting(text)) {
            return FastIntentResult.Handled("अरे बढ़िया यार! बताओ आज क्या करना है?", SituationMood.HAPPY)
        }

        return FastIntentResult.NotMatched
    }

    private fun setTorch(on: Boolean) {
        try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val id = cm.cameraIdList.firstOrNull() ?: return
            cm.setTorchMode(id, on)
        } catch (_: Exception) {
        }
    }

    private fun sendMediaKey(am: AudioManager, keyCode: Int) {
        try {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        } catch (_: Exception) {
        }
    }

    private fun launchPackageByName(appName: String): Boolean {
        return try {
            val pm = context.packageManager
            val knownPkg = JarvisAccess.resolveKnownPackage(appName)
            if (knownPkg != null) {
                val knownLaunch = pm.getLaunchIntentForPackage(knownPkg)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                if (knownLaunch != null) {
                    context.startActivity(knownLaunch)
                    return true
                }
            }
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(main, PackageManager.MATCH_ALL)
            val q = appName.lowercase().trim()
            val match = apps.firstOrNull {
                val label = it.loadLabel(pm).toString().lowercase()
                label == q || label.contains(q) || (label.length >= 3 && q.contains(label))
            } ?: return false
            val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) ?: return false
            context.startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val QUICK_GREETINGS = setOf(
            "hi", "hii", "hello", "hey",
            "hey saim", "hi saim", "hello saim",
            "hey jarvis", "hi jarvis", "hello jarvis",
            "namaste", "namaskar", "kaise ho", "kya haal hai",
            "हेलो", "हलो", "हैलो", "हाय", "नमस्ते", "नमस्कार",
            "कैसे हो", "क्या हाल है",
            "हे सैम", "हेलो सैम", "हाय सैम",
            "हे जार्विस", "हेलो जार्विस", "हाय जार्विस"
        )

        fun isQuickGreeting(rawText: String): Boolean {
            val cleaned = rawText.trim()
                .lowercase()
                .trimEnd('.', '!', '?', '।', ',')
                .trim()
            return cleaned in QUICK_GREETINGS
        }

        private fun String.containsAny(vararg keys: String): Boolean = keys.any { this.contains(it) }

        fun parseSpeakingStyleVoiceCommand(rawText: String): FastIntentResult.TeachSpeakingStyle? {
            val text = rawText.trim()
            val lower = text.lowercase()

            if (lower.containsAny("style reset", "bolne ka style reset", "normal hinglish me bolo", "hinglish me wapas")) {
                return FastIntentResult.TeachSpeakingStyle(
                    presetKey = SpeakingStylePreset.HINGLISH_NATURAL.key,
                    customRule = "",
                    isReset = true
                )
            }

            val presetMatch = when {
                lower.containsAny("english me bolo", "english style", "speak in english", "angrezi me bolo", "english language") ->
                    SpeakingStylePreset.ENGLISH_NATURAL.key
                lower.containsAny("bhojpuri me bolo", "bhojpuri style", "bhojpuri seekho") ->
                    SpeakingStylePreset.BHOJPURI.key
                lower.containsAny("haryanvi me bolo", "haryanvi style", "desi style me bolo", "haryanvi seekho") ->
                    SpeakingStylePreset.HARYANVI.key
                lower.containsAny("punjabi me bolo", "punjabi style", "punjabi seekho") ->
                    SpeakingStylePreset.PUNJABI_MIX.key
                lower.containsAny("bambaiya me bolo", "tapori style", "tapori me bolo") ->
                    SpeakingStylePreset.BAMBAIYA.key
                lower.containsAny("marathi me bolo", "marathi style", "marathi seekho") ->
                    SpeakingStylePreset.MARATHI_MIX.key
                lower.containsAny("pure hindi me bolo", "shuddh hindi me bolo", "hindi me bolo") ->
                    SpeakingStylePreset.SHUDDH_HINDI.key
                lower.containsAny("hinglish me bolo", "hinglish style") ->
                    SpeakingStylePreset.HINGLISH_NATURAL.key
                else -> null
            }

            val langMatch = Regex("(?i)\\b(gujarati|tamil|telugu|kannada|malayalam|bengali|bangla|rajasthani|odia|urdu)\\b").find(lower)
            if (presetMatch == null && langMatch != null && lower.containsAny("me bolo", "language", "bhasha", "baat karo")) {
                val lang = langMatch.groupValues[1].replaceFirstChar { it.uppercase() }
                return FastIntentResult.TeachSpeakingStyle(
                    presetKey = SpeakingStylePreset.CUSTOM_LOCAL.key,
                    customRule = "Speak primarily in natural conversational $lang mixed smoothly with simple everyday words.",
                    isReset = false
                )
            }

            val teachTriggers = listOf(
                "bolne ka tareeka", "bolne ka tarika", "bolne ka style", "local bhasha",
                "meri bhasha", "aise bola karo", "is tarah bolo", "ise aise bolo",
                "language badlo", "bhasha badlo", "language change"
            )
            val hasTeachTrigger = teachTriggers.any { lower.contains(it) }
            if (presetMatch == null && !hasTeachTrigger) return null

            var custom = text
            for (t in teachTriggers) {
                custom = custom.replace(Regex("(?i)${Regex.escape(t)}"), "")
            }
            custom = custom.replace(Regex("(?i)^[:\\s,-]*(seekho|badlo|set karo|karo|sikhao|ye hai|ki)?[:\\s,-]*"), "").trim()

            return FastIntentResult.TeachSpeakingStyle(
                presetKey = presetMatch ?: SpeakingStylePreset.CUSTOM_LOCAL.key,
                customRule = custom,
                isReset = false
            )
        }

        fun parseLimitsVoiceCommand(rawText: String): FastIntentResult.SetLimitsVoice? {
            val lower = rawText.trim().lowercase()

            if (lower.containsAny("limits batao", "limit batao", "meri limit kya", "quiet hours batao", "check limits")) {
                return FastIntentResult.SetLimitsVoice(queryOnly = true)
            }

            // Daily / screen limit: "daily limit 2 ghante" / "screen limit 180 minute"
            val dailyRegex = Regex("(?i)(?:daily|screen)\\s*limit\\s*(?:set|karo|kar do|rakh do)?\\s*(\\d+)\\s*(ghante|ghanta|hour|hours|hr|hrs|min|minute|minutes)?")
            dailyRegex.find(lower)?.let { m ->
                val rawNum = m.groupValues[1].toIntOrNull() ?: return@let
                val unit = m.groupValues[2]
                val mins = if (unit.startsWith("g") || unit.startsWith("h")) rawNum * 60 else rawNum
                return FastIntentResult.SetLimitsVoice(dailyLimitMin = mins.coerceIn(30, 720))
            }

            // Insta limit: "insta limit 30 minute" / "instagram limit 1 hour"
            val instaRegex = Regex("(?i)(?:insta|instagram)\\s*limit\\s*(?:set|karo|kar do|rakh do)?\\s*(\\d+)\\s*(ghante|ghanta|hour|hours|hr|hrs|min|minute|minutes)?")
            instaRegex.find(lower)?.let { m ->
                val rawNum = m.groupValues[1].toIntOrNull() ?: return@let
                val unit = m.groupValues[2]
                val mins = if (unit.startsWith("g") || unit.startsWith("h")) rawNum * 60 else rawNum
                return FastIntentResult.SetLimitsVoice(instaLimitMin = mins.coerceIn(10, 360))
            }

            // Quiet hours off
            if (lower.containsAny("quiet hours off", "quiet hours band", "silent hours off")) {
                return FastIntentResult.SetLimitsVoice(quietStartHour = 0, quietEndHour = 0)
            }

            // Quiet hours: "quiet hours 11 se 7 kar do" or "quiet hours 23 to 7"
            val quietRegex = Regex("(?i)(?:quiet|silent)\\s*hours\\s*(?:set|karo|kar do)?\\s*(\\d{1,2})\\s*(?:se|to|-)\\s*(\\d{1,2})")
            quietRegex.find(lower)?.let { m ->
                var startHr = m.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: return@let
                val endHr = m.groupValues[2].toIntOrNull()?.coerceIn(0, 23) ?: return@let
                // Natural night shorthand: "11 se 7" -> 23 se 7
                if (startHr in 8..12 && endHr in 4..10) {
                    startHr = (startHr + 12) % 24
                }
                return FastIntentResult.SetLimitsVoice(quietStartHour = startHr, quietEndHour = endHr)
            }

            return null
        }

        fun parseTodoOrReminderVoiceCommand(rawText: String): FastIntentResult? {
            val text = rawText.trim()
            val lower = text.lowercase()

            if (lower.containsAny("mere todo", "todo list", "todo batao", "to-do batao", "reminders batao", "mere reminder", "kya yaad dilana", "kya kya yaad")) {
                return FastIntentResult.ListVoiceTodosAndReminders
            }

            // Reminder: e.g. "20 minute baad pani peene ka reminder lagao" or "yaad dilana 10 min baad call karna"
            if (lower.containsAny("reminder", "yaad dila", "remind me")) {
                val timeMatch = Regex("(?i)(\\d+)\\s*(min|minute|minutes|ghante|ghanta|hour|hours|hr|hrs)").find(lower)
                val minutes = if (timeMatch != null) {
                    val v = timeMatch.groupValues[1].toIntOrNull() ?: 15
                    val u = timeMatch.groupValues[2]
                    if (u.startsWith("g") || u.startsWith("h")) v * 60 else v
                } else 15

                var title = text
                    .replace(Regex("(?i)\\b\\d+\\s*(min|minute|minutes|ghante|ghanta|hour|hours|hr|hrs)\\s*(baad|me|later)?\\b"), " ")
                    .replace(Regex("(?i)\\b(reminder|remind me|yaad dilana|yaad dila dena|lagao|set karo|karo|kar dena|ka|ki|ke|to|for)\\b"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (title.isBlank()) title = "Voice Reminder"
                return FastIntentResult.AddVoiceReminder(title = title, minutesFromNow = minutes.coerceIn(1, 1440))
            }

            // To-do / Remember voice note
            val todoTriggers = listOf("todo me jodo", "to-do me jodo", "todo add", "to-do add", "mere todo me", "yaad rakhna", "yaad rakho", "note kar lo")
            if (todoTriggers.any { lower.contains(it) }) {
                var title = text
                for (trig in todoTriggers) {
                    title = title.replace(Regex("(?i)${Regex.escape(trig)}"), " ")
                }
                title = title.replace(Regex("(?i)^[:\\s,-]*(ki)?\\s*"), "").replace(Regex("\\s+"), " ").trim()
                if (title.isNotBlank()) {
                    return FastIntentResult.AddVoiceTodo(title = title)
                }
            }

            return null
        }
    }
}
