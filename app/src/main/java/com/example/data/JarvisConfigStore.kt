package com.example.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.orb.OverlaySettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.io.File

private val Context.jarvisDataStore by preferencesDataStore(
    name = "jarvis_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class JarvisRuntimeConfig(
    val title: String = "SAIM",
    val userName: String = "Boss",
    val wakeWord: String = "saim",
    val stopWord: String = "stop",
    val wakeWordEnabled: Boolean = true,
    val orbHueDegrees: Float = 0f,
    val showChatOnHome: Boolean = true,
    val fontScaleMultiplier: Float = 1.0f,
    val overlay: OverlaySettings = OverlaySettings(),
    val elevenLabsVoiceId: String = "",
    val elevenLabsVoiceStatus: String = "Not tested",
    val elevenLabsVoiceOk: Boolean = false,
    val keepInvalidVoiceId: Boolean = false,
    val followUpSeconds: Int = 25,
    val agentMaxSteps: Int = 14,
    val continuousWatchEnabled: Boolean = true,
    val fastReplayEnabled: Boolean = true,
    val quietStartHour: Int = 23,
    val quietEndHour: Int = 7,
    val dailyScreenLimitMin: Int = 240,
    val instaLimitMin: Int = 45,
    val continuousBreakMin: Int = 45,
    val speakNotifications: Boolean = false,
    val freeTimeCheckinEnabled: Boolean = true,
    val morningBriefHour: Int = 8,
    val sosTrustedContacts: String = "",
    val githubOwnerRepo: String = "",
    val githubBranch: String = "main",
    val githubDirectToMain: Boolean = false,
    val youtubeDailyQuotaUsed: Int = 0,
    val activeChatFastModel: String = "gemini-3.5-flash-lite (Firebase AI)",
    val activeCodeStrongModel: String = "gemini-4-hydrogen (Firebase AI)",
    val activeVisionModel: String = "gemini-4-hydrogen (Firebase AI)",
    val activeAgentModel: String = "gemini-3.5-flash-lite (Firebase AI)",
    val speakingLanguageStyle: String = "HINGLISH_NATURAL",
    val customSpeakingPrompt: String = "",
    val lastError: String = "",
    val speakerGuardEnabled: Boolean = true,
    val ownerVoiceEnrolled: Boolean = false,
    val ownerVoiceThreshold: Float = 0.78f,
    val guestPermissionGranted: Boolean = false,
    val allowedControlPackages: Set<String> = emptySet(),
    val allowedControlCategories: Set<String> = emptySet(),
    val blockedControlPackages: Set<String> = emptySet(),
    val gestureModeEnabled: Boolean = false,
    val gestureWakeWord: String = "OPEN_PALM",
    val gestureWakeRequired: Boolean = false,
    val gestureCursorEnabled: Boolean = true,
    val gestureCursorSensitivity: Float = 1.25f,
    val gestureCursorSmoothing: Float = 0.55f,
    val gestureOverridesRaw: String = "",
    val customGesturesRaw: String = ""
)

data class JarvisSecrets(
    val geminiApiKey: String = "",
    val groqApiKey: String = "",
    val openRouterApiKey: String = "",
    val elevenLabsApiKey: String = "",
    val githubPat: String = "",
    val youtubeClientId: String = "",
    val youtubeClientSecret: String = "",
    val youtubeApiKey: String = "",
    val youtubeRefreshToken: String = "",
    val metaAccessToken: String = "",
    val metaAccountId: String = "",
    val safetyPin: String = "",
    val ownerVoiceprintJson: String = ""
)

class JarvisConfigStore(context: Context) {

    private val appContext = context.applicationContext
    private val privatePrefs = appContext.getSharedPreferences("jarvis_private_secrets", Context.MODE_PRIVATE)

