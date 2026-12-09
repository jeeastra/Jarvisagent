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
 * Simple normalized 3D landmark coordinates in [0f..1f] image space.
 */
data class LandmarkPoint(
    val x: Float,
    val y: Float,
    val z: Float = 0f
)

/**
 * Pure, framework-independent gesture classification & debounce state machine over
 * MediaPipe's 21 hand landmarks.
 */
class HandGestureStateMachine(
    private val holdDurationMs: Long = DEFAULT_HOLD_DURATION_MS,
    private val swipeWindowMs: Long = DEFAULT_SWIPE_WINDOW_MS,
    private val swipeThresholdNormalized: Float = DEFAULT_SWIPE_THRESHOLD,
    private val pinchRatioThreshold: Float = DEFAULT_PINCH_PALM_RATIO,
    private val pinchAbsThreshold: Float = DEFAULT_PINCH_ABS_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    private data class MotionSample(val timeMs: Long, val x: Float, val y: Float)

    private var openPalmStartMs: Long = -1L
    private var closedFistStartMs: Long = -1L
    private var pinchConfirmCount: Int = 0
    private var cooldownUntilMs: Long = 0L
    private var lastReportedHandPresent: Boolean? = null
    private val swipeSamples = ArrayDeque<MotionSample>()

    fun processLandmarks(
        landmarks: List<LandmarkPoint>?,
        nowMs: Long
    ): Pair<Boolean, TouchlessGestureAction?> {
        if (landmarks == null || landmarks.size < 21) {
            resetTransientHolds()
            val changed = lastReportedHandPresent != false
            lastReportedHandPresent = false
            return (false to null).also {
                if (changed) Unit
            }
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
        val pinchDist = dist(thumbTip, indexTip)
        val isPinchPose = pinchDist < minOf(pinchAbsThreshold, palmScale * pinchRatioThreshold) &&
            !(middleCurl && ringCurl && pinkyCurl)

        val isOpenPalmPose = thumbExt && indexExt && middleExt && ringExt && pinkyExt && !isPinchPose
        val isClosedFistPose = thumbCurl && indexCurl && middleCurl && ringCurl && pinkyCurl

        // 1. Pinch -> Screen Tap at mapped cursor coordinates or Play/Pause media
        if (isPinchPose) {
            openPalmStartMs = -1L
            closedFistStartMs = -1L
            swipeSamples.clear()
            pinchConfirmCount++
            if (pinchConfirmCount >= 2) {
                val cursorX = ((thumbTip.x + indexTip.x) * 0.5f).coerceIn(0.03f, 0.97f)
                val cursorY = ((thumbTip.y + indexTip.y) * 0.5f).coerceIn(0.03f, 0.97f)
                return fire(TouchlessGestureAction.PinchTapOrMedia(cursorX, cursorY), nowMs)
            }
            return true to null
        } else {
            pinchConfirmCount = 0
        }

        // 2. Open Palm held for 0.8s -> Wake up assistant
        if (isOpenPalmPose) {
            closedFistStartMs = -1L
            if (openPalmStartMs < 0L) openPalmStartMs = nowMs
            if (nowMs - openPalmStartMs >= holdDurationMs) {
                return fire(TouchlessGestureAction.OpenPalmWake, nowMs)
            }
        } else {
            openPalmStartMs = -1L
        }

        // 3. Closed Fist held for 0.8s -> Stop speech / Mute mic / Home
        if (isClosedFistPose) {
            openPalmStartMs = -1L
            swipeSamples.clear()
            if (closedFistStartMs < 0L) closedFistStartMs = nowMs
            if (nowMs - closedFistStartMs >= holdDurationMs) {
                return fire(TouchlessGestureAction.ClosedFistSleepHome, nowMs)
            }
            return true to null
        } else {
            closedFistStartMs = -1L
        }

        // 4. Swipe tracking (Index finger tip delta within 400ms while index is extended)
        if (indexExt) {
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
                    return fire(action, nowMs)
                }
                if (absDy >= swipeThresholdNormalized && absDy > absDx * 1.35f) {
                    val action = if (dy < 0f) {
                        TouchlessGestureAction.SwipeUpScroll
                    } else {
                        TouchlessGestureAction.SwipeDownScroll
                    }
                    return fire(action, nowMs)
                }
            }
        } else {
            swipeSamples.clear()
        }

        return true to null
    }

    private fun fire(action: TouchlessGestureAction, nowMs: Long): Pair<Boolean, TouchlessGestureAction> {
        cooldownUntilMs = nowMs + cooldownMs
        resetTransientHolds()
        return true to action
    }

    private fun resetTransientHolds() {
        openPalmStartMs = -1L
        closedFistStartMs = -1L
        pinchConfirmCount = 0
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
        const val DEFAULT_SWIPE_WINDOW_MS = 400L
        const val DEFAULT_SWIPE_THRESHOLD = 0.22f
        const val DEFAULT_PINCH_PALM_RATIO = 0.30f
        const val DEFAULT_PINCH_ABS_THRESHOLD = 0.065f
        const val DEFAULT_COOLDOWN_MS = 1200L
    }
}

/**
 * CameraX ImageAnalysis.Analyzer running MediaPipe HandLandmarker locally in LIVE_STREAM mode.
 */
class HandGestureAnalyzer(
    context: Context,
    private val isFrontCamera: Boolean = true,
    private val onHandPresenceChanged: (Boolean) -> Unit,
    private val onGestureTriggered: (TouchlessGestureAction) -> Unit,
    private val onError: (String) -> Unit
) : ImageAnalysis.Analyzer {

    private val stateMachine = HandGestureStateMachine()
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
        val (present, triggeredAction) = stateMachine.processLandmarks(
            landmarks = firstHand,
            nowMs = SystemClock.uptimeMillis()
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
