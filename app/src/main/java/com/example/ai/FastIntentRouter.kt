package com.example.ai

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.example.accessibility.JarvisAccess
import com.example.automation.AppControlCategory
import com.example.automation.AppControlRegistry
import com.example.automation.TaskTrainingManager
import com.example.data.JarvisConfigStore
import com.example.data.JarvisDao
import com.example.features.DeviceToolsHelper
import com.example.notifications.JarvisNotif
import com.example.orb.CreatureMotion
import com.example.orb.HandGesture
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface FastIntentResult {
    data class Handled(
        val spokenReply: String,
        val mood: SituationMood
    ) : FastIntentResult

    data class CreatureDemo(
        val spokenReply: String,
        val mood: SituationMood,
        val gesture: HandGesture = HandGesture.NONE,
        val number: Int = 0,
        val motion: CreatureMotion = CreatureMotion.NONE,
        val durationMs: Long = 5500L,
        val detail: String = ""
    ) : FastIntentResult

    data class StartTraining(val taskHint: String) : FastIntentResult
    data class StopAndSaveTraining(val taskNameHint: String = "") : FastIntentResult
    data class TeachSpeakingStyle(
        val presetKey: String?,
        val customRule: String,
        val isReset: Boolean = false
    ) : FastIntentResult
    data class TeachLearnedRule(val ruleText: String) : FastIntentResult
    data object ListLearnedRules : FastIntentResult
    data class ClearLearnedRules(val query: String = "") : FastIntentResult
    data class SetWakeListening(val enabled: Boolean) : FastIntentResult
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
    data class ReadUnreadMessages(val appHint: String = "") : FastIntentResult
    data class OpenAppBlocked(
        val appName: String,
        val packageName: String,
        val category: AppControlCategory
    ) : FastIntentResult
    data class SetGestureMode(val enabled: Boolean) : FastIntentResult
    data object ListInstalledApps : FastIntentResult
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

        // 2b. Voice Language / Speaking Style presets
        parseSpeakingStyleVoiceCommand(text)?.let { return it }

        // 2b1. Wake word ON/OFF toggle command ("wake band karo", "wake word off", "wake on")
        parseWakeListeningToggle(text)?.let { return it }

        // 2b1b. Touchless Hand Gesture Mode ON/OFF voice toggle ("enable gesture mode" / "disable gesture mode")
        parseGestureModeToggle(text)?.let { return it }

        // 2b2. General User-Taught Output & Behavior Rules (MUST run before notifications/calendar/todos/phone control!)
        parseLearnedRuleCommand(text)?.let { return it }

        // 2c. Voice Limits & Quiet Hours control
        parseLimitsVoiceCommand(text)?.let { return it }

        // 2d. Voice To-Do & Reminders control
        parseTodoOrReminderVoiceCommand(text)?.let { return it }

        // 2e. Interactive Creature Animations, EMO Hand Gestures & Number Counting (1..10)
        parseCreatureActionCommand(text)?.let { return it }

        // 3. Check Learned Trained Tasks FIRST (ultra-fast zero-LLM replay!)
        val trainedTasks = dao.getAllTrainedTasks()
        val matchedTask = TaskTrainingManager.findMatchingTask(lower, trainedTasks)
        if (matchedTask != null) {
            return FastIntentResult.ReplayTrainedTask(matchedTask.id)
        }

        // 4. Live screen / current app query (never guess)
        if (lower.containsAny("kaun sa app khula", "kis app me hoon", "which app is open", "home screen pe hoon", "screen pe kya hai")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val state = access.refreshScreenTree()
            val reply = when {
                state.isHomeScreen -> "अभी तुम home screen पर हो।"
                state.appLabel.isNotBlank() && state.appLabel != "Unknown" -> "अभी ${state.appLabel} खुला हुआ है।"
                else -> "Screen पर अभी कोई readable app नहीं दिख रहा।"
            }
            return FastIntentResult.Handled(reply, SituationMood.FOCUSED)
        }

        // 4a-pre. Read Unread Messages (WhatsApp / Telegram / Instagram / SMS via Notifications + Accessibility)
        parseUnreadMessagesQuery(text)?.let { appHint ->
            return FastIntentResult.ReadUnreadMessages(appHint)
        }

        // 4a-apps. Installed Apps List & App Control Checkboxes
        parseInstalledAppsListQuery(text)?.let { return it }

        // 4a. Read Notifications cleanly with explicit Notification Listener check + rebind recovery
        if (isNotificationReadQuery(text)) {
            val hasNotifAccess = JarvisNotif.instance != null || JarvisNotif.isEnabledInSettings(context)
            if (!hasNotifAccess) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                return FastIntentResult.Handled(
                    "Notification Access permission अभी चालू नहीं है। मैंने Notification Access settings खोल दी है — वहाँ SAIM को ऑन करें, तभी मैं notifications पढ़ पाऊँगा।",
                    SituationMood.CAUTION
                )
            }
            if (JarvisNotif.instance == null) {
                JarvisNotif.requestRebindIfEnabled(context)
                delay(450L)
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

        // 8. Volume / Media / Music Playback
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null && lower.containsAny("volume badhao", "awaaz badhao", "volume up", "आवाज़ बढ़ाओ")) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return FastIntentResult.Handled("आवाज़ थोड़ी बढ़ा दी।", SituationMood.COOL)
        }
        if (am != null && lower.containsAny("volume kam", "awaaz kam", "volume down", "आवाज़ कम")) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return FastIntentResult.Handled("आवाज़ कम कर दी।", SituationMood.COOL)
        }
        parseMusicCommand(text)?.let { musicCmd ->
            val reply = when (musicCmd) {
                is MusicVoiceCommand.Next -> {
                    if (am != null) sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                    "अगला गाना लगा दिया।"
                }
                is MusicVoiceCommand.Previous -> {
                    if (am != null) sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    "पिछला गाना लगा दिया।"
                }
                is MusicVoiceCommand.Pause -> {
                    if (am != null) sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    "गाना रोक दिया है।"
                }
                is MusicVoiceCommand.Play -> playMusicSmart(am, musicCmd.query)
            }
            return FastIntentResult.Handled(reply, SituationMood.MUSIC)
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
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.globalActionByName("BACK")
            return FastIntentResult.Handled(
                if (ok) "पीछे आ गए।" else "बैक action अभी screen पर काम नहीं किया।",
                if (ok) SituationMood.PHONE_AGENT else SituationMood.CAUTION
            )
        }
        if (lower in setOf("home", "home screen", "home jao", "होम जाओ", "होम स्क्रीन")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.globalActionByName("HOME")
            return FastIntentResult.Handled(
                if (ok) "Home screen पर आ गए।" else "Home पर जाना अभी काम नहीं किया।",
                if (ok) SituationMood.PHONE_AGENT else SituationMood.CAUTION
            )
        }
        if (lower in setOf("recent apps", "recents", "recent kholo", "रीसेंट ऐप्स")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.globalActionByName("RECENTS")
            return FastIntentResult.Handled(
                if (ok) "Recent apps खोल दिए।" else "Recent apps नहीं खुल पाए।",
                if (ok) SituationMood.PHONE_AGENT else SituationMood.CAUTION
            )
        }
        if (lower in setOf("notifications kholo", "notification panel", "notifications dikhao", "notification bar", "नोटिफिकेशन खोलो", "नोटिफिकेशन दिखाओ", "नोटिफिकेशन पैनल")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.globalActionByName("NOTIFICATIONS")
            return FastIntentResult.Handled(
                if (ok) "Notification panel नीचे कर दिया।" else "Notification panel नहीं खुल पाया।",
                if (ok) SituationMood.NOTIFICATION else SituationMood.CAUTION
            )
        }
        if (lower in setOf("quick settings", "control center", "क्विक सेटिंग्स")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.globalActionByName("QUICK_SETTINGS")
            return FastIntentResult.Handled(
                if (ok) "Quick settings खोल दी।" else "Quick settings नहीं खुल पाई।",
                if (ok) SituationMood.SETTINGS_GEAR else SituationMood.CAUTION
            )
        }
        if (lower.containsAny("screenshot lo", "take screenshot", "screen shot lo", "स्क्रीनशॉट लो", "स्क्रीनशॉट ले")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.globalActionByName("SCREENSHOT")
            return FastIntentResult.Handled(
                if (ok) "Screenshot ले लिया।" else "इस device पर Accessibility screenshot काम नहीं किया।",
                if (ok) SituationMood.SUCCESS else SituationMood.CAUTION
            )
        }
        if (lower in setOf("scroll down", "niche scroll karo", "neeche scroll karo", "niche karo", "नीचे स्क्रॉल करो", "नीचे करो")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.scrollDirection("DOWN")
            return FastIntentResult.Handled(
                if (ok) "नीचे scroll कर दिया।" else "Screen पर scroll नहीं हो पाया।",
                if (ok) SituationMood.SCROLL else SituationMood.CAUTION
            )
        }
        if (lower in setOf("scroll up", "upar scroll karo", "oopar scroll karo", "upar karo", "ऊपर स्क्रॉल करो", "ऊपर करो")) {
            val access = JarvisAccess.ensureConnected(context)
                ?: return FastIntentResult.Handled(JarvisAccess.diagnoseUnavailable(context), SituationMood.CAUTION)
            val ok = access.scrollDirection("UP")
            return FastIntentResult.Handled(
                if (ok) "ऊपर scroll कर दिया।" else "Screen पर scroll नहीं हो पाया।",
                if (ok) SituationMood.SCROLL else SituationMood.CAUTION
            )
        }

        // 11. Direct Single-App Open ("WhatsApp kholo", "व्हाट्सएप खोलो", "open Pinterest")
        // Enforces user's App Control Checkbox permissions (app OR its category must be checked)
        val isCompoundAppAction = lower.containsAny(
            " aur ", " and ", " ke ", " ko ", " me ", " pe ", " par ", " से ", " और ", " को ", " में ", " पर ",
            "bhejo", "भेजो", "send", "search", "सर्च", "likho", "लिखो", "type", "play", "scroll", "स्क्रॉल",
            "message", "messages", "मैसेज", "मेसेज", "call", "tap", "click", "unread", "padh", "पढ़"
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
                val cfg = configStore.getConfig()
                val installed = AppControlRegistry.loadInstalledLaunchableApps(context)
                val targetApp = AppControlRegistry.detectTargetAppInCommand(appName, installed)
                if (targetApp != null && !AppControlRegistry.isPackageAllowed(targetApp.packageName, targetApp.category, cfg, context.packageName)) {
                    return FastIntentResult.OpenAppBlocked(
                        appName = targetApp.label,
                        packageName = targetApp.packageName,
                        category = targetApp.category
                    )
                }
                val ok = JarvisAccess.ensureConnected(context)?.launchAppWithFallback(appName) ?: launchPackageByName(appName)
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

    private suspend fun playMusicSmart(am: AudioManager?, songQuery: String): String {
        val pm = context.packageManager
        val cleanQuery = songQuery.trim()
        if (cleanQuery.isNotBlank()) {
            // 1. Standard Android Media Play From Search (works with Spotify, YT Music, Apple Music, etc.)
            val mediaSearchIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, cleanQuery)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (mediaSearchIntent.resolveActivity(pm) != null) {
                val started = runCatching { context.startActivity(mediaSearchIntent); true }.getOrDefault(false)
                if (started) {
                    delay(1200L)
                    if (am != null && !am.isMusicActive) {
                        sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                    }
                    return "'$cleanQuery' गाना प्ले कर रहा हूँ!"
                }
            }
            // 2. Spotify URI fallback if installed
            val spotifyLaunch = pm.getLaunchIntentForPackage("com.spotify.music")
            if (spotifyLaunch != null) {
                val spotifyUriIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(cleanQuery)}"))
                    .setPackage("com.spotify.music")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(spotifyUriIntent); true }.getOrDefault(false)) {
                    return "Spotify पर '$cleanQuery' खोल दिया है।"
                }
            }
            // 3. YouTube / YT Music search fallback
            val ytPkg = listOf("com.google.android.apps.youtube.music", "com.google.android.youtube")
                .firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            val ytIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}")
            ).apply {
                if (ytPkg != null) setPackage(ytPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(ytIntent); true }.getOrDefault(false)) {
                return "'$cleanQuery' के लिए YouTube खोल दिया है।"
            }
            return "'$cleanQuery' चलाने के लिए फोन में कोई म्यूजिक ऐप नहीं मिला।"
        }

        // Generic "gane chalao" / "play music"
        if (am != null) {
            if (!am.isMusicActive) {
                sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                delay(480L)
            }
            if (am.isMusicActive) {
                return "गाना प्ले कर दिया है!"
            }
        }

        // No active player in memory — launch an installed music app and press Play
        val musicCategoryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC)
        val catApps = runCatching { pm.queryIntentActivities(musicCategoryIntent, PackageManager.MATCH_ALL) }.getOrDefault(emptyList())
        val knownMusicPkgs = listOf(
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.jio.media.jiobeats",
            "com.gaana",
            "com.bsbportal.music",
            "com.apple.android.music",
            "com.amazon.mp3",
            "com.sec.android.app.music",
            "com.miui.player",
            "com.google.android.youtube"
        )
        val targetPkg = knownMusicPkgs.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            ?: catApps.firstOrNull()?.activityInfo?.packageName
        if (targetPkg != null) {
            val launch = pm.getLaunchIntentForPackage(targetPkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            if (launch != null && runCatching { context.startActivity(launch); true }.getOrDefault(false)) {
                delay(1000L)
                if (am != null && !am.isMusicActive) {
                    sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                }
                val appLabel = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(targetPkg, 0)).toString()
                }.getOrDefault("Music app")
                return "$appLabel खोलकर गाना चलाने की कोशिश कर दी है।"
            }
        }
        return "फोन में कोई म्यूजिक ऐप एक्टिव नहीं मिला। कृपया किसी गाने का नाम बोलें या Spotify खोलें।"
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

    sealed interface MusicVoiceCommand {
        data object Next : MusicVoiceCommand
        data object Previous : MusicVoiceCommand
        data object Pause : MusicVoiceCommand
        data class Play(val query: String = "") : MusicVoiceCommand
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

        fun parseUnreadMessagesQuery(rawText: String): String? {
            if (parseLearnedRuleCommand(rawText) != null) return null
            val lower = rawText.trim().lowercase()
            if (lower.containsAny("bhej", "send ", "reply ", "likh", "type ", "भेज", "लिख", "रिप्लाई")) {
                return null
            }
            val mentionsMsg = lower.containsAny(
                "unread", "message", "messages", "msg", "msgs", "chat", "chats",
                "अनरीड", "मैसेज", "मेसेज", "चैट", "संदेश"
            )
            if (!mentionsMsg) return null
            val wantsRead = lower.contains("unread") || lower.contains("अनरीड") || lower.containsAny(
                "padh", "padho", "bata", "batao", "suna", "sunao", "check", "read", "dikhao",
                "kya aaya", "koi naya", "new ", "naya ", "naye ", "पढ़", "बता", "सुना", "रीड", "चेक", "आया", "आए"
            )
            if (!wantsRead) return null

            return when {
                lower.containsAny("whatsapp", "whats app", "व्हाट्सएप", "वाट्सएप") -> "whatsapp"
                lower.containsAny("telegram", "टेलीग्राम") -> "telegram"
                lower.containsAny("instagram", "insta", "इंस्टाग्राम", "इंस्टा") -> "instagram"
                lower.containsAny("sms", "text message") -> "messages"
                else -> ""
            }
        }

        fun parseInstalledAppsListQuery(rawText: String): FastIntentResult.ListInstalledApps? {
            if (parseLearnedRuleCommand(rawText) != null) return null
            val lower = rawText.trim().lowercase().trimEnd('.', '!', '?', '।')
            if (lower.isBlank()) return null
            if (lower.containsAny("delete ", "uninstall ", "remove ")) return null

            val explicitPhrases = listOf(
                "installed apps", "installed app", "mere apps batao", "mere saare apps",
                "saare apps", "apps ki list", "app list", "apps list",
                "app control list", "app control kholo", "app checkboxes", "app checkbox",
                "kaun kaun se app", "kaunse app", "kon kon se app", "kitne app",
                "phone me kaunse app", "show installed apps", "list installed apps",
                "list my apps", "mere ऐप्स", "मेरे ऐप्स", "इंस्टॉल्ड ऐप्स", "ऐप्स की लिस्ट",
                "ऐप्स दिखाओ", "कौन कौन से ऐप", "ऐप कंट्रोल"
            )
            if (explicitPhrases.any { lower.contains(it) }) {
                return FastIntentResult.ListInstalledApps
            }
            return null
        }

        fun isNotificationReadQuery(rawText: String): Boolean {
            if (parseLearnedRuleCommand(rawText) != null) return false
            val lower = rawText.trim().lowercase()
            if (!lower.contains("notification") && !lower.contains("नोटिफिकेशन")) return false
            // Keep panel/shade opening separate
            if (lower in setOf(
                    "notifications kholo", "notification panel", "notifications dikhao",
                    "notification bar", "नोटिफिकेशन खोलो", "नोटिफिकेशन दिखाओ", "नोटिफिकेशन पैनल"
                )
            ) {
                return false
            }
            return lower.containsAny(
                "padh", "bata", "suna", "check", "read", "kya", "koi", "new", "naya", "naye",
                "mere", "aaya", "aaye", "aayi", "पढ़", "बता", "सुना", "रीड", "चेक",
                "क्या", "कोई", "नया", "नये", "मेरे", "आया", "आए", "आई"
            )
        }

        fun parseMusicCommand(rawText: String): MusicVoiceCommand? {
            val text = rawText.trim()
            val lower = text.lowercase().trimEnd('.', '!', '?', '।')
            if (lower.containsAny("next song", "agla gaana", "agla gana", "next gaana", "next track", "gaana badlo", "gana change", "अगला गाना", "नेक्स्ट सॉन्ग")) {
                return MusicVoiceCommand.Next
            }
            if (lower.containsAny("previous song", "pichhla gaana", "pichla gaana", "prev track", "पिछला गाना")) {
                return MusicVoiceCommand.Previous
            }
            if (lower.containsAny(
                    "pause music", "music pause", "gaana roko", "gana roko", "gane roko",
                    "music band", "gaana band", "gana band", "stop music", "stop song",
                    "गाना रोको", "गाना बंद", "म्यूजिक बंद", "म्यूजिक रोको"
                )
            ) {
                return MusicVoiceCommand.Pause
            }

            // Specific song/artist play: "<query> gaana/song/music chalao/bajao" or "play <query> song/music"
            val beforeKeyword = Regex(
                "(?i)^(.+?)\\s+(?:ke\\s+)?(?:gaana|gana|gane|gaane|song|songs|music|गाना|गाने|गीत)\\s+(?:chalao|chala do|bajao|baja do|lagao|sunao|play|play karo|चलाओ|चला दो|बजाओ|सुनाओ|लगाओ)(?:\\s+karo)?$"
            ).find(text)
            if (beforeKeyword != null) {
                val q = beforeKeyword.groupValues[1]
                    .replace(Regex("(?i)^(saim|sam|jarvis|koi|ek|कोई|एक|अच्छा|new|naya|naye)\\b"), "")
                    .trim()
                return MusicVoiceCommand.Play(q)
            }
            val afterKeyword = Regex(
                "(?i)^(?:please\\s+)?(?:play|chalao|bajao|sunao|चलाओ|बजाओ)\\s+(?:the\\s+)?(?:song|songs|music|gaana|gana|gane|track|गाना|गाने)\\s+(.+)$"
            ).find(text)
            if (afterKeyword != null) {
                val q = afterKeyword.groupValues[1]
                    .replace(Regex("(?i)\\b(chalao|bajao|play|please|करो|चलाओ)\\b"), "")
                    .trim()
                return MusicVoiceCommand.Play(q)
            }

            if (lower.containsAny(
                    "play music", "play song", "play songs", "music chalao", "music bajao", "music play",
                    "gaana chalao", "gana chalao", "gane chalao", "gaane chalao",
                    "gaana chala do", "gana chala do", "gane chala do", "gane chalane",
                    "gaana bajao", "gana bajao", "gane bajao", "gaane bajao",
                    "gaana lagao", "gana lagao", "gane lagao", "song chalao", "songs chalao",
                    "गाना चलाओ", "गाने चलाओ", "गाना बजाओ", "गाने बजाओ", "म्यूजिक चलाओ", "गाना सुनाओ"
                )
            ) {
                return MusicVoiceCommand.Play("")
            }
            return null
        }

        private val NUMBER_WORD_MAP = mapOf(
            "1" to 1, "one" to 1, "ek" to 1, "एक" to 1,
            "2" to 2, "two" to 2, "do" to 2, "दो" to 2,
            "3" to 3, "three" to 3, "teen" to 3, "तीन" to 3,
            "4" to 4, "four" to 4, "char" to 4, "chaar" to 4, "चार" to 4,
            "5" to 5, "five" to 5, "paanch" to 5, "panch" to 5, "पांच" to 5, "पाँच" to 5,
            "6" to 6, "six" to 6, "chhah" to 6, "chhe" to 6, "che" to 6, "छह" to 6, "छे" to 6,
            "7" to 7, "seven" to 7, "saat" to 7, "sat" to 7, "सात" to 7,
            "8" to 8, "eight" to 8, "aath" to 8, "ath" to 8, "आठ" to 8,
            "9" to 9, "nine" to 9, "nau" to 9, "नौ" to 9,
            "10" to 10, "ten" to 10, "das" to 10, "दस" to 10
        )

        fun parseCreatureActionCommand(rawText: String): FastIntentResult.CreatureDemo? {
            val text = rawText.trim()
            val lower = text.lowercase().trimEnd('.', '!', '?', '।')
            if (lower.isBlank()) return null

            // Avoid stealing timers/alarms/volume/reminders
            val blockedUnits = lower.containsAny(
                "alarm", "timer", "minute", "min ", "ghante", "ghanta", "hour",
                "volume", "percent", "brightness", "rupay", "limit"
            )

            // 1. EMO finger number display (1..10)
            val wantsNumberDisplay = !blockedUnits && lower.containsAny(
                "dikhao", "dikha", "ungli", "ungliya", "ungliyan", "finger", "fingers",
                "count", "gin ", "ginti", "number", "haath se", "hath se",
                "दिखाओ", "दिखा", "उंगली", "उंगलियां", "गिन", "नंबर", "हाथ से"
            )
            if (wantsNumberDisplay) {
                val digitNum = Regex("\\b(10|[1-9])\\b").find(lower)?.groupValues?.get(1)?.toIntOrNull()
                val wordNum = if (digitNum == null) {
                    lower.split(Regex("[\\s,]+")).firstNotNullOfOrNull { tok ->
                        // Avoid matching "no" unless explicitly with "number"/"dikhao" etc.; still require explicit number context
                        NUMBER_WORD_MAP[tok]
                    }
                } else digitNum
                if (wordNum != null && wordNum in 1..10) {
                    return FastIntentResult.CreatureDemo(
                        spokenReply = "ये देखो $wordNum!",
                        mood = SituationMood.COOL,
                        gesture = HandGesture.NUMBER_COUNT,
                        number = wordNum,
                        motion = CreatureMotion.NONE,
                        durationMs = 6000L,
                        detail = "Number $wordNum"
                    )
                }
            }

            // 2. Body Motion animations
            if (lower.containsAny(
                    "bounce hoke", "bounce ho ke", "bounce kar", "bounce dikhao",
                    "uchhal ke", "uchhal kar", "jump kar", "jump karke", "kood ke",
                    "बाउंस हो", "बाउंस कर", "उछल के", "कूद के"
                ) || lower == "bounce"
            ) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "ये लो, bounce हो के दिखा दिया!",
                    mood = SituationMood.EXCITED,
                    gesture = HandGesture.CELEBRATE_UP,
                    motion = CreatureMotion.BOUNCE,
                    durationMs = 5500L,
                    detail = "Bouncing!"
                )
            }
            if (lower.containsAny("dance kar", "dance dikhao", "nach ke", "naach ke", "डांस कर", "नाच के")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "लो देखो मेरा dance!",
                    mood = SituationMood.EXCITED,
                    gesture = HandGesture.CELEBRATE_UP,
                    motion = CreatureMotion.DANCE,
                    durationMs = 6000L,
                    detail = "Dancing!"
                )
            }
            if (lower.containsAny("spin kar", "ghoom ke", "ghum ke", "स्पिन कर", "घूम के", "चक्कर खा")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "लो, घूम के दिखा दिया!",
                    mood = SituationMood.PLAYFUL,
                    gesture = HandGesture.NONE,
                    motion = CreatureMotion.SPIN,
                    durationMs = 5000L,
                    detail = "Spinning!"
                )
            }
            if (lower.containsAny("wiggle kar", "hil ke dikhao", "हिल के दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "ये लो wiggle!",
                    mood = SituationMood.PLAYFUL,
                    gesture = HandGesture.NONE,
                    motion = CreatureMotion.WIGGLE,
                    durationMs = 5000L,
                    detail = "Wiggling!"
                )
            }

            // 3. Specific EMO Hand Gestures
            if (lower.containsAny("hath hilao", "haath hilao", "hath dikhao", "haath dikhao", "wave kar", "wave hand", "हाथ हिलाओ", "हाथ दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "ये लो, हाथ हिला दिया!",
                    mood = SituationMood.SALUTE,
                    gesture = HandGesture.WAVE,
                    motion = CreatureMotion.NONE,
                    durationMs = 5500L,
                    detail = "Waving!"
                )
            }
            if (lower.containsAny("tali bajao", "taali bajao", "clap kar", "clapping", "ताली बजाओ", "क्लैप")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "तालियाँ!",
                    mood = SituationMood.CLAP,
                    gesture = HandGesture.CLAP,
                    motion = CreatureMotion.BOUNCE,
                    durationMs = 5500L,
                    detail = "Clapping!"
                )
            }
            if (lower.containsAny("thumbs up", "angootha dikhao", "अंगूठा दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "एकदम बढ़िया, Thumbs up!",
                    mood = SituationMood.THUMBS_UP,
                    gesture = HandGesture.THUMBS_UP,
                    motion = CreatureMotion.NONE,
                    durationMs = 5500L,
                    detail = "Thumbs Up!"
                )
            }
            if (lower.containsAny("heart dikhao", "dil dikhao", "दिल दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "ये तुम्हारे लिए दिल!",
                    mood = SituationMood.LOVE_WARM,
                    gesture = HandGesture.HEART,
                    motion = CreatureMotion.NONE,
                    durationMs = 5500L,
                    detail = "Heart!"
                )
            }

            // 4. Expressive Eye Animations on request
            if (lower.containsAny("has ke dikhao", "hans ke dikhao", "hasi dikhao", "laugh karke", "हँस के दिखाओ", "हंस के दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "हाहाहा, ये देखो!",
                    mood = SituationMood.JOY_LAUGH,
                    motion = CreatureMotion.BOUNCE,
                    durationMs = 5500L,
                    detail = "Laughing!"
                )
            }
            if (lower.containsAny("ro ke dikhao", "rona dikhao", "cry karke", "रो के दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "अरे, ये लो रो के दिखा दिया।",
                    mood = SituationMood.CRY,
                    motion = CreatureMotion.WIGGLE,
                    durationMs = 5500L,
                    detail = "Crying..."
                )
            }
            if (lower.containsAny("gussa dikhao", "angry hoke", "गुस्सा दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "देखो मेरा गुस्सा!",
                    mood = SituationMood.ANGRY,
                    motion = CreatureMotion.WIGGLE,
                    durationMs = 5000L,
                    detail = "Angry!"
                )
            }
            if (lower.containsAny("beep kar", "beep karke", "बीप करो")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "बीप बीप!",
                    mood = SituationMood.BEEPING,
                    motion = CreatureMotion.BOUNCE,
                    durationMs = 5000L,
                    detail = "Beep!"
                )
            }
            if (lower.containsAny("aankh maro", "wink kar", "आँख मारो")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "ये लो wink!",
                    mood = SituationMood.WINK,
                    motion = CreatureMotion.NONE,
                    durationMs = 4500L,
                    detail = "Wink!"
                )
            }
            if (lower.containsAny("celebrate kar", "khush hoke dikhao", "खुश हो के दिखाओ")) {
                return FastIntentResult.CreatureDemo(
                    spokenReply = "वाह, पार्टी टाइम!",
                    mood = SituationMood.EXCITED,
                    gesture = HandGesture.CELEBRATE_UP,
                    motion = CreatureMotion.BOUNCE,
                    durationMs = 5500L,
                    detail = "Celebrate!"
                )
            }

            return null
        }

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

            // Explicit dialect/language customization only; general output formatting & behavior rules go to parseLearnedRuleCommand
            val teachTriggers = listOf(
                "bolne ka style", "local bhasha",
                "meri bhasha", "language badlo", "bhasha badlo", "language change"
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

        fun parseLearnedRuleCommand(rawText: String): FastIntentResult? {
            val text = rawText.trim()
            val lower = text.lowercase()
            if (lower.length < 6) return null

            if (lower.containsAny(
                    "mere rules batao", "learned rules", "maine kya sikhaya", "kya seekha hai",
                    "sikhaye hue rules", "saare rules batao", "apne rules batao", "rules dikhao",
                    "मेरे रूल्स बताओ", "मैंने क्या सिखाया", "नियम बताओ", "क्या सीखा"
                )
            ) {
                return FastIntentResult.ListLearnedRules
            }

            if (lower.containsAny(
                    "saare rules hatao", "sab rules hatao", "rules reset",
                    "clear learned rules", "sab niyam hatao", "सारे नियम हटाओ", "सारे रूल्स हटाओ"
                )
            ) {
                return FastIntentResult.ClearLearnedRules("")
            }

            val forgetRuleMatch = Regex("(?i)^(?:ye\\s+|wo\\s+)?(?:rule|niyam|नियम)\\s+(?:hatao|hata do|delete karo|remove karo|bhool jao)\\s*(.*)$").find(text)
            if (forgetRuleMatch != null) {
                return FastIntentResult.ClearLearnedRules(forgetRuleMatch.groupValues[1].trim())
            }

            // Structural linguistic cues for teaching/correcting SAIM's output or standing behavior (zero domain hardcoding)
            val hasOutputProhibition = lower.containsAny(
                "nahi bolni", "nahi bolna", "nahi padhni", "nahi padhna", "nahi sunana",
                "mat bolo", "mat bolna", "mat bola karo", "mat padho", "mat padhna", "mat padha karo",
                "mat sunao", "mat sunana", "mat batana", "mat batao", "batana band", "bolna band",
                "puri nahi", "poori nahi", "pura mat", "poora mat", "puri mat", "poori mat",
                "pura nahi", "poora nahi", "detail mat", "details mat", "lamba mat", "jyada mat bol", "zyada mat bol",
                "aise mat bol", "ise mat bol", "is tarah mat bol",
                "don't say", "do not say", "don't read", "do not read", "never say", "stop saying",
                "नहीं बोलनी", "नहीं बोलना", "नहीं पढ़ना", "मत बोलो", "मत बोलना", "मत बोला करो",
                "मत पढ़ो", "मत पढ़ना", "मत सुनाओ", "मत बताओ", "पूरी नहीं", "पूरा मत"
            )

            val hasRestrictiveOutput = Regex(
                "(?i)(?:sirf|kewal|keval|only|just|सिर्फ|केवल)\\s+.+?\\b(?:batana|batao|bolna|bolo|padhna|padho|rakhna|rakho|chahiye|dena|do|sunana|tell|say|read|give|reply|respond|बताना|बताओ|बोलना|बोलो|पढ़ना|चाहिए|रखो)\\b"
            ).containsMatchIn(text) && !lower.containsAny("minute", "min ", "second", "sec ", "timer", "alarm", "song", "gaana", "gana")

            val hasStandingHabit = lower.containsAny(
                "ab se", "aaj se", "hamesha", "har baar", "jab bhi", "agli baar", "aage se",
                "from now on", "always ", "whenever ", "next time",
                "अब से", "आज से", "हमेशा", "हर बार", "जब भी", "अगली बार"
            ) && lower.containsAny(
                "bolo", "bolna", "batana", "batao", "padhna", "padho", "karna", "karo",
                "pooch", "puch", "rakho", "rakhna", "chahiye", "dena", "say", "tell", "reply",
                "बोलो", "बोलना", "बताना", "बताओ", "पढ़ना", "करो", "रखना", "चाहिए"
            )

            val hasHabitualEnding = lower.containsAny(
                "bola karo", "bataya karo", "diya karo", "padha karo", "rakha karo",
                "poochha karo", "poocha karo", "pucha karo", "jawab chhota", "jawab short",
                "short me jawab", "short me bolo", "chhote me bolo", "ek line me bolo", "ek line me jawab", "one line reply", "point wise",
                "बोला करो", "बताया करो", "दिया करो", "पढ़ा करो", "रखा करो"
            )

            val hasMetaFeedback = lower.containsAny(
                "output ka tareeka", "output ke tareeke", "output format", "output style",
                "reply format", "jawab dene ka", "batane ka tareeka", "batane ka tarika",
                "bolne ka tareeka", "bolne ka tarika", "tareeka badlo", "tarika badlo",
                "output badlo", "output change", "ise aise bolo", "is tarah bolo",
                "is tarah batao", "maine bola tha", "maine kaha tha", "tujhe bola tha",
                "rule banao", "rule add", "rule set", "नियम बनाओ", "तरीका बदलो"
            )

            val hasRememberInstruction = lower.containsAny(
                "yaad rakhna", "yaad rakho", "remember that", "note kar lo", "याद रखना"
            ) && lower.containsAny(
                "ab se", "hamesha", "batana", "bolna", "padhna", "chahiye", "mat ", "nahi ",
                "sirf ", "kewal ", "keval ", "जब भी", "हमेशा", "बताना", "बोलना"
            )

            val isTeachingRule = hasOutputProhibition ||
                hasRestrictiveOutput ||
                hasStandingHabit ||
                hasHabitualEnding ||
                hasMetaFeedback ||
                hasRememberInstruction

            if (!isTeachingRule) return null

            val cleanRule = text
                .replace(Regex("(?i)^(?:saim|sam|jarvis)[,\\s:-]+"), "")
                .replace(Regex("(?i)^(?:yaad rakhna(?:\\s+ki)?|yaad rakho(?:\\s+ki)?|note kar lo(?:\\s+ki)?|rule\\s*(?:set|add|banao)\\s*[:\\-]?)\\s*"), "")
                .trim()
                .ifBlank { text }

            return FastIntentResult.TeachLearnedRule(cleanRule)
        }

        fun parseWakeListeningToggle(rawText: String): FastIntentResult.SetWakeListening? {
            val clean = rawText.trim().lowercase().trimEnd('.', '!', '?', '।')
            if (clean.isBlank()) return null
            val offPhrases = setOf(
                "wake off", "wake band", "wake band karo", "wake band kar do",
                "wake word off", "wake word band", "wake word band karo", "wake word band kar do",
                "wake word stop", "stop wake", "stop wake word", "always on wake off",
                "वेक ऑफ", "वेक बंद", "वेक बंद करो", "वेक वर्ड बंद करो", "वेक वर्ड ऑफ"
            )
            val onPhrases = setOf(
                "wake on", "wake chalu", "wake chalu karo", "wake start",
                "wake word on", "wake word chalu", "wake word chalu karo", "start wake", "start wake word",
                "वेक ऑन", "वेक चालू करो", "वेक वर्ड ऑन", "वेक वर्ड चालू करो"
            )
            if (clean in offPhrases || offPhrases.any { clean.contains(it) }) {
                return FastIntentResult.SetWakeListening(enabled = false)
            }
            if (clean in onPhrases || onPhrases.any { clean.contains(it) }) {
                return FastIntentResult.SetWakeListening(enabled = true)
            }
            return null
        }

        fun parseGestureModeToggle(rawText: String): FastIntentResult.SetGestureMode? {
            val clean = rawText.trim().lowercase().trimEnd('.', '!', '?', '।')
            if (clean.isBlank()) return null
            val offPhrases = setOf(
                "disable gesture mode", "gesture mode off", "turn off gesture mode",
                "hand gesture off", "hand gesture mode off", "disable hand gesture",
                "touchless control off", "touchless mode off", "stop gesture mode",
                "gesture band karo", "gesture band kar do", "hand gesture band karo",
                "जेस्चर मोड बंद", "हैंड जेस्चर बंद", "जेस्चर बंद करो"
            )
            val onPhrases = setOf(
                "enable gesture mode", "gesture mode on", "turn on gesture mode",
                "hand gesture on", "hand gesture mode on", "enable hand gesture",
                "touchless control on", "touchless mode on", "start gesture mode",
                "gesture chalu karo", "gesture on karo", "hand gesture chalu karo",
                "जेस्चर मोड चालू", "हैंड जेस्चर चालू", "जेस्चर ऑन करो"
            )
            if (clean in offPhrases || offPhrases.any { clean.contains(it) }) {
                return FastIntentResult.SetGestureMode(enabled = false)
            }
            if (clean in onPhrases || onPhrases.any { clean.contains(it) }) {
                return FastIntentResult.SetGestureMode(enabled = true)
            }
            return null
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