    private object Keys {
        val TITLE = stringPreferencesKey("ui_title")
        val USER_NAME = stringPreferencesKey("user_name")
        val WAKE_WORD = stringPreferencesKey("wake_word")
        val STOP_WORD = stringPreferencesKey("stop_word")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val ORB_HUE = floatPreferencesKey("orb_hue")
        val SHOW_CHAT_HOME = booleanPreferencesKey("show_chat_home")
        val FONT_SCALE = floatPreferencesKey("font_scale")
        val OVERLAY_ENABLED = booleanPreferencesKey("overlay_enabled")
        val OVERLAY_UNTOUCHABLE = booleanPreferencesKey("overlay_untouchable")
        val OVERLAY_SIZE = floatPreferencesKey("overlay_size")
        val OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")
        val OVERLAY_HUE = floatPreferencesKey("overlay_hue")
        val OVERLAY_PRESET = stringPreferencesKey("overlay_preset")
        val OVERLAY_X = floatPreferencesKey("overlay_x")
        val OVERLAY_Y = floatPreferencesKey("overlay_y")
        val OVERLAY_PULSE_SPEED = floatPreferencesKey("overlay_pulse_speed")
        val VOICE_ID = stringPreferencesKey("eleven_voice_id")
        val VOICE_STATUS = stringPreferencesKey("eleven_voice_status")
        val VOICE_OK = booleanPreferencesKey("eleven_voice_ok")
        val KEEP_INVALID_VOICE = booleanPreferencesKey("keep_invalid_voice")
        val FOLLOWUP_SEC = intPreferencesKey("followup_sec")
        val AGENT_MAX_STEPS = intPreferencesKey("agent_max_steps")
        val CONTINUOUS_WATCH = booleanPreferencesKey("continuous_watch")
        val FAST_REPLAY = booleanPreferencesKey("fast_replay")
        val QUIET_START = intPreferencesKey("quiet_start")
        val QUIET_END = intPreferencesKey("quiet_end")
        val DAILY_LIMIT = intPreferencesKey("daily_limit")
        val INSTA_LIMIT = intPreferencesKey("insta_limit")
        val BREAK_MIN = intPreferencesKey("break_min")
        val SPEAK_NOTIFS = booleanPreferencesKey("speak_notifs")
        val FREE_TIME_ENABLED = booleanPreferencesKey("free_time_enabled")
        val MORNING_HOUR = intPreferencesKey("morning_hour")
        val SOS_CONTACTS = stringPreferencesKey("sos_contacts")
        val GH_REPO = stringPreferencesKey("gh_repo")
        val GH_BRANCH = stringPreferencesKey("gh_branch")
        val GH_DIRECT_MAIN = booleanPreferencesKey("gh_direct_main")
        val YT_QUOTA = intPreferencesKey("yt_quota")
        val MODEL_CHAT = stringPreferencesKey("model_chat")
        val MODEL_CODE = stringPreferencesKey("model_code")
        val MODEL_VISION = stringPreferencesKey("model_vision")
        val MODEL_AGENT = stringPreferencesKey("model_agent")
        val SPEAKING_STYLE = stringPreferencesKey("speaking_style")
        val CUSTOM_SPEAKING_PROMPT = stringPreferencesKey("custom_speaking_prompt")
        val LAST_ERROR = stringPreferencesKey("last_error")
        val LAST_CRASH = stringPreferencesKey("last_crash")
        val LAST_INTERACTION_MS = longPreferencesKey("last_interaction_ms")
        val MIGRATED_SAIM_V1 = booleanPreferencesKey("migrated_saim_v1")
        val SPEAKER_GUARD_ENABLED = booleanPreferencesKey("speaker_guard_enabled")
        val OWNER_VOICE_ENROLLED = booleanPreferencesKey("owner_voice_enrolled")
        val OWNER_VOICE_THRESHOLD = floatPreferencesKey("owner_voice_threshold")
        val GUEST_PERMISSION_GRANTED = booleanPreferencesKey("guest_permission_granted")
        val ALLOWED_CONTROL_PACKAGES = stringPreferencesKey("allowed_control_packages")
        val ALLOWED_CONTROL_CATEGORIES = stringPreferencesKey("allowed_control_categories")
        val BLOCKED_CONTROL_PACKAGES = stringPreferencesKey("blocked_control_packages")
        val GESTURE_MODE_ENABLED = booleanPreferencesKey("gesture_mode_enabled")
        val GESTURE_WAKE_WORD = stringPreferencesKey("gesture_wake_word")
        val GESTURE_WAKE_REQUIRED = booleanPreferencesKey("gesture_wake_required")
        val GESTURE_CURSOR_ENABLED = booleanPreferencesKey("gesture_cursor_enabled")
        val GESTURE_CURSOR_SENSITIVITY = floatPreferencesKey("gesture_cursor_sensitivity")
        val GESTURE_CURSOR_SMOOTHING = floatPreferencesKey("gesture_cursor_smoothing")
        val GESTURE_OVERRIDES_RAW = stringPreferencesKey("gesture_overrides_raw")
        val CUSTOM_GESTURES_RAW = stringPreferencesKey("custom_gestures_raw")
    }

