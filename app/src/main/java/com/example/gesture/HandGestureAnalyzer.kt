package com.example.gesture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Selectable silent Gesture Wake Word presets so the user can unlock touchless phone
 * controls without speaking a single word.
 */
enum class GestureWakePreset(
    val key: String,
    val label: String,
    val shortGuide: String
) {
    OPEN_PALM(
        key = "OPEN_PALM",
        label = "Open Palm (0.8s)",
        shortGuide = "Show all 5 fingers open for 0.8s to wake & unlock gestures"
    ),
    PEACE_SIGN(
        key = "PEACE_SIGN",
        label = "Peace Sign (0.65s)",
        shortGuide = "Hold Index + Middle fingers in a V for 0.65s to unlock"
    ),
    THUMBS_UP(
        key = "THUMBS_UP",
        label = "Thumbs Up (0.6s)",
        shortGuide = "Hold Thumb Up with other fingers curled for 0.6s to unlock"
    ),
    HAND_WAVE(
        key = "HAND_WAVE",
        label = "Hand Wave",
        shortGuide = "Wave open fingers left-right 3 times quickly to unlock"
    );

    companion object {
        fun fromKey(key: String?): GestureWakePreset {
            return entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OPEN_PALM
        }
    }
}

/**
 * Simple normalized 3D landmark coordinates in [0f..1f] image space.
 */
data class LandmarkPoint(
    val x: Float,
    val y: Float,
    val z: Float = 0f
)

/**
 * Pure, framework-independent gesture classification, wake-word gate, live cursor smoothing,
 * and debounce state machine over MediaPipe's 21 hand landmarks.
 */
