package com.example.orb

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar

enum class JarvisRunState(val label: String) {
    IDLE("IDLE"),
    WAKE("WAKE"),
    LISTENING("LISTENING"),
    THINKING("THINKING"),
    SPEAKING("SPEAKING"),
    TRAINING("WATCH & LEARN"),
    EXECUTING("EXECUTING"),
    ERROR("ERROR")
}

/**
 * 68 situation-aware expression & action emojis displayed inside the main & floating orb.
 */
enum class SituationMood(val primaryEmoji: String, val secondaryEmoji: String? = null) {
    // Core states
    IDLE_DAY(""),
    IDLE_NIGHT("🌙"),
    WAKE("✨"),
    LISTENING("👂"),
    THINKING("⏳", "🧠"),
    SPEAKING("🗣️"),
    TRAINING_WATCH("👀", "🎓"),
    TRAINING_SAVED("🎓", "✅"),

    // Facial expressions & human reactions (26)
    HAPPY("😄"),
    JOY_LAUGH("😂"),
    EXCITED("🤩"),
    LOVE_WARM("🥰"),
    CURIOUS("🤔"),
    COOL("😎"),
    PROUD("🥳"),
    EMPATHETIC("🥺"),
    SAD_COMFORT("😢"),
    PLAYFUL("😜"),
    WINK("😉"),
    FOCUSED("🧐"),
    SURPRISED("😲"),
    MIND_BLOWN("🤯"),
    CAUTION("😬"),
    SHOCKED("😵"),
    SLEEPY("😴"),
    RELIEVED("😌"),
    DETERMINED("😤"),
    SHY_SWEET("😊"),
    SALUTE("🫡"),
    NERD_STUDY("🤓"),
    GRATEFUL("🙏"),
    THUMBS_UP("👍"),
    CLAP("👏"),
    FIRE_HYPE("🔥"),

    // Phone control & automation (7)
    PHONE_AGENT("🤖"),
    OPEN_APP("🚀"),
    TAP("👆"),
    TYPE("⌨️"),
    SCROLL("📜"),
    CLIPBOARD("📋"),
    SETTINGS_GEAR("⚙️"),

    // Communication & reminders (6)
    NOTIFICATION("🔔"),
    CHAT_MSG("💬"),
    CALL("📞"),
    ALARM_TIMER("⏰"),
    CALENDAR("📅"),
    SOS_SIREN("🆘"),

    // Media, creator & coding (11)
    MUSIC("🎵"),
    VISION("👁️"),
    CAMERA("📸"),
    SEARCH("🔍"),
    NEWS("📰"),
    WEATHER("🌦️"),
    CODE("💻"),
    DESIGN("🎨"),
    YOUTUBE("▶️"),
    GITHUB_COMMIT("🐙"),
    GITHUB_BUILD("🔨"),

    // Monitoring, system & daily life (11)
    MONITOR_ALERT("🚨"),
    BATTERY("🔋"),
    CHARGING("⚡"),
    TEMPERATURE("🌡️"),
    STORAGE("💾"),
    STEALTH("🤫"),
    FINANCE("💰"),
    FITNESS("💪"),
    FOOD("🍕"),
    TRAVEL("🧭"),
    GAME("🎮"),
    SHOPPING("🛒"),
    MORNING_SUN("☀️"),

    // Outcomes
    ERROR("⚠️"),
    SUCCESS("✅")
}

data class OverlaySettings(
    val enabled: Boolean = false,
    val untouchable: Boolean = true,
    val sizeDp: Float = 88f,
    val opacity: Float = 0.92f,
    val hueDegrees: Float = 0f,
    val positionPreset: String = "TOP_RIGHT",
    val offsetXFraction: Float = 0.82f,
    val offsetYFraction: Float = 0.14f,
    val showEmoji: Boolean = true,
    val emojiScale: Float = 1.0f,
    val pulseSpeed: Float = 1.0f
)

