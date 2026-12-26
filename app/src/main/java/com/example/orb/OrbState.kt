package com.example.orb

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar
import java.util.concurrent.atomic.AtomicLong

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
 * Video-2 expressive eye shapes with natural blinking and saccades (strictly eyes-only, zero mouth).
 */
enum class EyePose {
    CRESCENT_GAZE,
    WIDE_RINGS,
    HALF_MOON_BOUNCE,
    HALF_LID_FOCUSED,
    THINKING_CURIOUS,
    CURVED_HAPPY,
    HOODED_DROOP,
    SLEEPING,
    LAUGH_EYES,
    CRY_EYES,
    BEEPING,
    LOVE_HEARTS,
    WINK_PLAYFUL,
    SURPRISED_WIDE,
    ANGRY_SERIOUS
}

enum class HandGesture {
    NONE,
    NUMBER_COUNT,
    WAVE,
    THUMBS_UP,
    CLAP,
    HEART,
    STOP_PALM,
    CELEBRATE_UP
}

enum class CreatureMotion {
    NONE,
    BOUNCE,
    DANCE,
    SPIN,
    WIGGLE
}

/**
 * Pure glowing white-shadow monochrome visuals rendered strictly above the eyes.
 */
enum class TopActionVisual {
    NONE,
    SLEEP_ZZZ,
    WAKE_HALO,
    LISTENING_EQ,
    THINKING_CLOUD,
    THINKING_QUESTION,
    SPEAKING_WAVES,
    TRAINING_REC,
    SUCCESS_CHECK,
    PHONE_TAP_SWIPE,
    OPEN_APP_CARD,
    CALL_HANDSET,
    CHAT_BUBBLE_DOTS,
    ALARM_CLOCK,
    CALENDAR_TICK,
    WEATHER_SUN_CLOUD,
    NEWS_BROADCAST,
    MUSIC_NOTES,
    SEARCH_LENS,
    CAMERA_SHUTTER,
    VIDEO_PLAY_FILM,
    CODE_TERMINAL,
    GEAR_BUILD,
    BATTERY_BOLT,
    THERMOMETER,
    FINANCE_COIN,
    DESIGN_SPARKLE,
    SOS_BEACON,
    CAUTION_HALO,
    ERROR_ALERT,
    BEEP_PULSE,
    LAUGH_SPARKS,
    HEART_GLOW
}

/**
 * Situation states for eyes expression & white-shadow action cue (no emojis, no mouth).
 */
enum class SituationMood {
    IDLE_DAY,
    IDLE_NIGHT,
    WAKE,
    LISTENING,
    THINKING,
    SPEAKING,
    TRAINING_WATCH,
    TRAINING_SAVED,
    HAPPY,
    JOY_LAUGH,
    EXCITED,
    LOVE_WARM,
    CURIOUS,
    COOL,
    PROUD,
    EMPATHETIC,
    SAD_COMFORT,
    CRY,
    BEEPING,
    ANGRY,
    PLAYFUL,
    WINK,
    FOCUSED,
    SURPRISED,
    MIND_BLOWN,
    CAUTION,
    SHOCKED,
    SLEEPY,
    RELIEVED,
    DETERMINED,
    SHY_SWEET,
    SALUTE,
    NERD_STUDY,
    GRATEFUL,
    THUMBS_UP,
    CLAP,
    FIRE_HYPE,
    PHONE_AGENT,
    OPEN_APP,
    TAP,
    TYPE,
    SCROLL,
    CLIPBOARD,
    SETTINGS_GEAR,
    NOTIFICATION,
    CHAT_MSG,
    CALL,
    ALARM_TIMER,
    CALENDAR,
    SOS_SIREN,
    MUSIC,
    VISION,
    CAMERA,
    SEARCH,
    NEWS,
    WEATHER,
    CODE,
    DESIGN,
    YOUTUBE,
    GITHUB_COMMIT,
    GITHUB_BUILD,
    MONITOR_ALERT,
    BATTERY,
    CHARGING,
    TEMPERATURE,
    STORAGE,
    STEALTH,
    FINANCE,
    FITNESS,
    FOOD,
    TRAVEL,
    GAME,
    SHOPPING,
    MORNING_SUN,
    ERROR,
    SUCCESS
}

