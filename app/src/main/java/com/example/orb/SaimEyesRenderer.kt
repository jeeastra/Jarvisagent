package com.example.orb

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Unified pure Canvas renderer used identically by both the in-app Home stage
 * and the system-wide Rounded-Corner Square Floating Overlay.
 *
 * Features:
 * - Pure black rounded-corner square chassis with subtle crisp border
 * - Video-1 opening / wake ring-to-dot morph animation (0ms -> 950ms)
 * - Video-2 expressive animated Eyes (blinks, micro-saccades, squash/stretch, 6 poses)
 * - Pure glowing white-shadow monochrome action visuals floating above the eyes
 */
class SaimEyesRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val squareRect = RectF()
    private val tempRect = RectF()
    private val eyeClipPath = Path()
    private val shapePath = Path()

    private var lastWakeSeq: Long = -1L
    private var wakeStartTimeSec: Float = 0f

    // Smooth interpolated eye kinematics for lifelike motion
    private var gazeX = 0f
    private var gazeY = 0f
    private var targetGazeX = 0f
    private var targetGazeY = 0f
    private var nextGazeSwitchSec = 1.2f
    private var lastFrameSec = 0f

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        timeSec: Float,
        snapshot: OrbSnapshot,
        audioLevel: Float,
        pulseSpeed: Float = 1.0f,
        isOverlay: Boolean = false
    ) {
        if (width <= 2f || height <= 2f) return

        val dt = if (lastFrameSec <= 0f) 0.016f else (timeSec - lastFrameSec).coerceIn(0.001f, 0.08f)
        lastFrameSec = timeSec

        if (lastWakeSeq != snapshot.wakeSequenceId) {
            lastWakeSeq = snapshot.wakeSequenceId
            wakeStartTimeSec = timeSec
        }

        val minDim = min(width, height)
        val cx = width / 2f
        val cy = height / 2f

        // Rounded-corner square bounds (consistent in Home stage and Floating Overlay)
        val side = minDim * (if (isOverlay) 0.94f else 0.88f)
        val half = side / 2f
        val cornerR = side * 0.21f
        squareRect.set(cx - half, cy - half, cx + half, cy + half)

        val isSos = snapshot.situation == SituationMood.SOS_SIREN
        val isError = snapshot.runState == JarvisRunState.ERROR

        // Subtle outer drop-shadow halo behind the rounded square
        glowPaint.shader = RadialGradient(
            cx, cy, half * 1.16f,
            intArrayOf(
                if (isSos) Color.argb(65, 255, 70, 70) else Color.argb(40, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            cx - half * 1.05f,
            cy - half * 1.05f,
            cx + half * 1.05f,
            cy + half * 1.05f,
            cornerR * 1.08f,
            cornerR * 1.08f,
            glowPaint
        )
        glowPaint.shader = null

        // Pure black rounded-square chassis
        fillPaint.color = Color.BLACK
        canvas.drawRoundRect(squareRect, cornerR, cornerR, fillPaint)

        // Crisp subtle hairline border
        val borderStroke = (side * 0.012f).coerceIn(1.2f, 3.2f)
        strokePaint.strokeWidth = borderStroke
        strokePaint.color = when {
            isSos -> Color.argb((150 + 95 * abs(sin(timeSec * 6f))).toInt(), 255, 82, 82)
            isError -> Color.argb(175, 255, 92, 92)
            else -> Color.argb(58, 255, 255, 255)
        }
        canvas.drawRoundRect(squareRect, cornerR, cornerR, strokePaint)

        val introElapsed = (timeSec - wakeStartTimeSec).coerceAtLeast(0f)
        val introDuration = 0.95f

        val saveCount = canvas.save()
        // Clip safely to rounded square
        shapePath.reset()
        shapePath.addRoundRect(squareRect, cornerR, cornerR, Path.Direction.CW)
        canvas.clipPath(shapePath)

        if (introElapsed < introDuration) {
            drawVideo1WakeIntro(canvas, cx, cy, side, introElapsed / introDuration)
            // Cross-fade eyes gently in final 22% of intro
            if (introElapsed > introDuration * 0.78f) {
                val reveal = ((introElapsed - introDuration * 0.78f) / (introDuration * 0.22f)).coerceIn(0f, 1f)
                drawEyesAndTopAction(canvas, cx, cy, side, timeSec, dt, snapshot, audioLevel, pulseSpeed, reveal)
            }
        } else {
            drawEyesAndTopAction(canvas, cx, cy, side, timeSec, dt, snapshot, audioLevel, pulseSpeed, 1f)
        }

        canvas.restoreToCount(saveCount)
    }

    /**
     * Video-1 Opening Animation:
     * 0.00 - 0.42: Blue-white glowing open ring (top notch) + pulsing center dot
     * 0.42 - 0.76: 3D tilted ellipse warp collapse toward glowing pinpoint spark
     * 0.76 - 1.00: Pinpoint flash fades cleanly as twin Eyes materialize
     */
    private fun drawVideo1WakeIntro(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        side: Float,
        p: Float
    ) {
        val blueGlow = Color.rgb(92, 134, 255)
        val coreWhite = Color.WHITE

        if (p < 0.78f) {
            val ringPhase = (p / 0.78f).coerceIn(0f, 1f)
            val collapse = if (ringPhase < 0.50f) 0f else ((ringPhase - 0.50f) / 0.50f)
            val easeCollapse = collapse * collapse
            val ringRadius = side * (0.28f * (1f - easeCollapse * 0.88f))
            val squashY = if (ringPhase < 0.50f) 1f else (1f - 0.62f * sin(collapse * PI.toFloat()))
            val ringAlpha = ((1f - easeCollapse * 0.85f) * 255f).toInt().coerceIn(0, 255)
            val rotTilt = if (ringPhase < 0.50f) 0f else -24f * collapse

            canvas.save()
            canvas.rotate(rotTilt, cx, cy)

            // Outer blue luminous halo around ring
            glowPaint.shader = RadialGradient(
                cx, cy, (ringRadius * 1.65f).coerceAtLeast(8f),
                intArrayOf(
                    Color.argb((ringAlpha * 0.36f).toInt(), Color.red(blueGlow), Color.green(blueGlow), Color.blue(blueGlow)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, ringRadius * 1.65f, glowPaint)
            glowPaint.shader = null

            tempRect.set(
                cx - ringRadius,
                cy - ringRadius * squashY,
                cx + ringRadius,
                cy + ringRadius * squashY
            )
            // Soft outer blue ring glow
            strokePaint.strokeWidth = (side * 0.048f * (1f - easeCollapse * 0.5f)).coerceAtLeast(2f)
            strokePaint.color = Color.argb((ringAlpha * 0.45f).toInt(), 110, 152, 255)
            canvas.drawArc(tempRect, -76f, 332f, false, strokePaint)

            // Crisp bright white-blue open ring (gap at top just like Video 1)
            strokePaint.strokeWidth = (side * 0.018f * (1f - easeCollapse * 0.4f)).coerceAtLeast(1.5f)
            strokePaint.color = Color.argb(ringAlpha, 238, 244, 255)
            canvas.drawArc(tempRect, -76f, 332f, false, strokePaint)

            canvas.restore()

            // Central pulsing glowing orb/dot
            val dotRadius = side * (0.048f * (1f - easeCollapse * 0.65f))
            glowPaint.shader = RadialGradient(
                cx, cy, (dotRadius * 2.8f).coerceAtLeast(4f),
                intArrayOf(
                    Color.argb(220, 220, 232, 255),
                    Color.argb(110, 100, 145, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0.2f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, dotRadius * 2.8f, glowPaint)
            glowPaint.shader = null

            fillPaint.color = coreWhite
            canvas.drawCircle(cx, cy, dotRadius.coerceAtLeast(side * 0.014f), fillPaint)
        } else {
            // Pinpoint flash splitting horizontally into the eyes
            val splitP = ((p - 0.78f) / 0.22f).coerceIn(0f, 1f)
            val flashAlpha = ((1f - splitP) * 230f).toInt().coerceIn(0, 255)
            val spreadX = side * 0.095f * splitP
            val dotR = side * (0.016f * (1f - splitP * 0.4f))

            fillPaint.color = Color.argb(flashAlpha, 255, 255, 255)
            canvas.drawCircle(cx - spreadX, cy + side * 0.055f, dotR, fillPaint)
            canvas.drawCircle(cx + spreadX, cy + side * 0.055f, dotR, fillPaint)
        }
    }

    private fun drawEyesAndTopAction(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        side: Float,
        timeSec: Float,
        dt: Float,
        snapshot: OrbSnapshot,
        audioLevel: Float,
        pulseSpeed: Float,
        revealScale: Float
    ) {
        val (eyePose, topVisual) = OrbStateBus.resolveVisualStyle(snapshot)
        val speed = pulseSpeed.coerceIn(0.5f, 2.0f)
        val t = timeSec * speed

        // Update smooth lifelike gaze target
        updateGazeTarget(timeSec, dt, eyePose, topVisual)

        // Blink calculation: natural single blink every ~3.4s, plus occasional quick double-blink
        val blinkCycle = t % 3.6f
        val blinkFactor = when {
            blinkCycle in 2.85f..3.07f -> {
                val bp = (blinkCycle - 2.85f) / 0.22f
                sin(bp * PI.toFloat()).coerceIn(0f, 1f)
            }
            blinkCycle in 3.16f..3.34f && ((timeSec.toInt() / 7) % 2 == 0) -> {
                val bp = (blinkCycle - 3.16f) / 0.18f
                sin(bp * PI.toFloat()).coerceIn(0f, 1f)
            }
            else -> 0f
        }

        // Subtle lifelike floating bob & squash-stretch
        val hasTop = topVisual != TopActionVisual.NONE
        val eyesBaseCy = cy + side * (if (hasTop) 0.085f else 0.02f)
        val floatBobY = sin(t * 2.1f) * side * 0.010f
        val audioBounce = if (snapshot.runState == JarvisRunState.SPEAKING || snapshot.runState == JarvisRunState.LISTENING) {
            audioLevel * side * 0.016f * abs(sin(t * 14f))
        } else 0f

        val headTiltDeg = when (eyePose) {
            EyePose.WIDE_RINGS -> sin(t * 1.4f) * 3.5f
            EyePose.HALF_MOON_BOUNCE -> sin(t * 2.8f) * 4.5f
            EyePose.CURVED_HAPPY -> sin(t * 3.2f) * 3.5f
            EyePose.HOODED_DROOP -> if (snapshot.runState == JarvisRunState.ERROR) sin(t * 18f) * 2.5f else -2.5f + sin(t * 0.9f) * 1.5f
            else -> sin(t * 1.1f) * 2.4f
        }

        // Draw Top White-Shadow Action Animation above eyes
        if (hasTop) {
            val topCx = cx
            val topCy = cy - side * 0.175f + sin(t * 2.4f) * side * 0.008f
            val topScale = side * 0.145f * revealScale
            drawTopWhiteShadowAction(canvas, topVisual, topCx, topCy, topScale, t, audioLevel, revealScale)
        }

        // Draw Twin Half-Sized Rounded-Square Animated Eyes
        val eyeR = side * 0.060f * (0.65f + 0.35f * revealScale)
        val eyeSpacing = side * 0.095f
        val finalCy = eyesBaseCy + floatBobY - audioBounce

        canvas.save()
        canvas.rotate(headTiltDeg, cx, finalCy)

        val alphaInt = (255 * revealScale).toInt().coerceIn(0, 255)
        drawSingleEye(
            canvas = canvas,
            ecx = cx - eyeSpacing,
            ecy = finalCy,
            r = eyeR,
            pose = eyePose,
            blink = blinkFactor,
            gazeX = gazeX,
            gazeY = gazeY,
            audioLevel = audioLevel,
            t = t,
            alpha = alphaInt,
            isLeft = true,
            winkLeft = snapshot.situation == SituationMood.WINK
        )
        drawSingleEye(
            canvas = canvas,
            ecx = cx + eyeSpacing,
            ecy = finalCy,
            r = eyeR,
            pose = eyePose,
            blink = blinkFactor,
            gazeX = gazeX,
            gazeY = gazeY,
            audioLevel = audioLevel,
            t = t,
            alpha = alphaInt,
            isLeft = false,
            winkLeft = snapshot.situation == SituationMood.WINK
        )

        canvas.restore()
    }

    private fun updateGazeTarget(timeSec: Float, dt: Float, pose: EyePose, topVisual: TopActionVisual) {
        when {
            topVisual == TopActionVisual.THINKING_CLOUD -> {
                targetGazeX = 0.28f + 0.12f * sin(timeSec * 1.6f)
                targetGazeY = -0.32f
            }
            topVisual == TopActionVisual.TRAINING_REC || topVisual == TopActionVisual.SEARCH_LENS || topVisual == TopActionVisual.NEWS_BROADCAST -> {
                targetGazeX = 0.42f * sin(timeSec * 2.5f)
                targetGazeY = -0.08f
            }
            pose == EyePose.WIDE_RINGS -> {
                targetGazeX = 0.12f * sin(timeSec * 1.8f)
                targetGazeY = -0.10f * cos(timeSec * 1.3f)
            }
            else -> {
                if (timeSec >= nextGazeSwitchSec) {
                    nextGazeSwitchSec = timeSec + 1.3f + ((timeSec * 7f) % 1.4f)
                    val step = (timeSec * 2.3f).toInt() % 5
                    targetGazeX = when (step) {
                        0 -> 0f
                        1 -> 0.34f
                        2 -> -0.30f
                        3 -> 0.18f
                        else -> -0.14f
                    }
                    targetGazeY = when (step) {
                        1, 2 -> -0.10f
                        3 -> 0.12f
                        else -> 0f
                    }
                }
            }
        }
        val lerp = (dt * 7.5f).coerceIn(0.05f, 0.45f)
        gazeX += (targetGazeX - gazeX) * lerp
        gazeY += (targetGazeY - gazeY) * lerp
    }

    private fun drawSingleEye(
        canvas: Canvas,
        ecx: Float,
        ecy: Float,
        r: Float,
        pose: EyePose,
        blink: Float,
        gazeX: Float,
        gazeY: Float,
        audioLevel: Float,
        t: Float,
        alpha: Int,
        isLeft: Boolean,
        winkLeft: Boolean
    ) {
        val effectiveBlink = if (winkLeft && !isLeft) 0.92f else blink
        val openScaleY = (1f - effectiveBlink * 0.90f).coerceIn(0.08f, 1f)
        val squashX = 1f + effectiveBlink * 0.12f
        val pulseBoost = 1f + audioLevel * 0.08f

        // Subtle pure white ambient shadow behind each eye
        glowPaint.shader = RadialGradient(
            ecx, ecy, r * 1.45f,
            intArrayOf(
                Color.argb((alpha * 0.18f).toInt(), 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.4f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(ecx, ecy, r * 1.45f, glowPaint)
        glowPaint.shader = null

        val rx = r * squashX * pulseBoost
        val ry = r * openScaleY * pulseBoost
        val eyeCornerR = (min(rx, ry) * 0.36f).coerceAtLeast(1.5f)

        when (pose) {
            EyePose.WIDE_RINGS -> {
                // Crisp thick hollow glowing white rounded-square rings
                if (openScaleY < 0.22f) {
                    strokePaint.strokeWidth = (r * 0.26f).coerceAtLeast(1.8f)
                    strokePaint.color = Color.argb(alpha, 255, 255, 255)
                    canvas.drawLine(ecx - rx * 0.88f, ecy, ecx + rx * 0.88f, ecy, strokePaint)
                } else {
                    val ringStroke = (r * 0.26f).coerceAtLeast(1.8f)
                    strokePaint.strokeWidth = ringStroke
                    strokePaint.color = Color.argb(alpha, 255, 255, 255)
                    tempRect.set(ecx - rx * 0.88f, ecy - ry * 0.88f, ecx + rx * 0.88f, ecy + ry * 0.88f)
                    val ringCorner = (min(rx, ry) * 0.34f).coerceAtLeast(1.5f)
                    canvas.drawRoundRect(tempRect, ringCorner, ringCorner, strokePaint)
                }
            }

            EyePose.CURVED_HAPPY -> {
                // Warm cheerful smiling eye arc "◠ ◠" matched to rounded-square eye width
                val arcStroke = (r * 0.30f).coerceAtLeast(2.0f)
                strokePaint.strokeWidth = arcStroke
                strokePaint.color = Color.argb(alpha, 255, 255, 255)
                tempRect.set(ecx - rx * 0.90f, ecy - ry * 0.45f, ecx + rx * 0.90f, ecy + ry * 0.92f)
                canvas.drawArc(tempRect, 196f, 148f, false, strokePaint)
            }

            EyePose.HALF_MOON_BOUNCE -> {
                // Rounded-square eye with expressive shifting side pupil cutout
                drawClippedWhiteEye(canvas, ecx, ecy, rx, ry, eyeCornerR, alpha) {
                    val cutX = ecx + gazeX * rx * 0.55f + rx * 0.48f
                    val cutY = ecy + gazeY * ry * 0.35f
                    val cutR = r * 0.52f
                    fillPaint.color = Color.BLACK
                    tempRect.set(cutX - cutR, cutY - cutR, cutX + cutR, cutY + cutR)
                    canvas.drawRoundRect(tempRect, cutR * 0.38f, cutR * 0.38f, fillPaint)
                }
            }

            EyePose.HALF_LID_FOCUSED -> {
                // Rounded-square eye with calm flat horizontal upper lid + inner gaze notch
                drawClippedWhiteEye(canvas, ecx, ecy, rx, ry, eyeCornerR, alpha) {
                    fillPaint.color = Color.BLACK
                    val lidBottom = ecy - ry * 0.16f + abs(sin(t * 0.8f)) * ry * 0.08f
                    canvas.drawRect(ecx - rx * 1.2f, ecy - ry * 1.2f, ecx + rx * 1.2f, lidBottom, fillPaint)
                    val pSize = r * 0.30f
                    val px = ecx + gazeX * rx * 0.44f
                    val py = ecy + ry * 0.26f
                    tempRect.set(px - pSize, py - pSize, px + pSize, py + pSize)
                    canvas.drawRoundRect(tempRect, pSize * 0.35f, pSize * 0.35f, fillPaint)
                }
            }

            EyePose.HOODED_DROOP -> {
                // Rounded-square hooded / sleepy / empathetic eye
                drawClippedWhiteEye(canvas, ecx, ecy, rx, ry, eyeCornerR, alpha) {
                    fillPaint.color = Color.BLACK
                    val scoopShift = if (isLeft) -rx * 0.08f else rx * 0.08f
                    val scoopR = r * 0.68f
                    tempRect.set(
                        ecx + scoopShift - scoopR,
                        ecy + ry * 0.62f - scoopR,
                        ecx + scoopShift + scoopR,
                        ecy + ry * 0.62f + scoopR
                    )
                    canvas.drawRoundRect(tempRect, scoopR * 0.40f, scoopR * 0.40f, fillPaint)
                    canvas.save()
                    canvas.rotate(if (isLeft) -12f else 12f, ecx, ecy)
                    canvas.drawRect(ecx - rx * 1.2f, ecy - ry * 1.25f, ecx + rx * 1.2f, ecy - ry * 0.30f, fillPaint)
                    canvas.restore()
                }
            }

            EyePose.CRESCENT_GAZE -> {
                // Rounded-square solid white eye with rounded-square dark pupil tracking gaze
                drawClippedWhiteEye(canvas, ecx, ecy, rx, ry, eyeCornerR, alpha) {
                    val pupilR = r * 0.42f
                    val px = ecx + (gazeX * 0.56f + 0.12f) * rx
                    val py = ecy + (gazeY * 0.48f - 0.04f) * ry
                    fillPaint.color = Color.BLACK
                    tempRect.set(px - pupilR, py - pupilR, px + pupilR, py + pupilR)
                    canvas.drawRoundRect(tempRect, pupilR * 0.38f, pupilR * 0.38f, fillPaint)
                }
            }
        }
    }

    private inline fun drawClippedWhiteEye(
        canvas: Canvas,
        ecx: Float,
        ecy: Float,
        rx: Float,
        ry: Float,
        cornerRadius: Float,
        alpha: Int,
        cutoutBlock: () -> Unit
    ) {
        val sc = canvas.save()
        eyeClipPath.reset()
        tempRect.set(ecx - rx, ecy - ry, ecx + rx, ecy + ry)
        eyeClipPath.addRoundRect(tempRect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(eyeClipPath)

        fillPaint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawRoundRect(tempRect, cornerRadius, cornerRadius, fillPaint)
        cutoutBlock()

        canvas.restoreToCount(sc)
    }

    /**
     * Renders ONLY pure glowing white-shadow monochrome shapes above the eyes.
     * Uses two-pass soft white halo + crisp white core so every icon glows softly cleanly.
     */
    private fun drawTopWhiteShadowAction(
        canvas: Canvas,
        visual: TopActionVisual,
        cx: Float,
        cy: Float,
        s: Float,
        t: Float,
        audioLevel: Float,
        reveal: Float
    ) {
        val alphaMul = reveal.coerceIn(0f, 1f)

        // Soft ambient white shadow behind the top symbol
        glowPaint.shader = RadialGradient(
            cx, cy, s * 1.45f,
            intArrayOf(
                Color.argb((68 * alphaMul).toInt(), 255, 255, 255),
                Color.argb((20 * alphaMul).toInt(), 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.15f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, s * 1.45f, glowPaint)
        glowPaint.shader = null

        val sw = (s * 0.13f).coerceAtLeast(1.6f)

        // Helper for white-shadow halo + crisp white stroke/fill
        fun drawWhiteShadowStroke(widthScale: Float = 1f, block: (Paint) -> Unit) {
            strokePaint.strokeWidth = sw * 2.2f * widthScale
            strokePaint.color = Color.argb((52 * alphaMul).toInt(), 255, 255, 255)
            block(strokePaint)
            strokePaint.strokeWidth = sw * widthScale
            strokePaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
            block(strokePaint)
        }

        fun drawWhiteShadowFill(scaleGlow: Float = 1.18f, block: (Paint, Float) -> Unit) {
            fillPaint.color = Color.argb((58 * alphaMul).toInt(), 255, 255, 255)
            block(fillPaint, scaleGlow)
            fillPaint.color = Color.argb((242 * alphaMul).toInt(), 255, 255, 255)
            block(fillPaint, 1f)
        }

        when (visual) {
            TopActionVisual.NONE -> Unit

            TopActionVisual.THINKING_CLOUD -> {
                // Drifting white-shadow thought cloud + 2 rising trailing thought bubbles
                val bob = sin(t * 2.6f) * s * 0.08f
                val cloudCy = cy - s * 0.08f + bob
                drawWhiteShadowFill(1.16f) { p, sc ->
                    canvas.drawCircle(cx - s * 0.34f, cloudCy + s * 0.06f, s * 0.24f * sc, p)
                    canvas.drawCircle(cx - s * 0.05f, cloudCy - s * 0.12f, s * 0.31f * sc, p)
                    canvas.drawCircle(cx + s * 0.30f, cloudCy + s * 0.04f, s * 0.25f * sc, p)
                    tempRect.set(cx - s * 0.38f, cloudCy - s * 0.02f, cx + s * 0.34f, cloudCy + s * 0.30f)
                    canvas.drawRoundRect(tempRect, s * 0.14f, s * 0.14f, p)
                }
                val dot1Pulse = 0.7f + 0.3f * sin(t * 4.2f)
                val dot2Pulse = 0.7f + 0.3f * sin(t * 4.2f + 1.4f)
                fillPaint.color = Color.argb((220 * alphaMul * dot1Pulse).toInt(), 255, 255, 255)
                canvas.drawCircle(cx - s * 0.22f, cloudCy + s * 0.50f, s * 0.095f, fillPaint)
                fillPaint.color = Color.argb((200 * alphaMul * dot2Pulse).toInt(), 255, 255, 255)
                canvas.drawCircle(cx - s * 0.34f, cloudCy + s * 0.68f, s * 0.060f, fillPaint)
            }

            TopActionVisual.LISTENING_EQ -> {
                // 5-bar pure white-shadow mic equalizer reacting to audioLevel
                val bars = 5
                val gap = s * 0.26f
                val startX = cx - gap * 2f
                drawWhiteShadowStroke(0.95f) { p ->
                    for (i in 0 until bars) {
                        val wave = 0.35f + 0.65f * abs(sin(t * 6.5f + i * 0.9f))
                        val barH = s * (0.28f + wave * (0.42f + audioLevel * 0.55f))
                        val x = startX + i * gap
                        canvas.drawLine(x, cy - barH * 0.5f, x, cy + barH * 0.5f, p)
                    }
                }
            }

            TopActionVisual.SPEAKING_WAVES -> {
                // Smooth glowing white sound-wave arcs pulsing with speech
                val pulse = 0.65f + audioLevel * 0.55f + 0.2f * sin(t * 7f)
                drawWhiteShadowStroke(0.90f) { p ->
                    for (i in 1..3) {
                        val rad = s * (0.22f * i * (0.85f + 0.15f * pulse))
                        tempRect.set(cx - rad, cy + s * 0.18f - rad, cx + rad, cy + s * 0.18f + rad)
                        canvas.drawArc(tempRect, 222f, 96f, false, p)
                    }
                }
            }

            TopActionVisual.WAKE_HALO -> {
                // Expanding soft white ripple halo + center spark
                val p = (t * 1.4f) % 1f
                val r = s * (0.22f + p * 0.68f)
                val fade = (1f - p)
                strokePaint.strokeWidth = sw * 1.8f
                strokePaint.color = Color.argb((65 * fade * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, r, strokePaint)
                strokePaint.strokeWidth = sw * 0.85f
                strokePaint.color = Color.argb((235 * fade * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, r, strokePaint)
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, s * 0.12f, fillPaint)
            }

            TopActionVisual.SLEEP_ZZZ -> {
                // Floating white-shadow Z z letters drifting up
                for (i in 0..1) {
                    val phase = (t * 0.55f + i * 0.5f) % 1f
                    val zx = cx + s * (0.18f + i * 0.25f) + sin(t * 2f + i) * s * 0.06f
                    val zy = cy + s * 0.22f - phase * s * 0.65f
                    val zs = s * (0.24f - i * 0.05f)
                    val a = ((1f - abs(phase - 0.5f) * 2f).coerceIn(0f, 1f) * 235f * alphaMul).toInt()
                    strokePaint.strokeWidth = sw * 0.78f
                    strokePaint.color = Color.argb(a, 255, 255, 255)
                    shapePath.reset()
                    shapePath.moveTo(zx - zs, zy - zs)
                    shapePath.lineTo(zx + zs, zy - zs)
                    shapePath.lineTo(zx - zs, zy + zs)
                    shapePath.lineTo(zx + zs, zy + zs)
                    canvas.drawPath(shapePath, strokePaint)
                }
            }

            TopActionVisual.TRAINING_REC -> {
                // Blinking REC dot inside clean white viewfinder ring
                drawWhiteShadowStroke(0.85f) { p ->
                    canvas.drawCircle(cx, cy, s * 0.44f, p)
                }
                val blinkOn = sin(t * 6.5f) > -0.2f
                if (blinkOn) {
                    drawWhiteShadowFill(1.22f) { p, sc ->
                        canvas.drawCircle(cx, cy, s * 0.20f * sc, p)
                    }
                }
            }

            TopActionVisual.SUCCESS_CHECK -> {
                // Crisp glowing white checkmark + tiny side glints
                val pop = 0.92f + 0.08f * sin(t * 4f)
                val k = s * 0.44f * pop
                drawWhiteShadowStroke(1.1f) { p ->
                    shapePath.reset()
                    shapePath.moveTo(cx - k * 0.85f, cy + k * 0.05f)
                    shapePath.lineTo(cx - k * 0.18f, cy + k * 0.68f)
                    shapePath.lineTo(cx + k * 0.95f, cy - k * 0.58f)
                    canvas.drawPath(shapePath, p)
                }
            }

            TopActionVisual.PHONE_TAP_SWIPE -> {
                // Expanding tap ripple + center touch dot
                val p = (t * 1.5f) % 1f
                drawWhiteShadowStroke(0.8f) { paint ->
                    paint.alpha = ((1f - p) * 220f * alphaMul).toInt()
                    canvas.drawCircle(cx, cy, s * (0.20f + p * 0.45f), paint)
                }
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, s * 0.14f, fillPaint)
            }

            TopActionVisual.OPEN_APP_CARD -> {
                // Expanding rounded-square app window frame
                val p = 0.78f + 0.22f * abs(sin(t * 3.2f))
                val r = s * 0.44f * p
                drawWhiteShadowStroke(0.95f) { paint ->
                    tempRect.set(cx - r, cy - r * 0.85f, cx + r, cy + r * 0.85f)
                    canvas.drawRoundRect(tempRect, s * 0.14f, s * 0.14f, paint)
                }
                fillPaint.color = Color.argb((220 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawLine(cx - r * 0.5f, cy - r * 0.35f, cx + r * 0.5f, cy - r * 0.35f, strokePaint)
            }

            TopActionVisual.CALL_HANDSET -> {
                // Rocking white-shadow handset + subtle ring arcs
                val rock = sin(t * 9f) * 10f
                canvas.save()
                canvas.rotate(rock, cx, cy)
                drawWhiteShadowStroke(1.05f) { paint ->
                    tempRect.set(cx - s * 0.42f, cy - s * 0.18f, cx + s * 0.42f, cy + s * 0.58f)
                    canvas.drawArc(tempRect, 210f, 120f, false, paint)
                }
                canvas.restore()
                val ringP = (t * 1.8f) % 1f
                strokePaint.strokeWidth = sw * 0.7f
                strokePaint.color = Color.argb(((1f - ringP) * 200f * alphaMul).toInt(), 255, 255, 255)
                val rr = s * (0.40f + ringP * 0.25f)
                tempRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                canvas.drawArc(tempRect, 230f, 80f, false, strokePaint)
            }

            TopActionVisual.CHAT_BUBBLE_DOTS -> {
                // Rounded white-shadow chat bubble + 3 sequential typing dots
                drawWhiteShadowStroke(0.9f) { paint ->
                    tempRect.set(cx - s * 0.56f, cy - s * 0.34f, cx + s * 0.56f, cy + s * 0.26f)
                    canvas.drawRoundRect(tempRect, s * 0.24f, s * 0.24f, paint)
                }
                for (i in -1..1) {
                    val bounce = abs(sin(t * 5.2f - i * 0.9f)) * s * 0.08f
                    fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                    canvas.drawCircle(cx + i * s * 0.24f, cy - s * 0.04f - bounce, s * 0.075f, fillPaint)
                }
            }

            TopActionVisual.ALARM_CLOCK -> {
                // White-shadow clock circle with sweeping hands
                val r = s * 0.44f
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx, cy, r, paint)
                    canvas.drawLine(cx, cy, cx, cy - r * 0.55f, paint)
                    val angle = t * 4.5f
                    canvas.drawLine(cx, cy, cx + cos(angle) * r * 0.45f, cy + sin(angle) * r * 0.45f, paint)
                }
            }

            TopActionVisual.CALENDAR_TICK -> {
                // Floating white-shadow checklist / calendar card with tick
                drawWhiteShadowStroke(0.9f) { paint ->
                    tempRect.set(cx - s * 0.44f, cy - s * 0.36f, cx + s * 0.44f, cy + s * 0.38f)
                    canvas.drawRoundRect(tempRect, s * 0.12f, s * 0.12f, paint)
                    canvas.drawLine(cx - s * 0.20f, cy - s * 0.44f, cx - s * 0.20f, cy - s * 0.28f, paint)
                    canvas.drawLine(cx + s * 0.20f, cy - s * 0.44f, cx + s * 0.20f, cy - s * 0.28f, paint)
                    shapePath.reset()
                    shapePath.moveTo(cx - s * 0.20f, cy + s * 0.04f)
                    shapePath.lineTo(cx - s * 0.03f, cy + s * 0.20f)
                    shapePath.lineTo(cx + s * 0.24f, cy - s * 0.10f)
                    canvas.drawPath(shapePath, paint)
                }
            }

            TopActionVisual.WEATHER_SUN_CLOUD -> {
                // White-shadow sun peeking cleanly above soft cloud silhouette
                val sunX = cx + s * 0.22f
                val sunY = cy - s * 0.18f
                fillPaint.color = Color.argb((220 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(sunX, sunY, s * 0.18f, fillPaint)
                drawWhiteShadowFill(1.14f) { p, sc ->
                    canvas.drawCircle(cx - s * 0.22f, cy + s * 0.06f, s * 0.20f * sc, p)
                    canvas.drawCircle(cx + s * 0.02f, cy - s * 0.04f, s * 0.24f * sc, p)
                    canvas.drawCircle(cx + s * 0.24f, cy + s * 0.08f, s * 0.18f * sc, p)
                    tempRect.set(cx - s * 0.28f, cy + s * 0.04f, cx + s * 0.28f, cy + s * 0.26f)
                    canvas.drawRoundRect(tempRect, s * 0.11f, s * 0.11f, p)
                }
            }

            TopActionVisual.NEWS_BROADCAST -> {
                // White-shadow broadcast dot + 2 symmetric signal arcs
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy + s * 0.06f, s * 0.11f, fillPaint)
                drawWhiteShadowStroke(0.85f) { paint ->
                    for (i in 1..2) {
                        val r = s * (0.24f + i * 0.18f)
                        tempRect.set(cx - r, cy + s * 0.06f - r, cx + r, cy + s * 0.06f + r)
                        canvas.drawArc(tempRect, -40f, 80f, false, paint)
                        canvas.drawArc(tempRect, 140f, 80f, false, paint)
                    }
                }
            }

            TopActionVisual.MUSIC_NOTES -> {
                // Floating white-shadow double musical note bobbing smoothly
                val bob1 = sin(t * 4.0f) * s * 0.08f
                val bob2 = cos(t * 4.0f) * s * 0.08f
                drawWhiteShadowFill(1.16f) { p, sc ->
                    canvas.drawCircle(cx - s * 0.24f, cy + s * 0.20f + bob1, s * 0.13f * sc, p)
                    canvas.drawCircle(cx + s * 0.20f, cy + s * 0.14f + bob2, s * 0.13f * sc, p)
                }
                drawWhiteShadowStroke(0.9f) { paint ->
                    canvas.drawLine(cx - s * 0.13f, cy + s * 0.18f + bob1, cx - s * 0.13f, cy - s * 0.30f + bob1, paint)
                    canvas.drawLine(cx + s * 0.31f, cy + s * 0.12f + bob2, cx + s * 0.31f, cy - s * 0.36f + bob2, paint)
                    canvas.drawLine(cx - s * 0.13f, cy - s * 0.30f + bob1, cx + s * 0.31f, cy - s * 0.36f + bob2, paint)
                }
            }

            TopActionVisual.SEARCH_LENS -> {
                // Orbiting white-shadow magnifying glass
                val ox = cos(t * 2.5f) * s * 0.10f
                val oy = sin(t * 2.5f) * s * 0.08f
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx - s * 0.06f + ox, cy - s * 0.06f + oy, s * 0.28f, paint)
                    canvas.drawLine(cx + s * 0.14f + ox, cy + s * 0.14f + oy, cx + s * 0.40f + ox, cy + s * 0.40f + oy, paint)
                }
            }

            TopActionVisual.CAMERA_SHUTTER -> {
                // White-shadow viewfinder brackets + shutter center pulse
                val d = s * 0.42f
                val leg = s * 0.18f
                drawWhiteShadowStroke(0.9f) { paint ->
                    // Top-left
                    canvas.drawLine(cx - d, cy - d, cx - d + leg, cy - d, paint)
                    canvas.drawLine(cx - d, cy - d, cx - d, cy - d + leg, paint)
                    // Top-right
                    canvas.drawLine(cx + d, cy - d, cx + d - leg, cy - d, paint)
                    canvas.drawLine(cx + d, cy - d, cx + d, cy - d + leg, paint)
                    // Bottom-left
                    canvas.drawLine(cx - d, cy + d, cx - d + leg, cy + d, paint)
                    canvas.drawLine(cx - d, cy + d, cx - d, cy + d - leg, paint)
                    // Bottom-right
                    canvas.drawLine(cx + d, cy + d, cx + d - leg, cy + d, paint)
                    canvas.drawLine(cx + d, cy + d, cx + d, cy + d - leg, paint)
                }
                val flash = 0.55f + 0.45f * sin(t * 5f)
                fillPaint.color = Color.argb((235 * flash * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, s * 0.16f, fillPaint)
            }

            TopActionVisual.VIDEO_PLAY_FILM -> {
                // Glowing white rounded play badge + triangle
                drawWhiteShadowStroke(0.85f) { paint ->
                    tempRect.set(cx - s * 0.52f, cy - s * 0.34f, cx + s * 0.52f, cy + s * 0.34f)
                    canvas.drawRoundRect(tempRect, s * 0.18f, s * 0.18f, paint)
                }
                val pulse = 0.92f + 0.08f * sin(t * 5f)
                drawWhiteShadowFill(1.16f) { p, sc ->
                    val r = s * 0.21f * pulse * sc
                    shapePath.reset()
                    shapePath.moveTo(cx - r * 0.6f, cy - r * 0.85f)
                    shapePath.lineTo(cx + r * 0.95f, cy)
                    shapePath.lineTo(cx - r * 0.6f, cy + r * 0.85f)
                    shapePath.close()
                    canvas.drawPath(shapePath, p)
                }
            }

            TopActionVisual.CODE_TERMINAL -> {
                // Crisp white "< / >" chevrons with blinking slash
                drawWhiteShadowStroke(0.92f) { paint ->
                    shapePath.reset()
                    shapePath.moveTo(cx - s * 0.24f, cy - s * 0.24f)
                    shapePath.lineTo(cx - s * 0.48f, cy)
                    shapePath.lineTo(cx - s * 0.24f, cy + s * 0.24f)
                    shapePath.moveTo(cx + s * 0.24f, cy - s * 0.24f)
                    shapePath.lineTo(cx + s * 0.48f, cy)
                    shapePath.lineTo(cx + s * 0.24f, cy + s * 0.24f)
                    canvas.drawPath(shapePath, paint)
                    if (sin(t * 6f) > -0.3f) {
                        canvas.drawLine(cx + s * 0.08f, cy - s * 0.28f, cx - s * 0.08f, cy + s * 0.28f, paint)
                    }
                }
            }

            TopActionVisual.GEAR_BUILD -> {
                // Rotating white-shadow cogwheel
                canvas.save()
                canvas.rotate(t * 55f, cx, cy)
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx, cy, s * 0.24f, paint)
                    for (i in 0 until 6) {
                        val a = (i / 6f) * (2f * PI.toFloat())
                        canvas.drawLine(
                            cx + cos(a) * s * 0.28f,
                            cy + sin(a) * s * 0.28f,
                            cx + cos(a) * s * 0.44f,
                            cy + sin(a) * s * 0.44f,
                            paint
                        )
                    }
                }
                canvas.restore()
            }

            TopActionVisual.BATTERY_BOLT -> {
                // White-shadow lightning bolt pulsing cleanly
                val p = 0.88f + 0.12f * sin(t * 6f)
                drawWhiteShadowFill(1.16f) { paint, sc ->
                    val k = s * 0.46f * p * sc
                    shapePath.reset()
                    shapePath.moveTo(cx + k * 0.14f, cy - k)
                    shapePath.lineTo(cx - k * 0.46f, cy + k * 0.08f)
                    shapePath.lineTo(cx + k * 0.04f, cy + k * 0.08f)
                    shapePath.lineTo(cx - k * 0.16f, cy + k)
                    shapePath.lineTo(cx + k * 0.46f, cy - k * 0.08f)
                    shapePath.lineTo(cx - k * 0.04f, cy - k * 0.08f)
                    shapePath.close()
                    canvas.drawPath(shapePath, paint)
                }
            }

            TopActionVisual.THERMOMETER -> {
                // Pulsing white-shadow thermometer stem + bulb
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawLine(cx, cy - s * 0.36f, cx, cy + s * 0.18f, paint)
                }
                drawWhiteShadowFill(1.18f) { paint, sc ->
                    canvas.drawCircle(cx, cy + s * 0.24f, s * 0.18f * sc, paint)
                }
            }

            TopActionVisual.FINANCE_COIN -> {
                // Shimmering white-shadow coin ring + center vertical bar
                val sx = 0.72f + 0.28f * abs(cos(t * 2.4f))
                drawWhiteShadowStroke(0.95f) { paint ->
                    tempRect.set(cx - s * 0.38f * sx, cy - s * 0.38f, cx + s * 0.38f * sx, cy + s * 0.38f)
                    canvas.drawOval(tempRect, paint)
                    canvas.drawLine(cx, cy - s * 0.20f, cx, cy + s * 0.20f, paint)
                }
            }

            TopActionVisual.DESIGN_SPARKLE -> {
                // Twinkling 4-point white-shadow star sparkle
                val pulse = 0.82f + 0.24f * sin(t * 4.5f)
                val rOuter = s * 0.48f * pulse
                val rInner = rOuter * 0.26f
                drawWhiteShadowFill(1.16f) { paint, sc ->
                    val ro = rOuter * sc
                    val ri = rInner * sc
                    shapePath.reset()
                    shapePath.moveTo(cx, cy - ro)
                    shapePath.lineTo(cx + ri, cy - ri)
                    shapePath.lineTo(cx + ro, cy)
                    shapePath.lineTo(cx + ri, cy + ri)
                    shapePath.lineTo(cx, cy + ro)
                    shapePath.lineTo(cx - ri, cy + ri)
                    shapePath.lineTo(cx - ro, cy)
                    shapePath.lineTo(cx - ri, cy - ri)
                    shapePath.close()
                    canvas.drawPath(shapePath, paint)
                }
            }

            TopActionVisual.SOS_BEACON -> {
                // Urgent pulsing white-shadow warning triangle
                val pulse = 0.88f + 0.16f * abs(sin(t * 8f))
                val r = s * 0.48f * pulse
                drawWhiteShadowStroke(1.0f) { paint ->
                    shapePath.reset()
                    shapePath.moveTo(cx, cy - r * 0.82f)
                    shapePath.lineTo(cx + r * 0.88f, cy + r * 0.65f)
                    shapePath.lineTo(cx - r * 0.88f, cy + r * 0.65f)
                    shapePath.close()
                    canvas.drawPath(shapePath, paint)
                    canvas.drawLine(cx, cy - r * 0.28f, cx, cy + r * 0.18f, paint)
                }
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy + r * 0.40f, s * 0.065f, fillPaint)
            }

            TopActionVisual.CAUTION_HALO -> {
                // Bobbing white-shadow "?" / halo curve
                val bob = sin(t * 3.5f) * s * 0.06f
                drawWhiteShadowStroke(1.0f) { paint ->
                    tempRect.set(cx - s * 0.24f, cy - s * 0.42f + bob, cx + s * 0.24f, cy + s * 0.02f + bob)
                    canvas.drawArc(tempRect, 190f, 235f, false, paint)
                    canvas.drawLine(cx, cy + s * 0.04f + bob, cx, cy + s * 0.20f + bob, paint)
                }
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy + s * 0.38f + bob, s * 0.075f, fillPaint)
            }

            TopActionVisual.ERROR_ALERT -> {
                // Shaking white-shadow alert circle with "!"
                val shake = sin(t * 22f) * s * 0.05f
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx + shake, cy, s * 0.44f, paint)
                    canvas.drawLine(cx + shake, cy - s * 0.22f, cx + shake, cy + s * 0.08f, paint)
                }
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx + shake, cy + s * 0.25f, s * 0.07f, fillPaint)
            }
        }
    }
}