data class OrbSnapshot(
    val runState: JarvisRunState = JarvisRunState.IDLE,
    val situation: SituationMood = SituationMood.IDLE_DAY,
    val customEmojiOverride: String? = null,
    val audioLevel: Float = 0f,
    val statusDetail: String = "Ready",
    val liveTranscript: String = "",
    val hueDegrees: Float = 0f,
    val showOrbInChat: Boolean = true
)

object OrbStateBus {
    private val _state = MutableStateFlow(OrbSnapshot())
    val state: StateFlow<OrbSnapshot> = _state.asStateFlow()

    private val _overlaySettings = MutableStateFlow(OverlaySettings())
    val overlaySettings: StateFlow<OverlaySettings> = _overlaySettings.asStateFlow()

    @Volatile
    var latestAudioLevel: Float = 0f
        private set

    fun setRunState(runState: JarvisRunState, detail: String = runState.label) {
        val defaultMood = when (runState) {
            JarvisRunState.IDLE -> if (isNightHour()) SituationMood.IDLE_NIGHT else SituationMood.IDLE_DAY
            JarvisRunState.WAKE -> SituationMood.WAKE
            JarvisRunState.LISTENING -> SituationMood.LISTENING
            JarvisRunState.THINKING -> SituationMood.THINKING
            JarvisRunState.SPEAKING -> SituationMood.SPEAKING
            JarvisRunState.TRAINING -> SituationMood.TRAINING_WATCH
            JarvisRunState.EXECUTING -> SituationMood.PHONE_AGENT
            JarvisRunState.ERROR -> SituationMood.ERROR
        }
        _state.update {
            it.copy(
                runState = runState,
                situation = defaultMood,
                customEmojiOverride = null,
                statusDetail = detail
            )
        }
    }

    fun setSituation(mood: SituationMood, customEmoji: String? = null, detail: String? = null) {
        _state.update { current ->
            current.copy(
                situation = mood,
                customEmojiOverride = customEmoji,
                statusDetail = detail ?: current.statusDetail
            )
        }
    }

    fun setAudioLevel(level: Float) {
        latestAudioLevel = level.coerceIn(0f, 1f)
    }

    fun setTranscript(text: String) {
        _state.update { it.copy(liveTranscript = text) }
    }

    fun setHue(hueDegrees: Float) {
        val normalized = ((hueDegrees % 360f) + 360f) % 360f
        _state.update { it.copy(hueDegrees = normalized) }
        _overlaySettings.update { it.copy(hueDegrees = normalized) }
    }

    fun updateOverlaySettings(transform: (OverlaySettings) -> OverlaySettings) {
        _overlaySettings.update(transform)
    }

    fun setOverlaySettings(settings: OverlaySettings) {
        _overlaySettings.value = settings
    }