data class OverlaySettings(
    val enabled: Boolean = false,
    val untouchable: Boolean = true,
    val sizeDp: Float = 104f,
    val opacity: Float = 0.94f,
    val hueDegrees: Float = 0f,
    val positionPreset: String = "TOP_RIGHT",
    val offsetXFraction: Float = 0.78f,
    val offsetYFraction: Float = 0.12f,
    val pulseSpeed: Float = 1.0f
)

data class OrbSnapshot(
    val runState: JarvisRunState = JarvisRunState.IDLE,
    val situation: SituationMood = SituationMood.SLEEPY,
    val audioLevel: Float = 0f,
    val statusDetail: String = "Ready",
    val liveTranscript: String = "",
    val hueDegrees: Float = 0f,
    val showOrbInChat: Boolean = true,
    val wakeSequenceId: Long = 1L,
    val activeSpeaker: com.example.voice.SpeakerIdentity = com.example.voice.SpeakerIdentity.OWNER,
    val lastSpeakerScore: Float = 1f,
    val handGesture: HandGesture = HandGesture.NONE,
    val handNumber: Int = 0,
    val creatureMotion: CreatureMotion = CreatureMotion.NONE,
    val actionExpiresAtMs: Long = 0L,
    val gestureModeActive: Boolean = false,
    val handDetected: Boolean = false,
    val lastHandGestureAction: String = "",
    val gestureWakeUnlocked: Boolean = true,
    val gestureWakeWordLabel: String = "Open Palm",
    val cursorEnabled: Boolean = true
)

data class GestureCursorSnapshot(
    val visible: Boolean = false,
    val cursorX: Float = 0.5f,
    val cursorY: Float = 0.5f,
    val isPinching: Boolean = false,
    val unlocked: Boolean = true
)

object OrbStateBus {
    private val wakeSeqCounter = AtomicLong(1L)
    private val _state = MutableStateFlow(OrbSnapshot(wakeSequenceId = 1L))
    val state: StateFlow<OrbSnapshot> = _state.asStateFlow()

    private val _cursorState = MutableStateFlow(GestureCursorSnapshot())
    val cursorState: StateFlow<GestureCursorSnapshot> = _cursorState.asStateFlow()

    private val _overlaySettings = MutableStateFlow(OverlaySettings())
    val overlaySettings: StateFlow<OverlaySettings> = _overlaySettings.asStateFlow()

    @Volatile
    var latestAudioLevel: Float = 0f
        private set

    fun setActiveSpeaker(identity: com.example.voice.SpeakerIdentity, score: Float = 1f) {
        _state.update { it.copy(activeSpeaker = identity, lastSpeakerScore = score) }
    }

    fun triggerWakeIntro() {
        val nextSeq = wakeSeqCounter.incrementAndGet()
        _state.update { it.copy(wakeSequenceId = nextSeq) }
    }

    fun setRunState(runState: JarvisRunState, detail: String = runState.label) {
        val defaultMood = when (runState) {
            JarvisRunState.IDLE -> SituationMood.SLEEPY
            JarvisRunState.WAKE -> SituationMood.WAKE
            JarvisRunState.LISTENING -> SituationMood.LISTENING
            JarvisRunState.THINKING -> SituationMood.THINKING
            JarvisRunState.SPEAKING -> SituationMood.SPEAKING
            JarvisRunState.TRAINING -> SituationMood.TRAINING_WATCH
            JarvisRunState.EXECUTING -> SituationMood.PHONE_AGENT
            JarvisRunState.ERROR -> SituationMood.ERROR
        }
        val shouldReplayIntro = runState == JarvisRunState.WAKE && _state.value.runState != JarvisRunState.WAKE
        val nextWakeSeq = if (shouldReplayIntro) wakeSeqCounter.incrementAndGet() else _state.value.wakeSequenceId
        val nowMs = System.currentTimeMillis()
        _state.update { cur ->
            val keepAction = runState != JarvisRunState.IDLE && cur.actionExpiresAtMs > nowMs
            cur.copy(
                runState = runState,
                situation = if (keepAction && runState == JarvisRunState.LISTENING) cur.situation else defaultMood,
                statusDetail = detail,
                wakeSequenceId = nextWakeSeq,
                handGesture = if (keepAction) cur.handGesture else HandGesture.NONE,
                handNumber = if (keepAction) cur.handNumber else 0,
                creatureMotion = if (keepAction) cur.creatureMotion else CreatureMotion.NONE,
                actionExpiresAtMs = if (keepAction) cur.actionExpiresAtMs else 0L
            )
        }
    }