    val configFlow: Flow<JarvisRuntimeConfig> = appContext.jarvisDataStore.data
        .catch { emit(emptyPreferences()) }
        .map { p ->
            val migratedSaim = p[Keys.MIGRATED_SAIM_V1] ?: false
            val rawTitle = p[Keys.TITLE] ?: "SAIM"
            val rawWake = p[Keys.WAKE_WORD] ?: "saim"
            val effectiveTitle = if (!migratedSaim && (rawTitle == "J.A.R.V.I.S" || rawTitle.equals("Jarvis", true))) "SAIM" else rawTitle
            val effectiveWake = if (!migratedSaim && rawWake.equals("jarvis", true)) "saim" else rawWake
        JarvisRuntimeConfig(
            title = effectiveTitle,
            userName = p[Keys.USER_NAME] ?: "Boss",
            wakeWord = effectiveWake,
            stopWord = (p[Keys.STOP_WORD] ?: "stop").lowercase().trim().ifBlank { "stop" },
            wakeWordEnabled = p[Keys.WAKE_WORD_ENABLED] ?: true,
            orbHueDegrees = p[Keys.ORB_HUE] ?: 0f,
            showChatOnHome = p[Keys.SHOW_CHAT_HOME] ?: true,
            fontScaleMultiplier = p[Keys.FONT_SCALE] ?: 1.0f,
            overlay = OverlaySettings(
                enabled = p[Keys.OVERLAY_ENABLED] ?: false,
                untouchable = p[Keys.OVERLAY_UNTOUCHABLE] ?: true,
                sizeDp = p[Keys.OVERLAY_SIZE] ?: 88f,
                opacity = p[Keys.OVERLAY_OPACITY] ?: 0.92f,
                hueDegrees = p[Keys.OVERLAY_HUE] ?: (p[Keys.ORB_HUE] ?: 0f),
                positionPreset = p[Keys.OVERLAY_PRESET] ?: "TOP_RIGHT",
                offsetXFraction = p[Keys.OVERLAY_X] ?: 0.82f,
                offsetYFraction = p[Keys.OVERLAY_Y] ?: 0.14f,
                pulseSpeed = p[Keys.OVERLAY_PULSE_SPEED] ?: 1.0f
            ),
            elevenLabsVoiceId = p[Keys.VOICE_ID] ?: "",
            elevenLabsVoiceStatus = p[Keys.VOICE_STATUS] ?: "Not tested",
            elevenLabsVoiceOk = p[Keys.VOICE_OK] ?: false,
            keepInvalidVoiceId = p[Keys.KEEP_INVALID_VOICE] ?: false,
            followUpSeconds = p[Keys.FOLLOWUP_SEC] ?: 25,
            agentMaxSteps = p[Keys.AGENT_MAX_STEPS] ?: 14,
            continuousWatchEnabled = p[Keys.CONTINUOUS_WATCH] ?: true,
            fastReplayEnabled = p[Keys.FAST_REPLAY] ?: true,
            quietStartHour = p[Keys.QUIET_START] ?: 23,
            quietEndHour = p[Keys.QUIET_END] ?: 7,
            dailyScreenLimitMin = p[Keys.DAILY_LIMIT] ?: 240,
            instaLimitMin = p[Keys.INSTA_LIMIT] ?: 45,
            continuousBreakMin = p[Keys.BREAK_MIN] ?: 45,
            speakNotifications = p[Keys.SPEAK_NOTIFS] ?: false,
            freeTimeCheckinEnabled = p[Keys.FREE_TIME_ENABLED] ?: true,
            morningBriefHour = p[Keys.MORNING_HOUR] ?: 8,
            sosTrustedContacts = p[Keys.SOS_CONTACTS] ?: "",
            githubOwnerRepo = p[Keys.GH_REPO] ?: "",
            githubBranch = p[Keys.GH_BRANCH] ?: "main",
            githubDirectToMain = p[Keys.GH_DIRECT_MAIN] ?: false,
            youtubeDailyQuotaUsed = p[Keys.YT_QUOTA] ?: 0,
            activeChatFastModel = p[Keys.MODEL_CHAT] ?: "gemini-3.5-flash-lite (Firebase AI)",
            activeCodeStrongModel = p[Keys.MODEL_CODE] ?: "gemini-4-hydrogen (Firebase AI)",
            activeVisionModel = p[Keys.MODEL_VISION] ?: "gemini-4-hydrogen (Firebase AI)",
            activeAgentModel = p[Keys.MODEL_AGENT] ?: "gemini-3.5-flash-lite (Firebase AI)",
            speakingLanguageStyle = p[Keys.SPEAKING_STYLE] ?: "HINGLISH_NATURAL",
            customSpeakingPrompt = p[Keys.CUSTOM_SPEAKING_PROMPT] ?: "",
            lastError = p[Keys.LAST_ERROR] ?: "",
            speakerGuardEnabled = p[Keys.SPEAKER_GUARD_ENABLED] ?: true,
            ownerVoiceEnrolled = p[Keys.OWNER_VOICE_ENROLLED] ?: false,
            ownerVoiceThreshold = p[Keys.OWNER_VOICE_THRESHOLD] ?: 0.78f,
            guestPermissionGranted = p[Keys.GUEST_PERMISSION_GRANTED] ?: false,
            allowedControlPackages = decodeCsvSet(p[Keys.ALLOWED_CONTROL_PACKAGES]),
            allowedControlCategories = decodeCsvSet(p[Keys.ALLOWED_CONTROL_CATEGORIES]),
            blockedControlPackages = decodeCsvSet(p[Keys.BLOCKED_CONTROL_PACKAGES]),
            gestureModeEnabled = p[Keys.GESTURE_MODE_ENABLED] ?: false,
            gestureWakeWord = p[Keys.GESTURE_WAKE_WORD] ?: "OPEN_PALM",
            gestureWakeRequired = p[Keys.GESTURE_WAKE_REQUIRED] ?: false,
            gestureCursorEnabled = p[Keys.GESTURE_CURSOR_ENABLED] ?: true,
            gestureCursorSensitivity = (p[Keys.GESTURE_CURSOR_SENSITIVITY] ?: 1.25f).coerceIn(0.75f, 1.85f),
            gestureCursorSmoothing = (p[Keys.GESTURE_CURSOR_SMOOTHING] ?: 0.55f).coerceIn(0.15f, 0.90f),
            gestureOverridesRaw = p[Keys.GESTURE_OVERRIDES_RAW] ?: "",
            customGesturesRaw = p[Keys.CUSTOM_GESTURES_RAW] ?: ""
        )
    }

