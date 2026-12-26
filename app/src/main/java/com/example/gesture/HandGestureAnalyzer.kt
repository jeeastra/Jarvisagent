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
    private val wakeUnlockDurationMs: Long = DEFAULT_WAKE_UNLOCK_DURATION_MS,
    cursorSensitivity: Float = 1.0f,
    cursorSmoothing: Float = 0.55f,
    gestureOverrides: Map<String, GestureOverrideEntry> = emptyMap(),
    customRules: List<CustomGestureRule> = emptyList()
) {
    private data class MotionSample(val timeMs: Long, val x: Float, val y: Float)

    @Volatile
    private var currentWakePreset: GestureWakePreset = wakePreset

    @Volatile
    private var currentWakeRequired: Boolean = wakeWordRequired

    @Volatile
    private var currentCursorSensitivity: Float = cursorSensitivity.coerceIn(0.75f, 1.85f)

    @Volatile
    private var currentCursorSmoothing: Float = cursorSmoothing.coerceIn(0.15f, 0.90f)

    @Volatile
    private var currentOverrides: Map<String, GestureOverrideEntry> = gestureOverrides

    @Volatile
    private var currentCustomRules: List<CustomGestureRule> = customRules

    private var unlockedUntilMs: Long = 0L

    private var openPalmStartMs: Long = -1L
    private var closedFistStartMs: Long = -1L
    private var peaceStartMs: Long = -1L
    private var threeFingersStartMs: Long = -1L
    private var fourFingersStartMs: Long = -1L
    private var thumbsUpStartMs: Long = -1L
    private var shakaStartMs: Long = -1L

    private val customHoldStartMs = mutableMapOf<String, Long>()
    private val customPinchCounts = mutableMapOf<String, Int>()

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

    // Speed-adaptive 1-Euro style cursor smoothing state + pinch-lock stabilization
    private var smoothCursorX: Float = 0.5f
    private var smoothCursorY: Float = 0.5f
    private var hasCursorSample: Boolean = false
    private var lastCursorTimeMs: Long = 0L

    fun updateWakeConfig(preset: GestureWakePreset, required: Boolean) {
        currentWakePreset = preset
        currentWakeRequired = required
        if (!required) {
            unlockedUntilMs = Long.MAX_VALUE
        } else if (unlockedUntilMs == Long.MAX_VALUE) {
            unlockedUntilMs = 0L
        }
    }

    fun updateCursorTuning(sensitivity: Float, smoothing: Float) {
        currentCursorSensitivity = sensitivity.coerceIn(0.75f, 1.85f)
        currentCursorSmoothing = smoothing.coerceIn(0.15f, 0.90f)
    }

    fun updateCustomizations(
        overrides: Map<String, GestureOverrideEntry>,
        customRules: List<CustomGestureRule>
    ) {
        currentOverrides = overrides
        currentCustomRules = customRules
    }

    fun isWakeUnlocked(nowMs: Long): Boolean {
        return !currentWakeRequired || nowMs < unlockedUntilMs
    }

    /**
     * Computes speed-adaptive smoothed air-cursor coordinates [0.015f..0.985f] mapped from
     * the comfortable front-camera reach zone, plus pinch indicator with anti-jump lock.
     */
    fun computePointerNorm(landmarks: List<LandmarkPoint>?, nowMs: Long = 0L): Triple<Float, Float, Boolean>? {
        if (landmarks == null || landmarks.size < 21) {
            hasCursorSample = false
            lastCursorTimeMs = 0L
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
        val pinchApproaching = pinchDist < thresh * 1.45f || middlePinchDist < thresh * 1.45f

        // Always aim using indexTip (never snap to thumb midpoint during pinch so aim stays locked on button)
        val sens = currentCursorSensitivity
        val mappedX = if (sens == 1.0f) {
            indexTip.x
        } else {
            0.5f + (indexTip.x - 0.5f) * sens
        }
        val mappedY = if (sens == 1.0f) {
            indexTip.y
        } else {
            0.5f + (indexTip.y - 0.46f) * sens
        }
        val clampedX = mappedX.coerceIn(0.015f, 0.985f)
        val clampedY = mappedY.coerceIn(0.015f, 0.985f)

        if (!hasCursorSample) {
            smoothCursorX = clampedX
            smoothCursorY = clampedY
            hasCursorSample = true
            lastCursorTimeMs = nowMs
        } else {
            val moveDist = hypot((clampedX - smoothCursorX).toDouble(), (clampedY - smoothCursorY).toDouble()).toFloat()
            val dtSec = if (nowMs > 0L && lastCursorTimeMs > 0L) {
                ((nowMs - lastCursorTimeMs).coerceIn(10L, 250L)) / 1000f
            } else {
                0.045f
            }
            lastCursorTimeMs = nowMs

            // Deadzone removes landmark micro-jitter when holding aim steady on small buttons
            val deadzone = 0.0022f + (currentCursorSmoothing * 0.0018f)
            if (moveDist > deadzone) {
                val alpha = if (pinchApproaching) {
                    // Dampen heavily as thumb approaches index so pinch never pulls cursor off target
                    0.06f
                } else {
                    val velocity = moveDist / dtSec // normalized screen units / sec
                    val minAlpha = (0.34f - currentCursorSmoothing * 0.22f).coerceIn(0.10f, 0.30f)
                    val maxAlpha = (0.86f - currentCursorSmoothing * 0.22f).coerceIn(0.55f, 0.82f)
                    val speedFactor = ((velocity - 0.08f) / 0.85f).coerceIn(0f, 1f)
                    minAlpha + (maxAlpha - minAlpha) * speedFactor
                }
                smoothCursorX += (clampedX - smoothCursorX) * alpha
                smoothCursorY += (clampedY - smoothCursorY) * alpha
            }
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
        val indexOutOfPalm = dist(wrist, indexTip) > dist(wrist, landmarks[5]) * 1.08f
        val allFiveCurled = thumbCurl && indexCurl && middleCurl && ringCurl && pinkyCurl
        val isPinchPose = pinchDist < pinchThreshold && indexOutOfPalm && !allFiveCurled

        val middlePinchDist = dist(thumbTip, middleTip)
        val isMiddlePinchPose = !isPinchPose &&
            middlePinchDist < pinchThreshold &&
            dist(wrist, middleTip) > palmScale * 1.10f &&
            indexExt && ringCurl && pinkyCurl

        val isOpenPalmPose = thumbExt && indexExt && middleExt && ringExt && pinkyExt && !isPinchPose
        val isClosedFistPose = allFiveCurled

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

        // 0. User-added Custom Gesture Rules (checked first so user-defined poses act cleanly)
        evaluateCustomRules(
            landmarks = landmarks,
            thumbExt = thumbExt,
            indexExt = indexExt,
            middleExt = middleExt,
            ringExt = ringExt,
            pinkyExt = pinkyExt,
            thumbCurl = thumbCurl,
            indexCurl = indexCurl,
            middleCurl = middleCurl,
            ringCurl = ringCurl,
            pinkyCurl = pinkyCurl,
            pinchThreshold = pinchThreshold,
            isPinchPose = isPinchPose,
            isThumbsUpPose = isThumbsUpPose,
            nowMs = nowMs
        )?.let { customAction ->
            return fireUnlocked(customAction, nowMs)
        }

        // 1a. Pinch (Thumb + Index) -> Tap at mapped cursor coordinates or Play/Pause media
        if (isPinchPose) {
            clearMultiFingerHoldsExcept("PINCH")
            swipeSamples.clear()
            pinchConfirmCount++
            if (pinchConfirmCount >= 2) {
                val tapX = if (hasCursorSample) smoothCursorX else ((thumbTip.x + indexTip.x) * 0.5f).coerceIn(0.015f, 0.985f)
                val tapY = if (hasCursorSample) smoothCursorY else ((thumbTip.y + indexTip.y) * 0.5f).coerceIn(0.015f, 0.985f)
                val action = resolveSlotAction(GesturePoseSlot.PINCH_INDEX, tapX, tapY) {
                    TouchlessGestureAction.PinchTapOrMedia(tapX, tapY)
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val tapX = if (hasCursorSample) smoothCursorX else indexTip.x.coerceIn(0.015f, 0.985f)
                val tapY = if (hasCursorSample) smoothCursorY else indexTip.y.coerceIn(0.015f, 0.985f)
                val action = resolveSlotAction(GesturePoseSlot.PINCH_MIDDLE, tapX, tapY) {
                    TouchlessGestureAction.PinchHoldLongPress(tapX, tapY)
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val action = resolveSlotAction(GesturePoseSlot.OPEN_PALM) {
                    TouchlessGestureAction.OpenPalmWake
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val action = resolveSlotAction(GesturePoseSlot.CLOSED_FIST) {
                    TouchlessGestureAction.ClosedFistSleepHome
                }
                if (action != null) {
                    if (currentWakeRequired) unlockedUntilMs = 0L
                    return fire(action, nowMs)
                }
                return true to null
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
                val action = resolveSlotAction(GesturePoseSlot.PEACE_TWO) {
                    TouchlessGestureAction.PeaceNotifications
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val action = resolveSlotAction(GesturePoseSlot.THREE_FINGERS) {
                    TouchlessGestureAction.ThreeFingersQuickSettings
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val action = resolveSlotAction(GesturePoseSlot.FOUR_FINGERS) {
                    TouchlessGestureAction.FourFingersScreenshot
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val action = resolveSlotAction(GesturePoseSlot.THUMBS_UP) {
                    TouchlessGestureAction.ThumbsUpVolumeUp
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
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
                val action = resolveSlotAction(GesturePoseSlot.SHAKA) {
                    TouchlessGestureAction.ShakaCallVolumeDown
                }
                return if (action != null) fireUnlocked(action, nowMs) else (true to null)
            }
            return true to null
        } else {
            shakaStartMs = -1L
        }

        // 9. Pointing Index Swipes (Index extended while ring & pinky not extended, within 450ms)
        if (indexExt && !ringExt && !pinkyExt && !isOpenPalmPose && !isClosedFistPose) {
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
                        resolveSlotAction(GesturePoseSlot.SWIPE_LEFT) { TouchlessGestureAction.SwipeLeftBack }
                    } else {
                        resolveSlotAction(GesturePoseSlot.SWIPE_RIGHT) { TouchlessGestureAction.SwipeRightRecents }
                    }
                    swipeSamples.clear()
                    return if (action != null) fireUnlocked(action, nowMs) else (true to null)
                }
                if (absDy >= swipeThresholdNormalized && absDy > absDx * 1.35f) {
                    val action = if (dy < 0f) {
                        resolveSlotAction(GesturePoseSlot.SWIPE_UP) { TouchlessGestureAction.SwipeUpScroll }
                    } else {
                        resolveSlotAction(GesturePoseSlot.SWIPE_DOWN) { TouchlessGestureAction.SwipeDownScroll }
                    }
                    swipeSamples.clear()
                    return if (action != null) fireUnlocked(action, nowMs) else (true to null)
                }
            }
        } else {
            swipeSamples.clear()
        }

        return true to null
    }

    private fun resolveSlotAction(
        slot: GesturePoseSlot,
        cursorX: Float = smoothCursorX,
        cursorY: Float = smoothCursorY,
        defaultFactory: () -> TouchlessGestureAction
    ): TouchlessGestureAction? {
        val override = currentOverrides[slot.key] ?: return defaultFactory()
        val target = GestureTargetAction.fromKey(override.actionKey) ?: return defaultFactory()
        if (target == GestureTargetAction.DISABLED) return null
        if (target == slot.defaultAction && override.payload.isBlank()) return defaultFactory()
        return TouchlessGestureAction.CustomMappedAction(
            label = slot.title,
            targetAction = target,
            payload = override.payload,
            cursorX = cursorX,
            cursorY = cursorY
        )
    }

    private fun evaluateCustomRules(
        landmarks: List<LandmarkPoint>,
        thumbExt: Boolean,
        indexExt: Boolean,
        middleExt: Boolean,
        ringExt: Boolean,
        pinkyExt: Boolean,
        thumbCurl: Boolean,
        indexCurl: Boolean,
        middleCurl: Boolean,
        ringCurl: Boolean,
        pinkyCurl: Boolean,
        pinchThreshold: Float,
        isPinchPose: Boolean,
        isThumbsUpPose: Boolean,
        nowMs: Long
    ): TouchlessGestureAction? {
        val rules = currentCustomRules
        if (rules.isEmpty()) return null
        val thumbTip = landmarks[4]
        val ringTip = landmarks[16]
        val pinkyTip = landmarks[20]

        for (rule in rules) {
            if (!rule.enabled) continue
            val pose = CustomHandPose.fromKey(rule.poseKey) ?: continue
            val target = GestureTargetAction.fromKey(rule.actionKey) ?: continue
            if (target == GestureTargetAction.DISABLED) continue

            val matched = when (pose) {
                CustomHandPose.ROCK_HORNS ->
                    !thumbExt && indexExt && middleCurl && ringCurl && pinkyExt
                CustomHandPose.FINGER_GUN ->
                    thumbExt && indexExt && middleCurl && ringCurl && pinkyCurl && !isPinchPose && !isThumbsUpPose
                CustomHandPose.SPIDERMAN_WEB ->
                    thumbExt && indexExt && middleCurl && ringCurl && pinkyExt && !isPinchPose
                CustomHandPose.RING_PINCH ->
                    !isPinchPose && dist(thumbTip, ringTip) < pinchThreshold && indexExt && middleExt && pinkyExt
                CustomHandPose.PINKY_PINCH ->
                    !isPinchPose && dist(thumbTip, pinkyTip) < pinchThreshold && indexExt && middleExt && ringExt
                CustomHandPose.PINKY_UP ->
                    thumbCurl && indexCurl && middleCurl && ringCurl && pinkyExt
            }

            val isPinchKind = pose == CustomHandPose.RING_PINCH || pose == CustomHandPose.PINKY_PINCH
            if (matched) {
                swipeSamples.clear()
                if (isPinchKind) {
                    val count = (customPinchCounts[rule.id] ?: 0) + 1
                    customPinchCounts[rule.id] = count
                    if (count >= 2) {
                        return TouchlessGestureAction.CustomMappedAction(
                            label = rule.name.ifBlank { pose.title },
                            targetAction = target,
                            payload = rule.payload,
                            cursorX = smoothCursorX,
                            cursorY = smoothCursorY
                        )
                    }
                } else {
                    val start = customHoldStartMs[rule.id] ?: -1L
                    if (start < 0L) {
                        customHoldStartMs[rule.id] = nowMs
                    } else if (nowMs - start >= rule.holdMs.coerceIn(200L, 2500L)) {
                        return TouchlessGestureAction.CustomMappedAction(
                            label = rule.name.ifBlank { pose.title },
                            targetAction = target,
                            payload = rule.payload,
                            cursorX = smoothCursorX,
                            cursorY = smoothCursorY
                        )
                    }
                }
            } else {
                customHoldStartMs[rule.id] = -1L
                customPinchCounts[rule.id] = 0
            }
        }
        return null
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
        customHoldStartMs.keys.forEach { customHoldStartMs[it] = -1L }
        customPinchCounts.keys.forEach { customPinchCounts[it] = 0 }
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
        customHoldStartMs.clear()
        customPinchCounts.clear()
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
        const val DEFAULT_SWIPE_WINDOW_MS = 450L
        const val DEFAULT_SWIPE_THRESHOLD = 0.17f
        const val DEFAULT_PINCH_PALM_RATIO = 0.34f
        const val DEFAULT_PINCH_ABS_THRESHOLD = 0.075f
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
    wakeWordRequired: Boolean = false,
    cursorSensitivity: Float = 1.25f,
    cursorSmoothing: Float = 0.55f,
    gestureOverrides: Map<String, GestureOverrideEntry> = emptyMap(),
    customRules: List<CustomGestureRule> = emptyList(),
    private val onHandPresenceChanged: (Boolean) -> Unit,
    private val onCursorUpdated: (Float, Float, Boolean) -> Unit = { _, _, _ -> },
    private val onGestureTriggered: (TouchlessGestureAction) -> Unit,
    private val onError: (String) -> Unit
) : ImageAnalysis.Analyzer {

    private val stateMachine = HandGestureStateMachine(
        wakePreset = wakePreset,
        wakeWordRequired = wakeWordRequired,
        cursorSensitivity = cursorSensitivity,
        cursorSmoothing = cursorSmoothing,
        gestureOverrides = gestureOverrides,
        customRules = customRules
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

    fun updateTuning(
        cursorSensitivity: Float,
        cursorSmoothing: Float,
        overrides: Map<String, GestureOverrideEntry>,
        customRules: List<CustomGestureRule>
    ) {
        stateMachine.updateCursorTuning(cursorSensitivity, cursorSmoothing)
        stateMachine.updateCustomizations(overrides, customRules)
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
                .setMinHandDetectionConfidence(0.42f)
                .setMinHandPresenceConfidence(0.42f)
                .setMinTrackingConfidence(0.42f)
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
            // ~24 FPS inference for crisp, responsive cursor tracking while keeping low 320x240 frame size
            if (now - lastProcessedFrameMs < MIN_FRAME_INTERVAL_MS) return
            lastProcessedFrameMs = now

            val rawBitmap = imageProxy.toBitmap()
            val uprightBitmap = rotateBitmapIfNeeded(
                source = rawBitmap,
                rotationDegrees = imageProxy.imageInfo.rotationDegrees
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
            // Mirror X mathematically for front camera so moving hand right moves X toward 1.0 without extra bitmap copies
            val mirroredX = if (isFrontCamera) (1f - lm.x()) else lm.x()
            LandmarkPoint(x = mirroredX, y = lm.y(), z = lm.z())
        }
        val nowMs = SystemClock.uptimeMillis()
        val pointer = stateMachine.computePointerNorm(firstHand, nowMs)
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

    private fun rotateBitmapIfNeeded(
        source: Bitmap,
        rotationDegrees: Int
    ): Bitmap {
        if (rotationDegrees == 0) return source
        val matrix = Matrix().apply {
            postRotate(rotationDegrees.toFloat())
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
        private const val MIN_FRAME_INTERVAL_MS = 42L
    }
}