    fun setSpeakingWithMood(detectedMood: SituationMood, detail: String = "Speaking...") {
        val nowMs = System.currentTimeMillis()
        _state.update { current ->
            val actionStillActive = current.actionExpiresAtMs > nowMs
            val keptMood = when {
                actionStillActive && current.situation !in setOf(
                    SituationMood.SPEAKING,
                    SituationMood.SLEEPY,
                    SituationMood.LISTENING,
                    SituationMood.THINKING
                ) -> current.situation
                detectedMood != SituationMood.SPEAKING -> detectedMood
                current.runState == JarvisRunState.SPEAKING &&
                    current.situation !in setOf(
                        SituationMood.SPEAKING,
                        SituationMood.IDLE_DAY,
                        SituationMood.IDLE_NIGHT,
                        SituationMood.SLEEPY,
                        SituationMood.WAKE,
                        SituationMood.LISTENING,
                        SituationMood.THINKING
                    ) -> current.situation
                else -> SituationMood.SPEAKING
            }
            val inferredHand = when {
                actionStillActive -> current.handGesture
                keptMood == SituationMood.THUMBS_UP -> HandGesture.THUMBS_UP
                keptMood == SituationMood.CLAP -> HandGesture.CLAP
                keptMood == SituationMood.SALUTE -> HandGesture.WAVE
                keptMood == SituationMood.LOVE_WARM -> HandGesture.HEART
                else -> HandGesture.NONE
            }
            current.copy(
                runState = JarvisRunState.SPEAKING,
                situation = keptMood,
                statusDetail = detail,
                handGesture = inferredHand,
                handNumber = if (actionStillActive) current.handNumber else 0,
                creatureMotion = if (actionStillActive) current.creatureMotion else CreatureMotion.NONE,
                actionExpiresAtMs = if (actionStillActive) current.actionExpiresAtMs else 0L
            )
        }
    }

    fun setSituation(mood: SituationMood, detail: String? = null) {
        val shouldReplayIntro = mood == SituationMood.WAKE && _state.value.situation != SituationMood.WAKE
        val nextWakeSeq = if (shouldReplayIntro) wakeSeqCounter.incrementAndGet() else _state.value.wakeSequenceId
        val nowMs = System.currentTimeMillis()
        _state.update { current ->
            val actionStillActive = current.actionExpiresAtMs > nowMs
            val inferredHand = when {
                actionStillActive -> current.handGesture
                mood == SituationMood.THUMBS_UP -> HandGesture.THUMBS_UP
                mood == SituationMood.CLAP -> HandGesture.CLAP
                mood == SituationMood.SALUTE -> HandGesture.WAVE
                mood == SituationMood.LOVE_WARM -> HandGesture.HEART
                else -> HandGesture.NONE
            }
            current.copy(
                situation = mood,
                statusDetail = detail ?: current.statusDetail,
                wakeSequenceId = nextWakeSeq,
                handGesture = inferredHand,
                handNumber = if (actionStillActive) current.handNumber else 0,
                creatureMotion = if (actionStillActive) current.creatureMotion else CreatureMotion.NONE,
                actionExpiresAtMs = if (actionStillActive) current.actionExpiresAtMs else 0L
            )
        }
    }