    suspend fun getConfig(): JarvisRuntimeConfig = configFlow.first()

    suspend fun updateConfig(block: (JarvisRuntimeConfig) -> JarvisRuntimeConfig) {
        val current = getConfig()
        val updated = block(current)
        appContext.jarvisDataStore.edit { p ->
            p[Keys.MIGRATED_SAIM_V1] = true
            p[Keys.TITLE] = updated.title
            p[Keys.USER_NAME] = updated.userName
            p[Keys.WAKE_WORD] = updated.wakeWord.lowercase().trim().ifBlank { "saim" }
            p[Keys.STOP_WORD] = updated.stopWord.lowercase().trim().ifBlank { "stop" }
            p[Keys.WAKE_WORD_ENABLED] = updated.wakeWordEnabled
            p[Keys.ORB_HUE] = updated.orbHueDegrees
            p[Keys.SHOW_CHAT_HOME] = updated.showChatOnHome
            p[Keys.FONT_SCALE] = updated.fontScaleMultiplier
            p[Keys.OVERLAY_ENABLED] = updated.overlay.enabled
            p[Keys.OVERLAY_UNTOUCHABLE] = updated.overlay.untouchable
            p[Keys.OVERLAY_SIZE] = updated.overlay.sizeDp
            p[Keys.OVERLAY_OPACITY] = updated.overlay.opacity
            p[Keys.OVERLAY_HUE] = updated.overlay.hueDegrees
            p[Keys.OVERLAY_PRESET] = updated.overlay.positionPreset
            p[Keys.OVERLAY_X] = updated.overlay.offsetXFraction
            p[Keys.OVERLAY_Y] = updated.overlay.offsetYFraction
            p[Keys.OVERLAY_PULSE_SPEED] = updated.overlay.pulseSpeed
            p[Keys.VOICE_ID] = updated.elevenLabsVoiceId.trim()
            p[Keys.VOICE_STATUS] = updated.elevenLabsVoiceStatus
            p[Keys.VOICE_OK] = updated.elevenLabsVoiceOk
            p[Keys.KEEP_INVALID_VOICE] = updated.keepInvalidVoiceId
            p[Keys.FOLLOWUP_SEC] = updated.followUpSeconds
            p[Keys.AGENT_MAX_STEPS] = updated.agentMaxSteps
            p[Keys.CONTINUOUS_WATCH] = updated.continuousWatchEnabled
            p[Keys.FAST_REPLAY] = updated.fastReplayEnabled
            p[Keys.QUIET_START] = updated.quietStartHour
            p[Keys.QUIET_END] = updated.quietEndHour
            p[Keys.DAILY_LIMIT] = updated.dailyScreenLimitMin
            p[Keys.INSTA_LIMIT] = updated.instaLimitMin
            p[Keys.BREAK_MIN] = updated.continuousBreakMin
            p[Keys.SPEAK_NOTIFS] = updated.speakNotifications
            p[Keys.FREE_TIME_ENABLED] = updated.freeTimeCheckinEnabled
            p[Keys.MORNING_HOUR] = updated.morningBriefHour
            p[Keys.SOS_CONTACTS] = updated.sosTrustedContacts
            p[Keys.GH_REPO] = updated.githubOwnerRepo
            p[Keys.GH_BRANCH] = updated.githubBranch
            p[Keys.GH_DIRECT_MAIN] = updated.githubDirectToMain
            p[Keys.YT_QUOTA] = updated.youtubeDailyQuotaUsed
            p[Keys.MODEL_CHAT] = updated.activeChatFastModel
            p[Keys.MODEL_CODE] = updated.activeCodeStrongModel
            p[Keys.MODEL_VISION] = updated.activeVisionModel
            p[Keys.MODEL_AGENT] = updated.activeAgentModel
            p[Keys.SPEAKING_STYLE] = updated.speakingLanguageStyle
            p[Keys.CUSTOM_SPEAKING_PROMPT] = updated.customSpeakingPrompt
            p[Keys.LAST_ERROR] = updated.lastError
            p[Keys.SPEAKER_GUARD_ENABLED] = updated.speakerGuardEnabled
            p[Keys.OWNER_VOICE_ENROLLED] = updated.ownerVoiceEnrolled
            p[Keys.OWNER_VOICE_THRESHOLD] = updated.ownerVoiceThreshold
            p[Keys.GUEST_PERMISSION_GRANTED] = updated.guestPermissionGranted
            p[Keys.ALLOWED_CONTROL_PACKAGES] = updated.allowedControlPackages.joinToString(",")
            p[Keys.ALLOWED_CONTROL_CATEGORIES] = updated.allowedControlCategories.joinToString(",")
            p[Keys.BLOCKED_CONTROL_PACKAGES] = updated.blockedControlPackages.joinToString(",")
            p[Keys.GESTURE_MODE_ENABLED] = updated.gestureModeEnabled
            p[Keys.GESTURE_WAKE_WORD] = updated.gestureWakeWord
            p[Keys.GESTURE_WAKE_REQUIRED] = updated.gestureWakeRequired
            p[Keys.GESTURE_CURSOR_ENABLED] = updated.gestureCursorEnabled
            p[Keys.GESTURE_CURSOR_SENSITIVITY] = updated.gestureCursorSensitivity.coerceIn(0.75f, 1.85f)
            p[Keys.GESTURE_CURSOR_SMOOTHING] = updated.gestureCursorSmoothing.coerceIn(0.15f, 0.90f)
            p[Keys.GESTURE_OVERRIDES_RAW] = updated.gestureOverridesRaw
            p[Keys.CUSTOM_GESTURES_RAW] = updated.customGesturesRaw
        }
        syncFilesDirJson(updated)
    }

