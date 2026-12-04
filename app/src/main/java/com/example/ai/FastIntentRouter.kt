package com.example.ai

import android.content.Context
import android.content.Intent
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
        val mood: SituationMood,
        val emoji: String = mood.primaryEmoji
    ) : FastIntentResult

    data class StartTraining(val taskHint: String) : FastIntentResult
    data class StopAndSaveTraining(val taskNameHint: String = "") : FastIntentResult
    data class TeachSpeakingStyle(
        val presetKey: String?,
        val customRule: String,
        val isReset: Boolean = false
    ) : FastIntentResult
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

        // 2b. Teach Speaking Style / Local Language / Hinglish Reset
        parseSpeakingStyleVoiceCommand(text)?.let { return it }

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
                state.isHomeScreen -> "अभी तुम होम स्क्रीन पर हो।"
                state.appLabel.isNotBlank() && state.appLabel != "Unknown" -> "अभी ${state.appLabel} खुला हुआ है।"
                else -> "स्क्रीन का पता नहीं चल पा रहा, एक बार Accessibility चेक कर लो।"
            }
            return FastIntentResult.Handled(reply, SituationMood.FOCUSED)
        }

        // 4b. Alarm, Timer, Calendar, Phone Call, Pin Shortcut, Wallpaper
        val alarmMatch = Regex("(?i)alarm\\s+(\\d{1,2})(?::(\\d{2}))?").find(lower)
        if (alarmMatch != null) {
            val hr = alarmMatch.groupValues[1].toIntOrNull() ?: 7
            val min = alarmMatch.groupValues[2].toIntOrNull() ?: 0
            val ok = deviceTools.setSystemAlarm(hr, min)
            val reply = if (ok) "$hr बजकर $min मिनट का अलार्म लगा दिया।" else "अलार्म सेट नहीं हो पाया।"
            return FastIntentResult.Handled(reply, if (ok) SituationMood.ALARM_TIMER else SituationMood.CAUTION)
        }
        val timerMatch = Regex("(?i)timer\\s+(\\d+)\\s*(min|minute|minutes|sec|second|seconds)?").find(lower)
        if (timerMatch != null) {
            val value = timerMatch.groupValues[1].toIntOrNull() ?: 1
            val isSec = timerMatch.groupValues[2].startsWith("sec")
            val secs = if (isSec) value else value * 60
            val ok = deviceTools.setSystemTimer(secs)
            val reply = if (ok) "$value ${if (isSec) "सेकंड" else "मिनट"} का टाइमर चालू कर दिया।" else "टाइमर सेट नहीं हो पाया।"
            return FastIntentResult.Handled(reply, if (ok) SituationMood.ALARM_TIMER else SituationMood.CAUTION)
        }
        if (lower.containsAny("aaj calendar", "calendar events", "aaj ki meeting", "schedule kya hai")) {
            return FastIntentResult.Handled(deviceTools.readTodayCalendarEvents(), SituationMood.CALENDAR)
        }
        if (lower.containsAny("shortcut pin", "home screen shortcut")) {
            val ok = deviceTools.pinJarvisQuickShortcut()
            return FastIntentResult.Handled(
                if (ok) "होम स्क्रीन पर Jarvis शॉर्टकट पिन करने का ऑप्शन भेज दिया!" else "शॉर्टकट पिन सपोर्ट नहीं है।",
                SituationMood.DESIGN
            )
        }
        if (lower.containsAny("wallpaper badlo", "jarvis wallpaper")) {
            val ok = deviceTools.setJarvisWallpaper()
            return FastIntentResult.Handled(
                if (ok) "वॉलपेपर जार्विस थीम पर सेट कर दिया!" else "वॉलपेपर सेट नहीं हो पाया।",
                SituationMood.DESIGN
            )
        }
        val callNumMatch = Regex("(?i)(?:call|dial|phone lagao)\\s+([+0-9][0-9\\s-]{5,})").find(text)
        if (callNumMatch != null) {
            val num = callNumMatch.groupValues[1].replace(" ", "")
            val ok = deviceTools.placeCall(num)
            return FastIntentResult.Handled(
                if (ok) "$num पर कॉल लगा रहा हूँ।" else "कॉल नहीं लग पाई।",
                SituationMood.CALL
            )
        }

        // 5. Time & Date
        if (lower.containsAny("kitne baje", "time kya", "samay kya", "what time")) {
            val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
            return FastIntentResult.Handled("अभी ${sdf.format(Date())} बजे हैं।", SituationMood.ALARM_TIMER)
        }
        if (lower.containsAny("kaun sa din", "aaj date", "tarikh", "what day", "today's date")) {
            val sdf = SimpleDateFormat("EEEE, d MMMM yyyy", Locale("hi", "IN"))
            return FastIntentResult.Handled("आज ${sdf.format(Date())} है।", SituationMood.ALARM_TIMER)
        }

        // 6. Battery
        if (lower.containsAny("battery kitni", "battery status", "charge kitna")) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = bm?.isCharging ?: false
            val msg = when {
                pct < 0 -> "बैटरी स्टेटस नहीं मिल पाया।"
                charging -> "बैटरी $pct प्रतिशत है और चार्ज हो रही है।"
                else -> "बैटरी $pct प्रतिशत बची है।"
            }
            return FastIntentResult.Handled(msg, SituationMood.BATTERY)
        }

        // 7. Notifications read / dismiss
        if (lower.containsAny("notifications padho", "notification padho", "kya notification aaya", "read notifications")) {
            val summary = JarvisNotif.buildReadableSummary()
            return FastIntentResult.Handled(summary, SituationMood.NOTIFICATION)
        }
        if (lower.containsAny("notifications hatao", "dismiss all", "sab notification clear")) {
            JarvisNotif.instance?.cancelAllNotifications()
            return FastIntentResult.Handled("सारी क्लियर होने वाली नोटिफिकेशन्स हटा दीं।", SituationMood.SUCCESS)
        }

        // 8. Torch / Flashlight / Brightness / Rotation / DND
        if (lower.containsAny("torch on", "torch jalao", "flashlight on", "light jalao")) {
            setTorch(true)
            return FastIntentResult.Handled("टॉर्च ऑन कर दी।", SituationMood.SUCCESS)
        }
        if (lower.containsAny("torch off", "torch band", "flashlight off", "light band")) {
            setTorch(false)
            return FastIntentResult.Handled("टॉर्च बंद कर दी।", SituationMood.SUCCESS)
        }
        if (lower.containsAny("brightness badhao", "brightness zyada", "screen bright", "brightness up")) {
            val (ok, msg) = deviceTools.adjustScreenBrightness(true)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.DESIGN else SituationMood.CAUTION)
        }
        if (lower.containsAny("brightness kam", "brightness ghatao", "brightness down", "dim screen")) {
            val (ok, msg) = deviceTools.adjustScreenBrightness(false)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.STEALTH else SituationMood.CAUTION)
        }
        if (lower.containsAny("auto rotate on", "rotation on")) {
            val (ok, msg) = deviceTools.setAutoRotate(true)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.SETTINGS_GEAR else SituationMood.CAUTION)
        }
        if (lower.containsAny("auto rotate off", "rotation lock", "rotate band")) {
            val (ok, msg) = deviceTools.setAutoRotate(false)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.SETTINGS_GEAR else SituationMood.CAUTION)
        }
        if (lower.containsAny("dnd on", "do not disturb on", "silent mode on")) {
            val (ok, msg) = deviceTools.setDndEnabled(true)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.STEALTH else SituationMood.CAUTION)
        }
        if (lower.containsAny("dnd off", "do not disturb off", "dnd band")) {
            val (ok, msg) = deviceTools.setDndEnabled(false)
            return FastIntentResult.Handled(msg, if (ok) SituationMood.SUCCESS else SituationMood.CAUTION)
        }

        // 9. Volume / Media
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
            return FastIntentResult.Handled("म्यूज़िक टॉगल कर दिया।", SituationMood.MUSIC)
        }

        // 10. Floating Overlay & Orb Appearance voice adjustments
        if (lower.containsAny("floating orb on", "overlay on", "floating orb chalao")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(enabled = true)) }
            OrbStateBus.updateOverlaySettings { it.copy(enabled = true) }
            return FastIntentResult.Handled("फ्लोटिंग ऑर्ब ऑन कर दिया, अब ये हर ऐप के ऊपर दिखेगा और टच पास-थ्रू रहेगा।", SituationMood.COOL)
        }
        if (lower.containsAny("floating orb off", "overlay off", "floating orb band")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(enabled = false)) }
            OrbStateBus.updateOverlaySettings { it.copy(enabled = false) }
            return FastIntentResult.Handled("फ्लोटिंग ऑर्ब बंद कर दिया।", SituationMood.STEALTH)
        }
        if (lower.contains("orb") && lower.containsAny("blue", "neela")) {
            configStore.updateConfig { it.copy(orbHueDegrees = 190f, overlay = it.overlay.copy(hueDegrees = 190f)) }
            OrbStateBus.setHue(190f)
            return FastIntentResult.Handled("ऑर्ब का रंग नीला कर दिया, मस्त लग रहा है!", SituationMood.DESIGN)
        }
        if (lower.contains("orb") && lower.containsAny("green", "hara")) {
            configStore.updateConfig { it.copy(orbHueDegrees = 100f, overlay = it.overlay.copy(hueDegrees = 100f)) }
            OrbStateBus.setHue(100f)
            return FastIntentResult.Handled("ऑर्ब को हरा कर दिया।", SituationMood.DESIGN)
        }
        if (lower.contains("orb") && lower.containsAny("orange", "default", "reset color")) {
            configStore.updateConfig { it.copy(orbHueDegrees = 0f, overlay = it.overlay.copy(hueDegrees = 0f)) }
            OrbStateBus.setHue(0f)
            return FastIntentResult.Handled("ऑर्ब वापस अपने क्लासिक ऑरेंज रंग में आ गया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb bada", "overlay bada", "orb size badhao")) {
            val nextSize = (OrbStateBus.overlaySettings.value.sizeDp + 24f).coerceAtMost(180f)
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(sizeDp = nextSize)) }
            OrbStateBus.updateOverlaySettings { it.copy(sizeDp = nextSize) }
            return FastIntentResult.Handled("फ्लोटिंग ऑर्ब थोड़ा बड़ा कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb chhota", "overlay chhota", "orb size kam")) {
            val nextSize = (OrbStateBus.overlaySettings.value.sizeDp - 24f).coerceAtLeast(48f)
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(sizeDp = nextSize)) }
            OrbStateBus.updateOverlaySettings { it.copy(sizeDp = nextSize) }
            return FastIntentResult.Handled("फ्लोटिंग ऑर्ब छोटा कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb left", "overlay left")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(positionPreset = "TOP_LEFT")) }
            OrbStateBus.updateOverlaySettings { it.copy(positionPreset = "TOP_LEFT") }
            return FastIntentResult.Handled("ऑर्ब को ऊपर बाईं तरफ शिफ्ट कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb right", "overlay right")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(positionPreset = "TOP_RIGHT")) }
            OrbStateBus.updateOverlaySettings { it.copy(positionPreset = "TOP_RIGHT") }
            return FastIntentResult.Handled("ऑर्ब को ऊपर दाईं तरफ शिफ्ट कर दिया।", SituationMood.DESIGN)
        }
        if (lower.containsAny("orb halka", "overlay transparent", "opacity kam")) {
            configStore.updateConfig { it.copy(overlay = it.overlay.copy(opacity = 0.55f)) }
            OrbStateBus.updateOverlaySettings { it.copy(opacity = 0.55f) }
            return FastIntentResult.Handled("फ्लोटिंग ऑर्ब को हल्का ट्रांसपेरेंट कर दिया।", SituationMood.DESIGN)
        }

        // 11. Global navigation
        if (lower == "back" || lower == "back jao" || lower == "peeche jao") {
            JarvisAccess.instance?.globalActionByName("BACK")
            return FastIntentResult.Handled("पीछे आ गए।", SituationMood.PHONE_AGENT)
        }
        if (lower == "home" || lower == "home screen" || lower == "home jao") {
            JarvisAccess.instance?.globalActionByName("HOME")
            return FastIntentResult.Handled("होम स्क्रीन पर आ गए।", SituationMood.PHONE_AGENT)
        }

        // 12. Direct Open App ("WhatsApp kholo", "YouTube kholo", "open Instagram")
        val openMatch = Regex("^(?:open|kholo|chalao)\\s+(.+)|(.+?)\\s+(?:kholo|open karo|chalao)$", RegexOption.IGNORE_CASE).find(text)
        if (openMatch != null) {
            val appName = (openMatch.groupValues[1].ifBlank { openMatch.groupValues[2] }).trim()
            if (appName.isNotBlank()) {
                val ok = JarvisAccess.instance?.launchAppWithFallback(appName) ?: launchPackageByName(appName)
                return if (ok) {
                    FastIntentResult.Handled("$appName खोल दिया।", SituationMood.OPEN_APP)
                } else {
                    FastIntentResult.Handled("$appName ऐप फोन में नहीं मिला।", SituationMood.CAUTION)
                }
            }
        }

        // 13. Quick Greetings (English + Hinglish + Hindi Devanagari STT)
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
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val match = pm.queryIntentActivities(main, 0).firstOrNull {
                it.loadLabel(pm).toString().contains(appName, ignoreCase = true)
            } ?: return false
            val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
            context.startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val QUICK_GREETINGS = setOf(
            "hi", "hii", "hello", "hey", "hey jarvis", "hi jarvis", "hello jarvis",
            "namaste", "namaskar", "kaise ho", "kya haal hai",
            "हेलो", "हलो", "हैलो", "हाय", "नमस्ते", "नमस्कार",
            "कैसे हो", "क्या हाल है", "हे जार्विस", "हेलो जार्विस", "हाय जार्विस"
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
                lower.containsAny("bhojpuri me bolo", "bhojpuri style", "bhojpuri seekho") -> SpeakingStylePreset.BHOJPURI.key
                lower.containsAny("haryanvi me bolo", "haryanvi style", "desi style me bolo", "haryanvi seekho") -> SpeakingStylePreset.HARYANVI.key
                lower.containsAny("punjabi me bolo", "punjabi style", "punjabi seekho") -> SpeakingStylePreset.PUNJABI_MIX.key
                lower.containsAny("bambaiya me bolo", "tapori style", "tapori me bolo") -> SpeakingStylePreset.BAMBAIYA.key
                lower.containsAny("marathi me bolo", "marathi style", "marathi seekho") -> SpeakingStylePreset.MARATHI_MIX.key
                lower.containsAny("pure hindi me bolo", "shuddh hindi me bolo") -> SpeakingStylePreset.SHUDDH_HINDI.key
                lower.containsAny("hinglish me bolo", "hinglish style") -> SpeakingStylePreset.HINGLISH_NATURAL.key
                else -> null
            }

            val teachTriggers = listOf(
                "bolne ka tareeka", "bolne ka tarika", "bolne ka style", "local bhasha",
                "meri bhasha", "aise bola karo", "is tarah bolo", "ise aise bolo"
            )
            val hasTeachTrigger = teachTriggers.any { lower.contains(it) }
            if (presetMatch == null && !hasTeachTrigger) return null

            var custom = text
            for (t in teachTriggers) {
                custom = custom.replace(Regex("(?i)${Regex.escape(t)}"), "")
            }
            custom = custom.replace(Regex("(?i)^[:\\s,-]*(seekho|badlo|set karo|sikhao|ye hai|ki)?[:\\s,-]*"), "").trim()

            return FastIntentResult.TeachSpeakingStyle(
                presetKey = presetMatch ?: SpeakingStylePreset.CUSTOM_LOCAL.key,
                customRule = custom,
                isReset = false
            )
        }
    }
}