    fun triggerCreatureAction(
        mood: SituationMood? = null,
        gesture: HandGesture = HandGesture.NONE,
        number: Int = 0,
        motion: CreatureMotion = CreatureMotion.NONE,
        durationMs: Long = 5200L,
        detail: String? = null
    ) {
        val expiry = System.currentTimeMillis() + durationMs.coerceIn(1500L, 12_000L)
        _state.update { cur ->
            cur.copy(
                situation = mood ?: cur.situation,
                statusDetail = detail ?: cur.statusDetail,
                handGesture = gesture,
                handNumber = number.coerceIn(0, 10),
                creatureMotion = motion,
                actionExpiresAtMs = expiry
            )
        }
    }

    fun setAudioLevel(level: Float) {
        latestAudioLevel = level.coerceIn(0f, 1f)
    }

    fun setGestureModeStatus(
        enabled: Boolean,
        handDetected: Boolean,
        lastAction: String? = null,
        wakeUnlocked: Boolean? = null,
        wakeWordLabel: String? = null,
        cursorEnabled: Boolean? = null
    ) {
        val nextDetected = enabled && handDetected
        val cur = _state.value
        val nextAction = lastAction ?: if (!enabled) "" else cur.lastHandGestureAction
        val nextUnlocked = wakeUnlocked ?: cur.gestureWakeUnlocked
        val nextWakeLabel = wakeWordLabel ?: cur.gestureWakeWordLabel
        val nextCursorEnabled = cursorEnabled ?: cur.cursorEnabled

        _cursorState.update { c ->
            val nextVisible = nextDetected && nextCursorEnabled
            if (c.visible == nextVisible && c.unlocked == nextUnlocked) c
            else c.copy(visible = nextVisible, unlocked = nextUnlocked)
        }

        if (cur.gestureModeActive == enabled &&
            cur.handDetected == nextDetected &&
            cur.lastHandGestureAction == nextAction &&
            cur.gestureWakeUnlocked == nextUnlocked &&
            cur.gestureWakeWordLabel == nextWakeLabel &&
            cur.cursorEnabled == nextCursorEnabled
        ) {
            return
        }

        _state.update { s ->
            s.copy(
                gestureModeActive = enabled,
                handDetected = nextDetected,
                lastHandGestureAction = nextAction,
                gestureWakeUnlocked = nextUnlocked,
                gestureWakeWordLabel = nextWakeLabel,
                cursorEnabled = nextCursorEnabled
            )
        }
    }