    enum class BundledSecretField {
        GROQ, OPENROUTER, ELEVENLABS
    }

    fun getSecrets(): JarvisSecrets = JarvisSecrets(
        geminiApiKey = privatePrefs.getString("gemini_key", "") ?: "",
        groqApiKey = resolveSecret("groq_key", "groq_key_cleared_sig", BuildConfig.GROQ_API_KEY),
        openRouterApiKey = resolveSecret("openrouter_key", "openrouter_key_cleared_sig", BuildConfig.OPENROUTER_API_KEY),
        elevenLabsApiKey = resolveSecret("elevenlabs_key", "elevenlabs_key_cleared_sig", BuildConfig.ELEVENLABS_API_KEY),
        githubPat = privatePrefs.getString("github_pat", "") ?: "",
        youtubeClientId = privatePrefs.getString("yt_client_id", "") ?: "",
        youtubeClientSecret = privatePrefs.getString("yt_client_secret", "") ?: "",
        youtubeApiKey = privatePrefs.getString("yt_api_key", "") ?: "",
        youtubeRefreshToken = privatePrefs.getString("yt_refresh_token", "") ?: "",
        metaAccessToken = privatePrefs.getString("meta_token", "") ?: "",
        metaAccountId = privatePrefs.getString("meta_account_id", "") ?: "",
        safetyPin = privatePrefs.getString("safety_pin", "") ?: "",
        ownerVoiceprintJson = privatePrefs.getString("owner_voiceprint", "") ?: ""
    )