class HandGestureStateMachine(
    private val holdDurationMs: Long = DEFAULT_HOLD_DURATION_MS,
    private val swipeWindowMs: Long = DEFAULT_SWIPE_WINDOW_MS,
    private val swipeThresholdNormalized: Float = DEFAULT_SWIPE_THRESHOLD,
    private val pinchRatioThreshold: Float = DEFAULT_PINCH_PALM_RATIO,
    private val pinchAbsThreshold: Float = DEFAULT_PINCH_ABS_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    wakePreset: GestureWakePreset = GestureWakePreset.OPEN_PALM,
    wakeWordRequired: Boolean = false,
    private val wakeUnlockDurationMs: Long = DEFAULT_WAKE_UNLOCK_DURATION_MS
) {
    private data class MotionSample(val timeMs: Long, val x: Float, val y: Float)

    @Volatile
    private var currentWakePreset: GestureWakePreset = wakePreset

    @Volatile
    private var currentWakeRequired: Boolean = wakeWordRequired

    private var unlockedUntilMs: Long = 0L

    private var openPalmStartMs: Long = -1L
    private var closedFistStartMs: Long = -1L
    private var peaceStartMs: Long = -1L
    private var threeFingersStartMs: Long = -1L
    private var fourFingersStartMs: Long = -1L
    private var thumbsUpStartMs: Long = -1L
    private var shakaStartMs: Long = -1L

    private var pinchConfirmCount: Int = 0
    private var middlePinchConfirmCount: Int = 0
    private var cooldownUntilMs: Long = 0L
    private var lastReportedHandPresent: Boolean? = null

    private val swipeSamples = ArrayDeque<MotionSample>()

    // Wave wake detector state (alternating horizontal peaks within WAVE_WINDOW_MS)
    private var waveLastAnchorX: Float? = null
    private var waveLastDir: Int = 0
    private var waveSwingCount: Int = 0
    private var waveWindowStartMs: Long = -1L

    // EMA cursor smoothing state
    private var smoothCursorX: Float = 0.5f
    private var smoothCursorY: Float = 0.5f
    private var hasCursorSample: Boolean = false

    fun updateWakeConfig(preset: GestureWakePreset, required: Boolean) {
        currentWakePreset = preset
        currentWakeRequired = required
        if (!required) {
            unlockedUntilMs = Long.MAX_VALUE
        } else if (unlockedUntilMs == Long.MAX_VALUE) {
            unlockedUntilMs = 0L
        }
    }

    fun isWakeUnlocked(nowMs: Long): Boolean {
        return !currentWakeRequired || nowMs < unlockedUntilMs
    }

    /**
     * Computes EMA-smoothed air-cursor coordinates [0.03f..0.97f] plus active pinch indicator.
     */
    fun computePointerNorm(landmarks: List<LandmarkPoint>?): Triple<Float, Float, Boolean>? {
        if (landmarks == null || landmarks.size < 21) {
            hasCursorSample = false
            return null
        }
        val wrist = landmarks[0]
        val middleMcp = landmarks[9]
        val palmScale = dist(wrist, middleMcp).coerceAtLeast(0.05f)
        val thumbTip = landmarks[4]
        val indexTip = landmarks[8]
        val middleTip = landmarks[12]

        val pinchDist = dist(thumbTip, indexTip)
        val middlePinchDist = dist(thumbTip, middleTip)
        val thresh = minOf(pinchAbsThreshold, palmScale * pinchRatioThreshold)
        val pinching = pinchDist < thresh || middlePinchDist < thresh

        val rawX = if (pinchDist < thresh) (thumbTip.x + indexTip.x) * 0.5f else indexTip.x
        val rawY = if (pinchDist < thresh) (thumbTip.y + indexTip.y) * 0.5f else indexTip.y
        val clampedX = rawX.coerceIn(0.03f, 0.97f)
        val clampedY = rawY.coerceIn(0.03f, 0.97f)

        if (!hasCursorSample) {
            smoothCursorX = clampedX
            smoothCursorY = clampedY
            hasCursorSample = true
        } else {
            val alpha = 0.42f
            smoothCursorX = smoothCursorX * (1f - alpha) + clampedX * alpha
            smoothCursorY = smoothCursorY * (1f - alpha) + clampedY * alpha
        }
        return Triple(smoothCursorX, smoothCursorY, pinching)
    }

    fun processLandmarks(
        landmarks: List<LandmarkPoint>?,
        nowMs: Long
    ): Pair<Boolean, TouchlessGestureAction?> {
        if (landmarks == null || landmarks.size < 21) {
            resetTransientHolds()
            resetWaveTracker()
            lastReportedHandPresent = false
            return false to null
        }

        lastReportedHandPresent = true

        // Enforce 1.2s cooldown timer after any triggered action to prevent accidental double triggers
        if (nowMs < cooldownUntilMs) {
            resetTransientHolds()
            return true to null
        }

        val wrist = landmarks[0]
        val middleMcp = landmarks[9]
        val palmScale = dist(wrist, middleMcp).coerceAtLeast(0.05f)

        val thumbExt = isThumbExtended(landmarks, palmScale)
        val indexExt = isFingerExtended(landmarks, mcpIdx = 5, pipIdx = 6, tipIdx = 8)
        val middleExt = isFingerExtended(landmarks, mcpIdx = 9, pipIdx = 10, tipIdx = 12)
        val ringExt = isFingerExtended(landmarks, mcpIdx = 13, pipIdx = 14, tipIdx = 16)
        val pinkyExt = isFingerExtended(landmarks, mcpIdx = 17, pipIdx = 18, tipIdx = 20)

        val thumbCurl = isThumbCurled(landmarks, palmScale)
        val indexCurl = isFingerCurled(landmarks, pipIdx = 6, tipIdx = 8)
        val middleCurl = isFingerCurled(landmarks, pipIdx = 10, tipIdx = 12)
        val ringCurl = isFingerCurled(landmarks, pipIdx = 14, tipIdx = 16)
        val pinkyCurl = isFingerCurled(landmarks, pipIdx = 18, tipIdx = 20)

        val thumbTip = landmarks[4]
        val indexTip = landmarks[8]
        val middleTip = landmarks[12]
        val pinchThreshold = minOf(pinchAbsThreshold, palmScale * pinchRatioThreshold)

        val pinchDist = dist(thumbTip, indexTip)
        val isPinchPose = pinchDist < pinchThreshold && !(middleCurl && ringCurl && pinkyCurl)

        val middlePinchDist = dist(thumbTip, middleTip)
        val isMiddlePinchPose = !isPinchPose &&
            middlePinchDist < pinchThreshold &&
            dist(wrist, middleTip) > palmScale * 1.10f &&
            indexExt && ringCurl && pinkyCurl

        val isOpenPalmPose = thumbExt && indexExt && middleExt && ringExt && pinkyExt && !isPinchPose
        val isClosedFistPose = thumbCurl && indexCurl && middleCurl && ringCurl && pinkyCurl

        val isPeacePose = !thumbExt && indexExt && middleExt && ringCurl && pinkyCurl && !isPinchPose
        val isThreeFingersPose = !thumbExt && indexExt && middleExt && ringExt && pinkyCurl
        val isFourFingersPose = !thumbExt && indexExt && middleExt && ringExt && pinkyExt
        val isThumbsUpPose = thumbExt &&
            (thumbTip.y < landmarks[2].y - palmScale * 0.12f) &&
            indexCurl && middleCurl && ringCurl && pinkyCurl
        val isShakaPose = thumbExt && indexCurl && middleCurl && ringCurl && pinkyExt

        val wakeUnlocked = isWakeUnlocked(nowMs)

        // When locked behind a Gesture Wake Word, only check the configured wake pose (plus Closed Fist stop/home safety)
        if (!wakeUnlocked) {
            if (isClosedFistPose) {
                if (closedFistStartMs < 0L) closedFistStartMs = nowMs
                if (nowMs - closedFistStartMs >= holdDurationMs) {
                    unlockedUntilMs = 0L
                    return fire(TouchlessGestureAction.ClosedFistSleepHome, nowMs)
                }
            } else {
                closedFistStartMs = -1L
            }

            when (currentWakePreset) {
                GestureWakePreset.OPEN_PALM -> {
                    if (isOpenPalmPose) {
                        if (openPalmStartMs < 0L) openPalmStartMs = nowMs
                        if (nowMs - openPalmStartMs >= holdDurationMs) {
                            unlockedUntilMs = nowMs + wakeUnlockDurationMs
                            return fire(TouchlessGestureAction.OpenPalmWake, nowMs)
                        }
                    } else {
                        openPalmStartMs = -1L
                    }
                }

                GestureWakePreset.PEACE_SIGN -> {
                    if (isPeacePose) {
                        if (peaceStartMs < 0L) peaceStartMs = nowMs
                        if (nowMs - peaceStartMs >= SILENT_HOLD_MS) {
                            unlockedUntilMs = nowMs + wakeUnlockDurationMs
                            return fire(TouchlessGestureAction.GestureWakeWordTriggered(GestureWakePreset.PEACE_SIGN), nowMs)
                        }
                    } else {
                        peaceStartMs = -1L
                    }
                }

                GestureWakePreset.THUMBS_UP -> {
                    if (isThumbsUpPose) {
                        if (thumbsUpStartMs < 0L) thumbsUpStartMs = nowMs
                        if (nowMs - thumbsUpStartMs >= SHORT_HOLD_MS) {
                            unlockedUntilMs = nowMs + wakeUnlockDurationMs
                            return fire(TouchlessGestureAction.GestureWakeWordTriggered(GestureWakePreset.THUMBS_UP), nowMs)
                        }
                    } else {
                        thumbsUpStartMs = -1L
                    }
                }

                GestureWakePreset.HAND_WAVE -> {
                    if (indexExt && middleExt) {
                        if (detectHandWave(indexTip.x, nowMs)) {
                            unlockedUntilMs = nowMs + wakeUnlockDurationMs
                            resetWaveTracker()
                            return fire(TouchlessGestureAction.GestureWakeWordTriggered(GestureWakePreset.HAND_WAVE), nowMs)
                        }
                    } else {
                        resetWaveTracker()
                    }
                }
            }
            return true to null
        }

        // === Unlocked full silent phone control suite ===

        // 1a. Pinch (Thumb + Index) -> Tap at mapped cursor coordinates or Play/Pause media
        if (isPinchPose) {
            clearMultiFingerHoldsExcept("PINCH")
            swipeSamples.clear()
            pinchConfirmCount++
            if (pinchConfirmCount >= 2) {
                val cursorX = ((thumbTip.x + indexTip.x) * 0.5f).coerceIn(0.03f, 0.97f)
                val cursorY = ((thumbTip.y + indexTip.y) * 0.5f).coerceIn(0.03f, 0.97f)
                return fireUnlocked(TouchlessGestureAction.PinchTapOrMedia(cursorX, cursorY), nowMs)
            }
            return true to null
        } else {
            pinchConfirmCount = 0
        }

        // 1b. Middle Pinch (Thumb + Middle while aiming with Index) -> Long Press at Index cursor
        if (isMiddlePinchPose) {
            clearMultiFingerHoldsExcept("MIDDLE_PINCH")
            swipeSamples.clear()
            middlePinchConfirmCount++
            if (middlePinchConfirmCount >= 2) {
                val cursorX = indexTip.x.coerceIn(0.03f, 0.97f)
                val cursorY = indexTip.y.coerceIn(0.03f, 0.97f)
                return fireUnlocked(TouchlessGestureAction.PinchHoldLongPress(cursorX, cursorY), nowMs)
            }
            return true to null
        } else {
            middlePinchConfirmCount = 0
        }

        // 2. Open Palm held for 0.8s -> Wake assistant / unlock extend
        if (isOpenPalmPose) {
            clearMultiFingerHoldsExcept("PALM")
            swipeSamples.clear()
            if (openPalmStartMs < 0L) openPalmStartMs = nowMs
            if (nowMs - openPalmStartMs >= holdDurationMs) {
                return fireUnlocked(TouchlessGestureAction.OpenPalmWake, nowMs)
            }
            return true to null
        } else {
            openPalmStartMs = -1L
        }

        // 3. Closed Fist held for 0.8s -> Stop speech / Mute / Home & re-lock wake guard
        if (isClosedFistPose) {
            clearMultiFingerHoldsExcept("FIST")
            swipeSamples.clear()
            if (closedFistStartMs < 0L) closedFistStartMs = nowMs
            if (nowMs - closedFistStartMs >= holdDurationMs) {
                if (currentWakeRequired) unlockedUntilMs = 0L
                return fire(TouchlessGestureAction.ClosedFistSleepHome, nowMs)
            }
            return true to null
        } else {
            closedFistStartMs = -1L
        }

        // 4. Peace Sign (2 fingers) -> Notifications shade
        if (isPeacePose) {
            clearMultiFingerHoldsExcept("PEACE")
            swipeSamples.clear()
            if (peaceStartMs < 0L) peaceStartMs = nowMs
            if (nowMs - peaceStartMs >= SILENT_HOLD_MS) {
                return fireUnlocked(TouchlessGestureAction.PeaceNotifications, nowMs)
            }
            return true to null
        } else {
            peaceStartMs = -1L
        }

        // 5. Three Fingers -> Quick Settings
        if (isThreeFingersPose) {
            clearMultiFingerHoldsExcept("THREE")
            swipeSamples.clear()
            if (threeFingersStartMs < 0L) threeFingersStartMs = nowMs
            if (nowMs - threeFingersStartMs >= SILENT_HOLD_MS) {
                return fireUnlocked(TouchlessGestureAction.ThreeFingersQuickSettings, nowMs)
            }
            return true to null
        } else {
            threeFingersStartMs = -1L
        }

        // 6. Four Fingers -> System Screenshot
        if (isFourFingersPose) {
            clearMultiFingerHoldsExcept("FOUR")
            swipeSamples.clear()
            if (fourFingersStartMs < 0L) fourFingersStartMs = nowMs
            if (nowMs - fourFingersStartMs >= FOUR_FINGER_HOLD_MS) {
                return fireUnlocked(TouchlessGestureAction.FourFingersScreenshot, nowMs)
            }
            return true to null
        } else {
            fourFingersStartMs = -1L
        }

        // 7. Thumbs Up -> Volume Up
        if (isThumbsUpPose) {
            clearMultiFingerHoldsExcept("THUMBS_UP")
            swipeSamples.clear()
            if (thumbsUpStartMs < 0L) thumbsUpStartMs = nowMs
            if (nowMs - thumbsUpStartMs >= SHORT_HOLD_MS) {
                return fireUnlocked(TouchlessGestureAction.ThumbsUpVolumeUp, nowMs)
            }
            return true to null
        } else {
            thumbsUpStartMs = -1L
        }

        // 8. Shaka (Thumb + Pinky) -> Volume Down
        if (isShakaPose) {
            clearMultiFingerHoldsExcept("SHAKA")
            swipeSamples.clear()
            if (shakaStartMs < 0L) shakaStartMs = nowMs
            if (nowMs - shakaStartMs >= SHORT_HOLD_MS) {
                return fireUnlocked(TouchlessGestureAction.ShakaCallVolumeDown, nowMs)
            }
            return true to null
        } else {
            shakaStartMs = -1L
        }

        // 9. Pointing Index Swipes (Index extended, other fingers curled, within 400ms)
        if (indexExt && middleCurl && ringCurl && pinkyCurl) {
            swipeSamples.addLast(MotionSample(nowMs, indexTip.x, indexTip.y))
            while (swipeSamples.isNotEmpty() && nowMs - swipeSamples.first().timeMs > swipeWindowMs) {
                swipeSamples.removeFirst()
            }
            if (swipeSamples.size >= 2) {
                val oldest = swipeSamples.first()
                val dx = indexTip.x - oldest.x
                val dy = indexTip.y - oldest.y
                val absDx = abs(dx)
                val absDy = abs(dy)

                if (absDx >= swipeThresholdNormalized && absDx > absDy * 1.35f) {
                    val action = if (dx < 0f) {
                        TouchlessGestureAction.SwipeLeftBack
                    } else {
                        TouchlessGestureAction.SwipeRightRecents
                    }
                    return fireUnlocked(action, nowMs)
                }
                if (absDy >= swipeThresholdNormalized && absDy > absDx * 1.35f) {
                    val action = if (dy < 0f) {
                        TouchlessGestureAction.SwipeUpScroll
                    } else {
                        TouchlessGestureAction.SwipeDownScroll
                    }
                    return fireUnlocked(action, nowMs)
                }
            }
        } else {
            swipeSamples.clear()
        }

        return true to null
    }

    private fun detectHandWave(x: Float, nowMs: Long): Boolean {
        if (waveWindowStartMs < 0L || nowMs - waveWindowStartMs > WAVE_WINDOW_MS) {
            waveWindowStartMs = nowMs
            waveLastAnchorX = x
            waveLastDir = 0
            waveSwingCount = 0
            return false
        }
        val anchor = waveLastAnchorX ?: run {
            waveLastAnchorX = x
            return false
        }
        val delta = x - anchor
        if (abs(delta) >= WAVE_MIN_SWING_X) {
            val dir = if (delta > 0f) 1 else -1
            if (waveLastDir == 0 || dir != waveLastDir) {
                waveSwingCount++
                waveLastDir = dir
            }
            waveLastAnchorX = x
        } else if ((waveLastDir > 0 && x > anchor) || (waveLastDir < 0 && x < anchor)) {
            waveLastAnchorX = x
        }
        return waveSwingCount >= WAVE_REQUIRED_SWINGS
    }

    private fun resetWaveTracker() {
        waveLastAnchorX = null
        waveLastDir = 0
        waveSwingCount = 0
        waveWindowStartMs = -1L
    }

    private fun fireUnlocked(action: TouchlessGestureAction, nowMs: Long): Pair<Boolean, TouchlessGestureAction> {
        if (currentWakeRequired) {
            unlockedUntilMs = nowMs + wakeUnlockDurationMs
        }
        return fire(action, nowMs)
    }

    private fun fire(action: TouchlessGestureAction, nowMs: Long): Pair<Boolean, TouchlessGestureAction> {
        cooldownUntilMs = nowMs + cooldownMs
        resetTransientHolds()
        return true to action
    }

    private fun clearMultiFingerHoldsExcept(active: String) {
        if (active != "PALM") openPalmStartMs = -1L
        if (active != "FIST") closedFistStartMs = -1L
        if (active != "PEACE") peaceStartMs = -1L
        if (active != "THREE") threeFingersStartMs = -1L
        if (active != "FOUR") fourFingersStartMs = -1L
        if (active != "THUMBS_UP") thumbsUpStartMs = -1L
        if (active != "SHAKA") shakaStartMs = -1L
        if (active != "PINCH") pinchConfirmCount = 0
        if (active != "MIDDLE_PINCH") middlePinchConfirmCount = 0
    }

    private fun resetTransientHolds() {
        openPalmStartMs = -1L
        closedFistStartMs = -1L
        peaceStartMs = -1L
        threeFingersStartMs = -1L
        fourFingersStartMs = -1L
        thumbsUpStartMs = -1L
        shakaStartMs = -1L
        pinchConfirmCount = 0
        middlePinchConfirmCount = 0
        swipeSamples.clear()
    }

    private fun isFingerExtended(
        lm: List<LandmarkPoint>,
        mcpIdx: Int,
        pipIdx: Int,
        tipIdx: Int
    ): Boolean {
        val wrist = lm[0]
        val tipDist = dist(wrist, lm[tipIdx])
        val pipDist = dist(wrist, lm[pipIdx])
        val mcpDist = dist(wrist, lm[mcpIdx])
        return tipDist > pipDist * 1.12f && tipDist > mcpDist * 1.30f
    }

    private fun isFingerCurled(
        lm: List<LandmarkPoint>,
        pipIdx: Int,
        tipIdx: Int
    ): Boolean {
        val wrist = lm[0]
        return dist(wrist, lm[tipIdx]) <= dist(wrist, lm[pipIdx]) * 1.06f
    }

    private fun isThumbExtended(lm: List<LandmarkPoint>, palmScale: Float): Boolean {
        val thumbTip = lm[4]
        val thumbMcp = lm[2]
        val pinkyMcp = lm[17]
        val indexMcp = lm[5]
        return dist(thumbTip, pinkyMcp) > dist(thumbMcp, pinkyMcp) * 1.18f &&
            dist(thumbTip, indexMcp) > palmScale * 0.42f
    }

    private fun isThumbCurled(lm: List<LandmarkPoint>, palmScale: Float): Boolean {
        val thumbTip = lm[4]
        val thumbMcp = lm[2]
        val pinkyMcp = lm[17]
        val indexMcp = lm[5]
        return dist(thumbTip, pinkyMcp) <= dist(thumbMcp, pinkyMcp) * 1.12f ||
            dist(thumbTip, indexMcp) <= palmScale * 0.42f
    }

    private fun dist(a: LandmarkPoint, b: LandmarkPoint): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    companion object {
        const val DEFAULT_HOLD_DURATION_MS = 800L
        const val SILENT_HOLD_MS = 650L
        const val SHORT_HOLD_MS = 600L
        const val FOUR_FINGER_HOLD_MS = 700L
        const val WAVE_WINDOW_MS = 950L
        const val WAVE_MIN_SWING_X = 0.08f
        const val WAVE_REQUIRED_SWINGS = 3
        const val DEFAULT_SWIPE_WINDOW_MS = 400L
        const val DEFAULT_SWIPE_THRESHOLD = 0.22f
        const val DEFAULT_PINCH_PALM_RATIO = 0.30f
        const val DEFAULT_PINCH_ABS_THRESHOLD = 0.065f
        const val DEFAULT_COOLDOWN_MS = 1200L
        const val DEFAULT_WAKE_UNLOCK_DURATION_MS = 45_000L
    }
}