    fun resolveEmojiForTextSituation(text: String, isUser: Boolean = false): SituationMood {
        val lower = text.lowercase()
        return when {
            lower.containsAny("sos", "bachao", "emergency") -> SituationMood.SOS_SIREN
            lower.containsAny("error", "fail", "galat", "nahi hua", "problem", "crash") -> SituationMood.SHOCKED
            lower.containsAny("warning", "careful", "dhyan", "confirm", "risky", "alert") -> SituationMood.CAUTION
            lower.containsAny("overheat", "garam", "temperature") -> SituationMood.TEMPERATURE
            lower.containsAny("storage", "memory full", "space") -> SituationMood.STORAGE
            lower.containsAny("charging", "charger") -> SituationMood.CHARGING
            lower.containsAny("battery") -> SituationMood.BATTERY
            lower.containsAny("youtube", "channel", "views", "subscribers", "video", "thumbnail", "reel") -> SituationMood.YOUTUBE
            lower.containsAny("code", "kotlin", "python", "javascript", "bug", "function", "compile") -> SituationMood.CODE
            lower.containsAny("github", "commit", "push", "repo", "branch", "pull request") -> SituationMood.GITHUB_COMMIT
            lower.containsAny("build", "apk", "gradle") -> SituationMood.GITHUB_BUILD
            lower.containsAny("weather", "mausam", "barish", "garmi", "thandi") -> SituationMood.WEATHER
            lower.containsAny("news", "khabar", "headlines") -> SituationMood.NEWS
            lower.containsAny("music", "gaana", "song", "spotify") -> SituationMood.MUSIC
            lower.containsAny("call", "phone lagao", "dial") -> SituationMood.CALL
            lower.containsAny("whatsapp", "sms", "message", "bhejo") -> SituationMood.CHAT_MSG
            lower.containsAny("alarm", "timer", "reminder", "yaad dilana") -> SituationMood.ALARM_TIMER
            lower.containsAny("calendar", "meeting", "event", "schedule") -> SituationMood.CALENDAR
            lower.containsAny("camera", "photo", "selfie", "pic") -> SituationMood.CAMERA
            lower.containsAny("seekh", "train", "sikhao", "watch") -> SituationMood.TRAINING_WATCH
            lower.containsAny("design", "poster", "banner", "color", "theme") -> SituationMood.DESIGN
            lower.containsAny("search", "dhoondho", "google", "wikipedia") -> SituationMood.SEARCH
            lower.containsAny("paisa", "rupay", "kharcha", "expense", "bank", "salary", "upi") -> SituationMood.FINANCE
            lower.containsAny("gym", "workout", "exercise", "run", "fitness", "health") -> SituationMood.FITNESS
            lower.containsAny("khana", "bhukh", "pizza", "chai", "coffee", "breakfast", "dinner", "lunch") -> SituationMood.FOOD
            lower.containsAny("travel", "trip", "route", "map", "goa", "mumbai", "train", "flight") -> SituationMood.TRAVEL
            lower.containsAny("game", "bgmi", "pubg", "play") -> SituationMood.GAME
            lower.containsAny("order", "amazon", "flipkart", "zomato", "shopping", "kharidna") -> SituationMood.SHOPPING
            lower.containsAny("padhai", "exam", "study", "notes", "book") -> SituationMood.NERD_STUDY
            lower.containsAny("good morning", "subah", "morning brief") -> SituationMood.MORNING_SUN
            lower.containsAny("good night", "so ja", "neend", "sleep") -> SituationMood.SLEEPY
            lower.containsAny("thank", "shukriya", "dhanyawad", "thanks") -> SituationMood.GRATEFUL
            lower.containsAny("love", "pyar", "sweet", "miss you") -> SituationMood.LOVE_WARM
            lower.containsAny("haha", "lol", "funny", "mazak", "hasi") -> SituationMood.JOY_LAUGH
            lower.containsAny("mubarak", "badhai", "awesome", "mast", "zabardast", "amazing", "wah", "jeete") -> SituationMood.EXCITED
            lower.containsAny("mind blown", "crazy", "unbelievable", "khatarnak") -> SituationMood.MIND_BLOWN
            lower.containsAny("fire", "lit", "op ", "bawaal", "solid") -> SituationMood.FIRE_HYPE
            lower.containsAny("shabash", "proud", "party", "celebrate") -> SituationMood.PROUD
            lower.containsAny("khush", "happy", "great", "badiya") -> SituationMood.HAPPY
            lower.containsAny("sorry", "sad", "dukhi", "udaas", "thak", "tired", "tension") -> SituationMood.EMPATHETIC
            lower.containsAny("relax", "shaant", "theek hai ab", "bach gaye") -> SituationMood.RELIEVED
            lower.containsAny("tease", "naughty", "hehe", "pagal") -> SituationMood.PLAYFUL
            lower.containsAny("secret", "chup", "quiet", "stealth") -> SituationMood.STEALTH
            lower.containsAny("soch", "kya", "kyun", "kaise", "idea", "hmm") -> SituationMood.CURIOUS
            lower.containsAny("done", "ho gaya", "complete", "ready", "success") -> SituationMood.SUCCESS
            lower.containsAny("cool", "swag", "chill", "bhai", "yaar") -> SituationMood.COOL
            lower.containsAny("yes sir", "roger", "boss", "salute") -> SituationMood.SALUTE
            isUser -> SituationMood.FOCUSED
            else -> SituationMood.SPEAKING
        }
    }

    private fun String.containsAny(vararg keys: String): Boolean = keys.any { this.contains(it) }

    private fun isNightHour(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 22 || hour < 5
    }
}