    fun hasBundledSecret(field: BundledSecretField): Boolean =
        sanitizeBundledSecret(rawBundledValue(field)).isNotBlank()

    fun isUsingBundledDefault(field: BundledSecretField): Boolean {
        val bundled = sanitizeBundledSecret(rawBundledValue(field))
        if (bundled.isBlank()) return false
        val current = when (field) {
            BundledSecretField.GROQ -> resolveSecret("groq_key", "groq_key_cleared_sig", BuildConfig.GROQ_API_KEY)
            BundledSecretField.OPENROUTER -> resolveSecret("openrouter_key", "openrouter_key_cleared_sig", BuildConfig.OPENROUTER_API_KEY)
            BundledSecretField.ELEVENLABS -> resolveSecret("elevenlabs_key", "elevenlabs_key_cleared_sig", BuildConfig.ELEVENLABS_API_KEY)
        }
        return current == bundled
    }

    fun restoreBundledSecret(field: BundledSecretField) {
        val (prefKey, clearedKey) = when (field) {
            BundledSecretField.GROQ -> "groq_key" to "groq_key_cleared_sig"
            BundledSecretField.OPENROUTER -> "openrouter_key" to "openrouter_key_cleared_sig"
            BundledSecretField.ELEVENLABS -> "elevenlabs_key" to "elevenlabs_key_cleared_sig"
        }
        privatePrefs.edit()
            .remove(prefKey)
            .remove(clearedKey)
            .apply()
    }

    private fun rawBundledValue(field: BundledSecretField): String = when (field) {
        BundledSecretField.GROQ -> BuildConfig.GROQ_API_KEY
        BundledSecretField.OPENROUTER -> BuildConfig.OPENROUTER_API_KEY
        BundledSecretField.ELEVENLABS -> BuildConfig.ELEVENLABS_API_KEY
    }

    private fun resolveSecret(prefKey: String, clearedSigKey: String, bundledFallback: String): String {
        return resolveSecretValue(
            saved = privatePrefs.getString(prefKey, null),
            clearedSig = privatePrefs.getString(clearedSigKey, null),
            bundledFallback = bundledFallback
        )
    }

    companion object {
        fun decodeCsvSet(raw: String?): Set<String> =
            raw.orEmpty()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .toSet()

        fun sanitizeBundledSecret(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isBlank()) return ""
            if (trimmed.startsWith("YOUR_", ignoreCase = true) ||
                trimmed.endsWith("_DEFAULT_VALUE", ignoreCase = true)
            ) {
                return ""
            }
            return trimmed
        }

        fun bundledSignature(bundled: String): String =
            if (bundled.isBlank()) "" else bundled.hashCode().toString()