    fun updateGestureCursor(nx: Float, ny: Float, isPinching: Boolean) {
        val cx = nx.coerceIn(0.02f, 0.98f)
        val cy = ny.coerceIn(0.02f, 0.98f)
        _cursorState.update { cur ->
            if (cur.cursorX == cx && cur.cursorY == cy && cur.isPinching == isPinching) cur
            else cur.copy(
                cursorX = cx,
                cursorY = cy,
                isPinching = isPinching
            )
        }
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

    /**
     * Maps current SAIM runState + SituationMood to the exact Video-2 EyePose
     * and the pure White-Shadow TopActionVisual above the eyes.
     */
    fun resolveVisualStyle(snapshot: OrbSnapshot): Pair<EyePose, TopActionVisual> {
        val isIdleSleepMood = snapshot.situation == SituationMood.IDLE_DAY ||
            snapshot.situation == SituationMood.IDLE_NIGHT ||
            snapshot.situation == SituationMood.SLEEPY
        val activeCreatureAction = snapshot.actionExpiresAtMs > System.currentTimeMillis() &&
            snapshot.runState != JarvisRunState.IDLE &&
            snapshot.runState != JarvisRunState.ERROR &&
            snapshot.runState != JarvisRunState.THINKING

        val topVisual = when {
            snapshot.runState == JarvisRunState.IDLE && isIdleSleepMood -> TopActionVisual.SLEEP_ZZZ
            snapshot.runState == JarvisRunState.ERROR -> TopActionVisual.ERROR_ALERT
            snapshot.runState == JarvisRunState.THINKING && snapshot.situation == SituationMood.THINKING -> TopActionVisual.THINKING_QUESTION
            !activeCreatureAction && snapshot.runState == JarvisRunState.LISTENING && snapshot.situation == SituationMood.LISTENING -> TopActionVisual.LISTENING_EQ
            snapshot.runState == JarvisRunState.TRAINING -> TopActionVisual.TRAINING_REC
            snapshot.runState == JarvisRunState.WAKE -> TopActionVisual.WAKE_HALO
            else -> when (snapshot.situation) {
                SituationMood.IDLE_DAY, SituationMood.IDLE_NIGHT, SituationMood.SLEEPY -> TopActionVisual.SLEEP_ZZZ
                SituationMood.WAKE, SituationMood.SURPRISED -> TopActionVisual.WAKE_HALO
                SituationMood.LISTENING -> TopActionVisual.LISTENING_EQ
                SituationMood.THINKING, SituationMood.CURIOUS, SituationMood.NERD_STUDY -> TopActionVisual.THINKING_QUESTION
                SituationMood.SPEAKING -> TopActionVisual.SPEAKING_WAVES
                SituationMood.TRAINING_WATCH -> TopActionVisual.TRAINING_REC
                SituationMood.BEEPING, SituationMood.MONITOR_ALERT -> TopActionVisual.BEEP_PULSE
                SituationMood.JOY_LAUGH, SituationMood.PLAYFUL -> TopActionVisual.LAUGH_SPARKS
                SituationMood.LOVE_WARM, SituationMood.SHY_SWEET -> TopActionVisual.HEART_GLOW
                SituationMood.CRY, SituationMood.SAD_COMFORT, SituationMood.EMPATHETIC -> TopActionVisual.NONE
                SituationMood.TRAINING_SAVED, SituationMood.SUCCESS, SituationMood.GRATEFUL,
                SituationMood.THUMBS_UP, SituationMood.RELIEVED, SituationMood.SALUTE -> TopActionVisual.SUCCESS_CHECK
                SituationMood.PHONE_AGENT, SituationMood.TAP, SituationMood.TYPE,
                SituationMood.SCROLL, SituationMood.CLIPBOARD -> TopActionVisual.PHONE_TAP_SWIPE
                SituationMood.OPEN_APP -> TopActionVisual.OPEN_APP_CARD
                SituationMood.CALL -> TopActionVisual.CALL_HANDSET
                SituationMood.CHAT_MSG, SituationMood.NOTIFICATION -> TopActionVisual.CHAT_BUBBLE_DOTS
                SituationMood.ALARM_TIMER -> TopActionVisual.ALARM_CLOCK
                SituationMood.CALENDAR -> TopActionVisual.CALENDAR_TICK
                SituationMood.WEATHER, SituationMood.MORNING_SUN -> TopActionVisual.WEATHER_SUN_CLOUD
                SituationMood.NEWS -> TopActionVisual.NEWS_BROADCAST
                SituationMood.MUSIC, SituationMood.CLAP -> TopActionVisual.MUSIC_NOTES
                SituationMood.SEARCH, SituationMood.TRAVEL -> TopActionVisual.SEARCH_LENS
                SituationMood.CAMERA, SituationMood.VISION -> TopActionVisual.CAMERA_SHUTTER
                SituationMood.YOUTUBE, SituationMood.GAME -> TopActionVisual.VIDEO_PLAY_FILM
                SituationMood.CODE, SituationMood.GITHUB_COMMIT -> TopActionVisual.CODE_TERMINAL
                SituationMood.GITHUB_BUILD, SituationMood.SETTINGS_GEAR -> TopActionVisual.GEAR_BUILD
                SituationMood.BATTERY, SituationMood.CHARGING, SituationMood.STORAGE, SituationMood.FITNESS -> TopActionVisual.BATTERY_BOLT
                SituationMood.TEMPERATURE -> TopActionVisual.THERMOMETER
                SituationMood.FINANCE, SituationMood.SHOPPING -> TopActionVisual.FINANCE_COIN
                SituationMood.DESIGN, SituationMood.HAPPY, SituationMood.EXCITED,
                SituationMood.PROUD, SituationMood.FIRE_HYPE,
                SituationMood.MIND_BLOWN, SituationMood.COOL,
                SituationMood.WINK, SituationMood.FOOD -> TopActionVisual.DESIGN_SPARKLE
                SituationMood.SOS_SIREN -> TopActionVisual.SOS_BEACON
                SituationMood.CAUTION, SituationMood.DETERMINED, SituationMood.ANGRY -> TopActionVisual.CAUTION_HALO
                SituationMood.ERROR, SituationMood.SHOCKED -> TopActionVisual.ERROR_ALERT
                SituationMood.FOCUSED, SituationMood.STEALTH -> TopActionVisual.NONE
            }
        }

        val eyePose = when {
            snapshot.runState == JarvisRunState.IDLE && isIdleSleepMood -> EyePose.SLEEPING
            snapshot.runState == JarvisRunState.ERROR -> EyePose.HOODED_DROOP
            !activeCreatureAction && snapshot.runState == JarvisRunState.LISTENING -> EyePose.WIDE_RINGS
            !activeCreatureAction && snapshot.runState == JarvisRunState.WAKE -> EyePose.WIDE_RINGS
            snapshot.runState == JarvisRunState.THINKING -> EyePose.THINKING_CURIOUS
            snapshot.runState == JarvisRunState.TRAINING -> EyePose.HALF_LID_FOCUSED
            !activeCreatureAction && snapshot.runState == JarvisRunState.SPEAKING && snapshot.situation == SituationMood.SPEAKING -> EyePose.HALF_MOON_BOUNCE
            else -> when (snapshot.situation) {
                SituationMood.IDLE_DAY, SituationMood.IDLE_NIGHT, SituationMood.SLEEPY -> EyePose.SLEEPING

                SituationMood.WAKE, SituationMood.LISTENING,
                SituationMood.CAMERA, SituationMood.VISION -> EyePose.WIDE_RINGS

                SituationMood.SURPRISED, SituationMood.MIND_BLOWN, SituationMood.SHOCKED -> EyePose.SURPRISED_WIDE

                SituationMood.JOY_LAUGH, SituationMood.PLAYFUL, SituationMood.CLAP -> EyePose.LAUGH_EYES

                SituationMood.CRY, SituationMood.SAD_COMFORT, SituationMood.EMPATHETIC -> EyePose.CRY_EYES

                SituationMood.BEEPING, SituationMood.ALARM_TIMER, SituationMood.SOS_SIREN,
                SituationMood.MONITOR_ALERT, SituationMood.NOTIFICATION -> EyePose.BEEPING

                SituationMood.LOVE_WARM, SituationMood.SHY_SWEET -> EyePose.LOVE_HEARTS

                SituationMood.WINK, SituationMood.COOL -> EyePose.WINK_PLAYFUL

                SituationMood.ANGRY, SituationMood.CAUTION -> EyePose.ANGRY_SERIOUS

                SituationMood.HAPPY, SituationMood.EXCITED,
                SituationMood.GRATEFUL, SituationMood.THUMBS_UP,
                SituationMood.TRAINING_SAVED, SituationMood.SUCCESS,
                SituationMood.PROUD, SituationMood.RELIEVED, SituationMood.MORNING_SUN -> EyePose.CURVED_HAPPY

                SituationMood.SPEAKING, SituationMood.MUSIC, SituationMood.FIRE_HYPE,
                SituationMood.GAME -> EyePose.HALF_MOON_BOUNCE

                SituationMood.THINKING, SituationMood.CURIOUS, SituationMood.NERD_STUDY -> EyePose.THINKING_CURIOUS

                SituationMood.FOCUSED, SituationMood.TRAINING_WATCH,
                SituationMood.CODE, SituationMood.GITHUB_COMMIT, SituationMood.GITHUB_BUILD,
                SituationMood.PHONE_AGENT, SituationMood.TAP, SituationMood.TYPE,
                SituationMood.SCROLL, SituationMood.SETTINGS_GEAR, SituationMood.SEARCH,
                SituationMood.CALENDAR, SituationMood.DETERMINED, SituationMood.STEALTH,
                SituationMood.SALUTE -> EyePose.HALF_LID_FOCUSED

                SituationMood.ERROR, SituationMood.TEMPERATURE -> EyePose.HOODED_DROOP

                else -> EyePose.CRESCENT_GAZE
            }
        }

        return eyePose to topVisual
    }

    fun resolveSituationMood(text: String, isUser: Boolean = false): SituationMood {
        val lower = text.lowercase()
        return when {
            lower.containsAny("sos", "bachao", "emergency") -> SituationMood.SOS_SIREN
            lower.containsAny("cry", "crying", "rona", "ro raha", "ro rahi", "aansu", "ansoo", "tear", "tears", "रो ", "रोना", "आँसू", "दुखी", "उदास", "dukhi", "udaas", "sad") -> SituationMood.CRY
            lower.containsAny("haha", "hehe", "hihi", "lol", "lmao", "laugh", "funny", "joke", "chutkula", "mazak", "hasi", "haso", "हँस", "हसी", "हाहा", "मज़ाक", "चुटकुला") -> SituationMood.JOY_LAUGH
            lower.containsAny("beep", "beeping", "ping", "buzz", "बीप") -> SituationMood.BEEPING
            lower.containsAny("gussa", "angry", "naraz", "ghussa", "गुस्सा", "नाराज़") -> SituationMood.ANGRY
            lower.containsAny("wink", "aankh mar", "आँख मार") -> SituationMood.WINK
            lower.containsAny("wow", "omg", "shocked", "surprised", "baap re", "sach me", "अरे वाह") -> SituationMood.SURPRISED
            lower.containsAny("error", "fail", "galat", "nahi hua", "problem", "crash") -> SituationMood.SHOCKED
            lower.containsAny("warning", "careful", "dhyan", "confirm", "risky", "alert") -> SituationMood.CAUTION
            lower.containsAny("overheat", "garam", "temperature") -> SituationMood.TEMPERATURE
            lower.containsAny("storage", "memory full", "space") -> SituationMood.STORAGE
            lower.containsAny("charging", "charger") -> SituationMood.CHARGING
            lower.containsAny("battery") -> SituationMood.BATTERY
            lower.containsAny("youtube", "channel", "views", "subscribers", "video", "thumbnail", "reel") -> SituationMood.YOUTUBE
            lower.containsAny("code", "kotlin", "python", "javascript", "bug", "function", "compile") -> SituationMood.CODE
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
            lower.containsAny("good night", "so ja", "neend", "sleep", "सो जा", "नींद") -> SituationMood.SLEEPY
            lower.containsAny("thank", "shukriya", "dhanyawad", "thanks", "शुक्रिया", "धन्यवाद") -> SituationMood.GRATEFUL
            lower.containsAny("love", "pyar", "sweet", "miss you", "cute", "प्यार") -> SituationMood.LOVE_WARM
            lower.containsAny("mubarak", "badhai", "awesome", "mast", "zabardast", "amazing", "wah", "jeete") -> SituationMood.EXCITED
            lower.containsAny("mind blown", "crazy", "unbelievable", "khatarnak") -> SituationMood.MIND_BLOWN
            lower.containsAny("fire", "lit", "op ", "bawaal", "solid") -> SituationMood.FIRE_HYPE
            lower.containsAny("shabash", "proud", "party", "celebrate") -> SituationMood.PROUD
            lower.containsAny("khush", "happy", "great", "badiya", "बढ़िया", "खुश") -> SituationMood.HAPPY
            lower.containsAny("sorry", "thak", "tired", "tension", "माफ़") -> SituationMood.EMPATHETIC
            lower.containsAny("relax", "shaant", "theek hai ab", "bach gaye") -> SituationMood.RELIEVED
            lower.containsAny("tease", "naughty", "pagal") -> SituationMood.PLAYFUL
            lower.containsAny("secret", "chup", "quiet", "stealth") -> SituationMood.STEALTH
            lower.containsAny("soch", "kya", "kyun", "kaise", "idea", "hmm", "क्यों", "कैसे") -> SituationMood.CURIOUS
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