/**
 * CameraX ImageAnalysis.Analyzer running MediaPipe HandLandmarker locally in LIVE_STREAM mode.
 */
class HandGestureAnalyzer(
    context: Context,
    private val isFrontCamera: Boolean = true,
    wakePreset: GestureWakePreset = GestureWakePreset.OPEN_PALM,
    wakeWordRequired: Boolean = true,
    private val onHandPresenceChanged: (Boolean) -> Unit,
    private val onCursorUpdated: (Float, Float, Boolean) -> Unit = { _, _, _ -> },
    private val onGestureTriggered: (TouchlessGestureAction) -> Unit,
    private val onError: (String) -> Unit
) : ImageAnalysis.Analyzer {

    private val stateMachine = HandGestureStateMachine(
        wakePreset = wakePreset,
        wakeWordRequired = wakeWordRequired
    )
    private val isClosed = AtomicBoolean(false)
    private var handLandmarker: HandLandmarker? = null

    @Volatile
    private var lastProcessedFrameMs = 0L

    @Volatile
    private var lastTimestampSentMs = 0L

    @Volatile
    private var lastHandPresent = false

    init {
        initLandmarker(context.applicationContext)
    }

    fun updateWakeSettings(presetKey: String, required: Boolean) {
        stateMachine.updateWakeConfig(GestureWakePreset.fromKey(presetKey), required)
    }

    fun isWakeUnlockedNow(): Boolean = stateMachine.isWakeUnlocked(SystemClock.uptimeMillis())

    private fun initLandmarker(appContext: Context) {
        try {
            val baseOptions = BaseOptions.builder()
                .setDelegate(Delegate.CPU)
                .setModelAssetPath(MODEL_ASSET_PATH)
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.55f)
                .setMinHandPresenceConfidence(0.55f)
                .setMinTrackingConfidence(0.55f)
                .setResultListener { result, _ -> handleMediaPipeResult(result) }
                .setErrorListener { error ->
                    Log.w(TAG, "MediaPipe HandLandmarker error: ${error.message}")
                    onError(error.message ?: "MediaPipe detection error")
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(appContext, options)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize HandLandmarker: ${t.message}", t)
            onError("Hand tracking init failed: ${t.localizedMessage ?: "missing model asset"}")
        }
    }

    override fun analyze(imageProxy: ImageProxy) {
        try {
            if (isClosed.get()) return
            val landmarker = handLandmarker ?: return

            val now = SystemClock.uptimeMillis()
            // Throttle frame inference (~12-14 FPS) to minimize battery & CPU load
            if (now - lastProcessedFrameMs < MIN_FRAME_INTERVAL_MS) return
            lastProcessedFrameMs = now

            val rawBitmap = imageProxy.toBitmap()
            val uprightBitmap = orientBitmapForFrontAnalysis(
                source = rawBitmap,
                rotationDegrees = imageProxy.imageInfo.rotationDegrees,
                mirrorHorizontal = isFrontCamera
            )
            if (uprightBitmap !== rawBitmap && !rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }

            val timestampMs = if (now <= lastTimestampSentMs) lastTimestampSentMs + 1L else now
            lastTimestampSentMs = timestampMs

            val mpImage = BitmapImageBuilder(uprightBitmap).build()
            landmarker.detectAsync(mpImage, timestampMs)
        } catch (t: Throwable) {
            Log.w(TAG, "Frame analysis exception: ${t.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun handleMediaPipeResult(result: HandLandmarkerResult) {
        if (isClosed.get()) return
        val firstHand = result.landmarks().firstOrNull()?.map { lm ->
            LandmarkPoint(x = lm.x(), y = lm.y(), z = lm.z())
        }
        val nowMs = SystemClock.uptimeMillis()
        val pointer = stateMachine.computePointerNorm(firstHand)
        if (pointer != null) {
            onCursorUpdated(pointer.first, pointer.second, pointer.third)
        }
        val (present, triggeredAction) = stateMachine.processLandmarks(
            landmarks = firstHand,
            nowMs = nowMs
        )
        if (present != lastHandPresent) {
            lastHandPresent = present
            onHandPresenceChanged(present)
        }
        if (triggeredAction != null) {
            onGestureTriggered(triggeredAction)
        }
    }

    private fun orientBitmapForFrontAnalysis(
        source: Bitmap,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean
    ): Bitmap {
        if (rotationDegrees == 0 && !mirrorHorizontal) return source
        val matrix = Matrix().apply {
            if (rotationDegrees != 0) {
                postRotate(rotationDegrees.toFloat())
            }
            if (mirrorHorizontal) {
                // Mirror horizontally so moving your physical hand right moves X toward 1.0
                postScale(-1f, 1f)
            }
        }
        return try {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, false)
        } catch (_: Throwable) {
            source
        }
    }

    fun close() {
        if (isClosed.compareAndSet(false, true)) {
            runCatching { handLandmarker?.close() }
            handLandmarker = null
            if (lastHandPresent) {
                lastHandPresent = false
                onHandPresenceChanged(false)
            }
        }
    }

    companion object {
        private const val TAG = "HandGestureAnalyzer"
        const val MODEL_ASSET_PATH = "hand_landmarker.task"
        private const val MIN_FRAME_INTERVAL_MS = 72L
    }
}