        fun resolveSecretValue(saved: String?, clearedSig: String?, bundledFallback: String?): String {
            val cleanSaved = saved?.trim().orEmpty()
            if (cleanSaved.isNotBlank()) return cleanSaved
            val cleanBundled = sanitizeBundledSecret(bundledFallback)
            if (cleanBundled.isBlank()) return ""
            if (!clearedSig.isNullOrBlank() && clearedSig == bundledSignature(cleanBundled)) {
                return ""
            }
            return cleanBundled
        }
    }

    fun saveSecrets(secrets: JarvisSecrets) {
        val editor = privatePrefs.edit()
            .putString("gemini_key", secrets.geminiApiKey.trim())
            .putString("github_pat", secrets.githubPat.trim())
            .putString("yt_client_id", secrets.youtubeClientId.trim())
            .putString("yt_client_secret", secrets.youtubeClientSecret.trim())
            .putString("yt_api_key", secrets.youtubeApiKey.trim())
            .putString("yt_refresh_token", secrets.youtubeRefreshToken.trim())
            .putString("meta_token", secrets.metaAccessToken.trim())
            .putString("meta_account_id", secrets.metaAccountId.trim())
            .putString("safety_pin", secrets.safetyPin.trim())
            .putString("owner_voiceprint", secrets.ownerVoiceprintJson)

        applyBundledAwareSecret(editor, "groq_key", "groq_key_cleared_sig", secrets.groqApiKey, BuildConfig.GROQ_API_KEY)
        applyBundledAwareSecret(editor, "openrouter_key", "openrouter_key_cleared_sig", secrets.openRouterApiKey, BuildConfig.OPENROUTER_API_KEY)
        applyBundledAwareSecret(editor, "elevenlabs_key", "elevenlabs_key_cleared_sig", secrets.elevenLabsApiKey, BuildConfig.ELEVENLABS_API_KEY)
        editor.apply()
    }

    private fun applyBundledAwareSecret(
        editor: android.content.SharedPreferences.Editor,
        prefKey: String,
        clearedSigKey: String,
        newValue: String,
        bundledFallback: String
    ) {
        val cleanNew = newValue.trim()
        val cleanBundled = sanitizeBundledSecret(bundledFallback)
        if (cleanNew.isNotBlank()) {
            editor.putString(prefKey, cleanNew)
            editor.remove(clearedSigKey)
        } else {
            editor.putString(prefKey, "")
            if (cleanBundled.isNotBlank()) {
                editor.putString(clearedSigKey, bundledSignature(cleanBundled))
            } else {
                editor.remove(clearedSigKey)
            }
        }
    }

    fun saveCrashLog(trace: String) {
        privatePrefs.edit().putString("last_crash_log", trace).apply()
    }

    fun consumeCrashLog(): String? {
        val log = privatePrefs.getString("last_crash_log", null)
        if (!log.isNullOrBlank()) {
            privatePrefs.edit().remove("last_crash_log").apply()
        }
        return log
    }

    suspend fun recordInteraction(tsMs: Long = System.currentTimeMillis()) {
        appContext.jarvisDataStore.edit { p ->
            p[Keys.LAST_INTERACTION_MS] = tsMs
        }
    }

    suspend fun getLastInteractionMs(): Long {
        return appContext.jarvisDataStore.data
            .catch { emit(emptyPreferences()) }
            .first()[Keys.LAST_INTERACTION_MS] ?: 0L
    }

    private fun syncFilesDirJson(cfg: JarvisRuntimeConfig) {
        try {
            val json = JSONObject().apply {
                put("title", cfg.title)
                put("wakeWord", cfg.wakeWord)
                put("stopWord", cfg.stopWord)
                put("wakeWordEnabled", cfg.wakeWordEnabled)
                put("orbHueDegrees", cfg.orbHueDegrees)
                put("showChatOnHome", cfg.showChatOnHome)
                put("overlayEnabled", cfg.overlay.enabled)
                put("overlayUntouchable", cfg.overlay.untouchable)
                put("overlayPreset", cfg.overlay.positionPreset)
                put("overlaySizeDp", cfg.overlay.sizeDp)
                put("overlayOpacity", cfg.overlay.opacity)
            }
            File(appContext.filesDir, "config.json").writeText(json.toString(2))
        } catch (_: Exception) {
        }
    }
}
