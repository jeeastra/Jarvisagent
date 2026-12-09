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
 * - Size-cached RadialGradient shaders (rebuilt only on resize, zero per-frame allocations,
 *   no shared setLocalMatrix mutation across DisplayList draws).
 * - Exact full Video-1 opening/wake choreography with silky pinpoint-to-eyes handoff.
 * - Smooth morphing & crossfade transitions across all EyePose expressions and TopActionVisuals.
 */
class SaimEyesRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // Size-cached shaders centered at (0f, 0f) — never mutated per draw call
    private var cachedSide = -1f
    private var squareWhiteShader: RadialGradient? = null
    private var squareWhiteRadius = 10f
    private var squareRedShader: RadialGradient? = null
    private var mascotGlowShader: RadialGradient? = null
    private var mascotGlowRadius = 10f
    private var eyeWhiteGlowShader: RadialGradient? = null
    private var eyeWhiteGlowRadius = 10f
    private var topWhiteGlowShader: RadialGradient? = null
    private var topWhiteGlowRadius = 10f

    private val squareRect = RectF()
    private val tempRect = RectF()
    private val eyeClipPath = Path()
    private val shapePath = Path()

    private var lastWakeSeq: Long = -1L
    private var wakeStartTimeSec: Float = 0f

    // Smooth interpolated eye kinematics & transition states
    private var gazeX = 0f
    private var gazeY = 0f
    private var targetGazeX = 0f
    private var targetGazeY = 0f
    private var nextGazeSwitchSec = 1.2f
    private var lastFrameSec = 0f

    private var smoothAudio = 0f
    private var smoothHeadTilt = 0f
    private var topPresenceSmooth = 0f
    private var smoothLeftEyeScale = 1f
    private var smoothRightEyeScale = 1f
    private var smoothRightEyeShiftY = 0f

    private var currentEyePose: EyePose? = null
    private var prevEyePose: EyePose? = null
    private var eyeTransProgress = 1f

    private var currentTopVisual: TopActionVisual? = null
    private var prevTopVisual: TopActionVisual? = null
    private var topTransProgress = 1f

    private var smoothHandPresence = 0f
    private var lastHandGesture: HandGesture = HandGesture.NONE
    private var lastHandNumber: Int = 0

    private fun ensureShadersForSize(side: Float) {
        if (abs(cachedSide - side) <= 1.5f && squareWhiteShader != null) return
        cachedSide = side

        squareWhiteRadius = (side * 0.59f).coerceAtLeast(16f)
        squareWhiteShader = RadialGradient(
            0f, 0f, squareWhiteRadius,
            intArrayOf(Color.argb(36, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        squareRedShader = RadialGradient(
            0f, 0f, squareWhiteRadius,
            intArrayOf(Color.argb(70, 255, 76, 76), Color.TRANSPARENT),
            floatArrayOf(0.65f, 1f),
            Shader.TileMode.CLAMP
        )

        mascotGlowRadius = (side * 0.36f).coerceAtLeast(16f)
        mascotGlowShader = RadialGradient(
            0f, 0f, mascotGlowRadius,
            intArrayOf(
                Color.argb(48, 255, 255, 255),
                Color.argb(16, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.25f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )

        eyeWhiteGlowRadius = (side * 0.095f).coerceAtLeast(10f)
        eyeWhiteGlowShader = RadialGradient(
            0f, 0f, eyeWhiteGlowRadius,
            intArrayOf(Color.argb(44, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0.35f, 1f),
            Shader.TileMode.CLAMP
        )

        topWhiteGlowRadius = (side * 0.21f).coerceAtLeast(12f)
        topWhiteGlowShader = RadialGradient(
            0f, 0f, topWhiteGlowRadius,
            intArrayOf(
                Color.argb(56, 255, 255, 255),
                Color.argb(18, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.16f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun drawCachedGlow(
        canvas: Canvas,
        shader: RadialGradient?,
        baseRadius: Float,
        gx: Float,
        gy: Float,
        scale: Float = 1f,
        alphaFactor: Float = 1f
    ) {
        if (shader == null || scale <= 0.02f) return
        val a = (255f * alphaFactor).toInt().coerceIn(0, 255)
        if (a <= 2) return
        canvas.save()
        canvas.translate(gx, gy)
        if (abs(scale - 1f) > 0.01f) {
            canvas.scale(scale, scale)
        }
        glowPaint.shader = shader
        glowPaint.alpha = a
        canvas.drawCircle(0f, 0f, baseRadius, glowPaint)
        glowPaint.shader = null
        glowPaint.alpha = 255
        canvas.restore()
    }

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

        val dt = if (lastFrameSec <= 0f) 0.016f else (timeSec - lastFrameSec).coerceIn(0.001f, 0.06f)
        lastFrameSec = timeSec

        val targetAudio = audioLevel.coerceIn(0f, 1f)
        smoothAudio += (targetAudio - smoothAudio) * (dt * 16f).coerceIn(0.1f, 1f)

        if (lastWakeSeq != snapshot.wakeSequenceId) {
            lastWakeSeq = snapshot.wakeSequenceId
            wakeStartTimeSec = timeSec
        }

        val minDim = min(width, height)
        val cx = width / 2f
        val cy = height / 2f

        val side = minDim * (if (isOverlay) 0.94f else 0.88f)
        val half = side / 2f
        val cornerR = side * 0.21f
        squareRect.set(cx - half, cy - half, cx + half, cy + half)
        ensureShadersForSize(side)

        val isSos = snapshot.situation == SituationMood.SOS_SIREN
        val isError = snapshot.runState == JarvisRunState.ERROR

        // Subtle outer drop-shadow halo behind the rounded square
        drawCachedGlow(
            canvas = canvas,
            shader = if (isSos) squareRedShader else squareWhiteShader,
            baseRadius = squareWhiteRadius,
            gx = cx,
            gy = cy,
            scale = 1f,
            alphaFactor = 1f
        )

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

        val nowMs = System.currentTimeMillis()
        val actionActive = snapshot.actionExpiresAtMs == 0L || nowMs <= snapshot.actionExpiresAtMs
        val effectiveHandGesture = if (actionActive) snapshot.handGesture else HandGesture.NONE
        val effectiveHandNumber = if (actionActive) snapshot.handNumber else 0
        val effectiveMotion = if (actionActive) snapshot.creatureMotion else CreatureMotion.NONE

        if (effectiveHandGesture != HandGesture.NONE) {
            lastHandGesture = effectiveHandGesture
            lastHandNumber = effectiveHandNumber
        }
        val targetHandPresence = if (effectiveHandGesture != HandGesture.NONE) 1f else 0f
        smoothHandPresence += (targetHandPresence - smoothHandPresence) * (dt * 11f).coerceIn(0.08f, 1f)

        val introElapsed = (timeSec - wakeStartTimeSec).coerceAtLeast(0f)
        val introDuration = 0.68f

        val saveCount = canvas.save()
        shapePath.reset()
        shapePath.addRoundRect(squareRect, cornerR, cornerR, Path.Direction.CW)
        canvas.clipPath(shapePath)

        drawOriginalEyesAndHandsStage(
            canvas = canvas,
            cx = cx,
            cy = cy,
            side = side,
            timeSec = timeSec,
            dt = dt,
            snapshot = snapshot,
            audioLevel = smoothAudio,
            pulseSpeed = pulseSpeed,
            introProgress = if (introElapsed < introDuration) (introElapsed / introDuration).coerceIn(0f, 1f) else 1f,
            motion = effectiveMotion,
            handGesture = if (effectiveHandGesture != HandGesture.NONE) effectiveHandGesture else lastHandGesture,
            handNumber = if (effectiveHandGesture != HandGesture.NONE) effectiveHandNumber else lastHandNumber,
            handPresence = smoothHandPresence
        )

        // Subtle green hand-detected dot on top-right corner when Touchless Hand Gesture mode is active
        if (snapshot.gestureModeActive) {
            val dotX = cx + half - cornerR * 0.68f
            val dotY = cy - half + cornerR * 0.68f
            val baseR = (side * 0.036f).coerceIn(3f, 8f)
            if (snapshot.handDetected) {
                val pulse = 0.85f + 0.20f * abs(sin(timeSec * 5.2f))
                fillPaint.color = Color.argb(95, 34, 229, 132)
                canvas.drawCircle(dotX, dotY, baseR * 1.95f * pulse, fillPaint)
                fillPaint.color = Color.rgb(34, 229, 132)
                canvas.drawCircle(dotX, dotY, baseR * pulse, fillPaint)
            } else {
                strokePaint.strokeWidth = (side * 0.012f).coerceIn(1.2f, 2.5f)
                strokePaint.color = Color.argb(120, 120, 210, 255)
                canvas.drawCircle(dotX, dotY, baseR * 0.9f, strokePaint)
            }
        }

        canvas.restoreToCount(saveCount)
    }

    /**
     * Original pure-black rounded-square SAIM eyes stage with smooth wake reveal,
     * interactive voice motions (bounce, dance, spin, wiggle), and EMO-style robotic hands
     * shown strictly on specific gestures / finger-number requests.
     */
    private fun drawOriginalEyesAndHandsStage(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        side: Float,
        timeSec: Float,
        dt: Float,
        snapshot: OrbSnapshot,
        audioLevel: Float,
        pulseSpeed: Float,
        introProgress: Float,
        motion: CreatureMotion,
        handGesture: HandGesture,
        handNumber: Int,
        handPresence: Float
    ) {
        val speed = pulseSpeed.coerceIn(0.5f, 2.0f)
        val t = timeSec * speed

        var posX = cx
        var posY = cy
        var stretchX = 1f
        var stretchY = 1f
        var tiltDeg = 0f

        when (motion) {
            CreatureMotion.BOUNCE -> {
                val hopPhase = (t * 2.2f) % 1f
                val arc = sin(hopPhase * PI.toFloat()).coerceIn(0f, 1f)
                val squash = (1f - arc) * (1f - arc) * (1f - arc)
                posY = cy - arc * side * 0.11f + squash * side * 0.025f
                stretchY = (1f + 0.14f * arc - 0.12f * squash).coerceIn(0.85f, 1.16f)
                stretchX = (1f / kotlin.math.sqrt(stretchY)).coerceIn(0.88f, 1.14f)
                tiltDeg = sin(t * 7.2f) * 5.5f
            }
            CreatureMotion.DANCE -> {
                val beat = abs(sin(t * 5.5f))
                posX = cx + sin(t * 3.6f) * side * 0.055f
                posY = cy - beat * side * 0.065f
                stretchY = 0.94f + 0.10f * beat
                stretchX = 1.05f - 0.08f * beat
                tiltDeg = sin(t * 3.6f) * 10f
            }
            CreatureMotion.SPIN -> {
                val spinP = easeInOutCubic((t * 0.85f) % 1f)
                tiltDeg = spinP * 360f
                posY = cy - sin(spinP * PI.toFloat()) * side * 0.05f
            }
            CreatureMotion.WIGGLE -> {
                tiltDeg = sin(t * 12f) * 9f
                posX = cx + sin(t * 12f) * side * 0.022f
            }
            CreatureMotion.NONE -> Unit
        }

        // Smooth wake bloom: pinpoint glow expands cleanly into the expressive glowing white eyes
        val eyesReveal = if (introProgress < 1f) {
            val haloAlpha = (1f - easeOutCubic(introProgress)).coerceIn(0f, 1f)
            if (haloAlpha > 0.02f) {
                drawCachedGlow(
                    canvas = canvas,
                    shader = mascotGlowShader,
                    baseRadius = mascotGlowRadius,
                    gx = posX,
                    gy = posY,
                    scale = 0.35f + 0.85f * easeOutCubic(introProgress),
                    alphaFactor = haloAlpha
                )
            }
            easeOutBack(introProgress).coerceIn(0.18f, 1.04f)
        } else 1f

        canvas.save()
        canvas.translate(posX, posY)
        if (abs(tiltDeg) > 0.1f) canvas.rotate(tiltDeg)
        if (abs(stretchX - 1f) > 0.005f || abs(stretchY - 1f) > 0.005f) {
            canvas.scale(stretchX, stretchY)
        }

        // Keep original eyes prominent while leaving clean side room for conditional EMO hands
        val eyesSide = side * (1f - 0.10f * handPresence)
        drawEyesAndTopAction(
            canvas = canvas,
            cx = 0f,
            cy = 0f,
            side = eyesSide,
            timeSec = timeSec,
            dt = dt,
            snapshot = snapshot,
            audioLevel = audioLevel,
            pulseSpeed = pulseSpeed,
            revealScale = eyesReveal
        )

        if (handPresence > 0.02f && handGesture != HandGesture.NONE) {
            val handAlpha = (255f * handPresence).toInt().coerceIn(0, 255)
            drawEmoRoboticHands(
                canvas = canvas,
                hw = side * 0.25f,
                hh = side * 0.23f,
                t = t,
                alpha = handAlpha,
                gesture = handGesture,
                number = handNumber,
                presence = handPresence
            )
        }

        canvas.restore()
    }

    /**
     * EMO-inspired cute white robotic arms & articulated finger hands, rendered ONLY during
     * specific gestures (number counting 1..10, wave, thumbs up, clap, heart, stop, celebrate).
     */
    private fun drawEmoRoboticHands(
        canvas: Canvas,
        hw: Float,
        hh: Float,
        t: Float,
        alpha: Int,
        gesture: HandGesture,
        number: Int,
        presence: Float
    ) {
        if (alpha <= 4) return
        val armScale = 0.72f + 0.28f * presence
        val shoulderY = hh * 0.14f

        when (gesture) {
            HandGesture.NONE -> Unit

            HandGesture.NUMBER_COUNT -> {
                val count = number.coerceIn(1, 10)
                val rightCount = if (count <= 5) count else count - 5
                val leftCount = if (count > 5) 5 else 0

                if (leftCount > 0) {
                    drawEmoFingerArm(
                        canvas = canvas,
                        isLeft = true,
                        shoulderX = -hw * 0.92f,
                        shoulderY = shoulderY,
                        palmCx = -hw * (1.28f * armScale),
                        palmCy = -hh * 0.12f + sin(t * 2.8f) * hh * 0.03f,
                        unit = hw * 0.165f,
                        fingerCount = leftCount,
                        tiltDeg = -10f,
                        alpha = alpha
                    )
                } else {
                    // Subtle resting EMO arm stub on left
                    drawEmoRestingArm(canvas, isLeft = true, hw = hw, hh = hh, alpha = alpha)
                }

                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = false,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.28f * armScale),
                    palmCy = -hh * 0.12f + sin(t * 2.8f + 0.6f) * hh * 0.03f,
                    unit = hw * 0.165f,
                    fingerCount = rightCount,
                    tiltDeg = 10f,
                    alpha = alpha
                )
            }

            HandGesture.WAVE -> {
                drawEmoRestingArm(canvas, isLeft = true, hw = hw, hh = hh, alpha = alpha)
                val waveTilt = 16f + sin(t * 10.5f) * 20f
                val waveY = -hh * 0.24f + sin(t * 5.2f) * hh * 0.04f
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = false,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.30f * armScale),
                    palmCy = waveY,
                    unit = hw * 0.165f,
                    fingerCount = 5,
                    tiltDeg = waveTilt,
                    alpha = alpha
                )
            }

            HandGesture.THUMBS_UP -> {
                drawEmoRestingArm(canvas, isLeft = true, hw = hw, hh = hh, alpha = alpha)
                val bob = sin(t * 4.5f) * hh * 0.04f
                drawEmoThumbsUpArm(
                    canvas = canvas,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.28f * armScale),
                    palmCy = -hh * 0.06f + bob,
                    unit = hw * 0.175f,
                    alpha = alpha
                )
            }

            HandGesture.CLAP -> {
                val clapCycle = abs(sin(t * 9.5f))
                val shiftX = clapCycle * hw * 0.14f
                val u = hw * 0.155f
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = true,
                    shoulderX = -hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = -hw * (1.24f * armScale) + shiftX,
                    palmCy = hh * 0.12f,
                    unit = u,
                    fingerCount = 5,
                    tiltDeg = 22f - clapCycle * 10f,
                    alpha = alpha
                )
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = false,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.24f * armScale) - shiftX,
                    palmCy = hh * 0.12f,
                    unit = u,
                    fingerCount = 5,
                    tiltDeg = -22f + clapCycle * 10f,
                    alpha = alpha
                )
            }

            HandGesture.HEART -> {
                val pulse = sin(t * 4.2f) * hh * 0.03f
                val u = hw * 0.155f
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = true,
                    shoulderX = -hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = -hw * (1.22f * armScale),
                    palmCy = -hh * 0.08f + pulse,
                    unit = u,
                    fingerCount = 2,
                    tiltDeg = 26f,
                    alpha = alpha
                )
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = false,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.22f * armScale),
                    palmCy = -hh * 0.08f + pulse,
                    unit = u,
                    fingerCount = 2,
                    tiltDeg = -26f,
                    alpha = alpha
                )
            }

            HandGesture.STOP_PALM -> {
                drawEmoRestingArm(canvas, isLeft = true, hw = hw, hh = hh, alpha = alpha)
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = false,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.28f * armScale),
                    palmCy = -hh * 0.14f,
                    unit = hw * 0.175f,
                    fingerCount = 5,
                    tiltDeg = 4f,
                    alpha = alpha
                )
            }

            HandGesture.CELEBRATE_UP -> {
                val pump = abs(sin(t * 6.5f)) * hh * 0.12f
                val u = hw * 0.155f
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = true,
                    shoulderX = -hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = -hw * (1.28f * armScale),
                    palmCy = -hh * 0.24f - pump,
                    unit = u,
                    fingerCount = 5,
                    tiltDeg = -18f,
                    alpha = alpha
                )
                drawEmoFingerArm(
                    canvas = canvas,
                    isLeft = false,
                    shoulderX = hw * 0.92f,
                    shoulderY = shoulderY,
                    palmCx = hw * (1.28f * armScale),
                    palmCy = -hh * 0.24f - pump,
                    unit = u,
                    fingerCount = 5,
                    tiltDeg = 18f,
                    alpha = alpha
                )
            }
        }
    }

    private fun drawEmoRestingArm(
        canvas: Canvas,
        isLeft: Boolean,
        hw: Float,
        hh: Float,
        alpha: Int
    ) {
        val dir = if (isLeft) -1f else 1f
        val armStroke = (hw * 0.11f).coerceAtLeast(2.5f)
        fillPaint.color = Color.argb((alpha * 0.85f).toInt(), 215, 225, 240)
        canvas.drawCircle(dir * hw * 0.94f, hh * 0.14f, armStroke * 0.52f, fillPaint)
        strokePaint.strokeWidth = armStroke
        strokePaint.color = Color.argb(alpha, 238, 242, 248)
        canvas.drawLine(dir * hw * 0.94f, hh * 0.14f, dir * hw * 1.15f, hh * 0.42f, strokePaint)
        fillPaint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawCircle(dir * hw * 1.16f, hh * 0.45f, hw * 0.085f, fillPaint)
    }

    private fun drawEmoFingerArm(
        canvas: Canvas,
        isLeft: Boolean,
        shoulderX: Float,
        shoulderY: Float,
        palmCx: Float,
        palmCy: Float,
        unit: Float,
        fingerCount: Int,
        tiltDeg: Float,
        alpha: Int
    ) {
        val armThickness = (unit * 0.56f).coerceAtLeast(2.5f)
        fillPaint.color = Color.argb((alpha * 0.85f).toInt(), 215, 225, 240)
        canvas.drawCircle(shoulderX, shoulderY, armThickness * 0.54f, fillPaint)
        strokePaint.strokeWidth = armThickness * 1.35f
        strokePaint.color = Color.argb((alpha * 0.22f).toInt(), 255, 255, 255)
        canvas.drawLine(shoulderX, shoulderY, palmCx, palmCy + unit * 0.45f, strokePaint)
        strokePaint.strokeWidth = armThickness
        strokePaint.color = Color.argb(alpha, 238, 242, 248)
        canvas.drawLine(shoulderX, shoulderY, palmCx, palmCy + unit * 0.45f, strokePaint)

        // Small dark EMO wrist joint ring
        fillPaint.color = Color.argb(alpha, 20, 24, 34)
        canvas.drawCircle(palmCx, palmCy + unit * 0.45f, armThickness * 0.42f, fillPaint)

        canvas.save()
        canvas.translate(palmCx, palmCy)
        canvas.rotate(tiltDeg)

        val palmHw = unit * 0.88f
        val palmHh = unit * 0.72f
        val palmCorner = unit * 0.42f

        // Soft white glow behind EMO hand
        fillPaint.color = Color.argb((alpha * 0.22f).toInt(), 255, 255, 255)
        tempRect.set(-palmHw * 1.16f, -palmHh * 1.16f, palmHw * 1.16f, palmHh * 1.16f)
        canvas.drawRoundRect(tempRect, palmCorner, palmCorner, fillPaint)

        // Articulated upright capsule fingers (clearly countable 1..4 top fingers + optional side thumb)
        val count = fingerCount.coerceIn(0, 5)
        val fingerW = unit * 0.30f
        val fingerTopCount = count.coerceAtMost(4)
        val fingerGap = unit * 0.42f
        val totalSpan = (fingerTopCount - 1).coerceAtLeast(0) * fingerGap

        for (i in 0 until fingerTopCount) {
            val fx = -totalSpan * 0.5f + i * fingerGap
            val fLen = unit * (if (i == 1 && fingerTopCount >= 2) 1.08f else 0.96f)
            val fLeft = fx - fingerW * 0.5f
            val fRight = fx + fingerW * 0.5f
            val fTop = -palmHh - fLen * 0.74f
            val fBottom = -palmHh + unit * 0.34f
            fillPaint.color = Color.argb(alpha, 255, 255, 255)
            tempRect.set(fLeft, fTop, fRight, fBottom)
            canvas.drawRoundRect(tempRect, fingerW * 0.5f, fingerW * 0.5f, fillPaint)

            // Crisp dark knuckle divider so adjacent fingers stay visibly distinct
            strokePaint.strokeWidth = (unit * 0.08f).coerceAtLeast(1f)
            strokePaint.color = Color.argb(alpha, 18, 22, 30)
            canvas.drawRoundRect(tempRect, fingerW * 0.5f, fingerW * 0.5f, strokePaint)
        }

        // 5th finger: outstretched EMO thumb on inner side
        if (count >= 5) {
            val thumbDir = if (isLeft) 1f else -1f
            canvas.save()
            canvas.translate(thumbDir * palmHw * 0.84f, -palmHh * 0.12f)
            canvas.rotate(thumbDir * 44f)
            tempRect.set(-fingerW * 0.52f, -unit * 0.90f, fingerW * 0.52f, unit * 0.24f)
            fillPaint.color = Color.argb(alpha, 255, 255, 255)
            canvas.drawRoundRect(tempRect, fingerW * 0.5f, fingerW * 0.5f, fillPaint)
            strokePaint.strokeWidth = (unit * 0.08f).coerceAtLeast(1f)
            strokePaint.color = Color.argb(alpha, 18, 22, 30)
            canvas.drawRoundRect(tempRect, fingerW * 0.5f, fingerW * 0.5f, strokePaint)
            canvas.restore()
        }

        // Rounded white EMO palm
        fillPaint.color = Color.argb(alpha, 255, 255, 255)
        tempRect.set(-palmHw, -palmHh, palmHw, palmHh)
        canvas.drawRoundRect(tempRect, palmCorner, palmCorner, fillPaint)
        strokePaint.strokeWidth = (unit * 0.09f).coerceAtLeast(1.2f)
        strokePaint.color = Color.argb(alpha, 18, 22, 30)
        canvas.drawRoundRect(tempRect, palmCorner, palmCorner, strokePaint)

        canvas.restore()
    }

    private fun drawEmoThumbsUpArm(
        canvas: Canvas,
        shoulderX: Float,
        shoulderY: Float,
        palmCx: Float,
        palmCy: Float,
        unit: Float,
        alpha: Int
    ) {
        val armThickness = (unit * 0.56f).coerceAtLeast(2.5f)
        strokePaint.strokeWidth = armThickness
        strokePaint.color = Color.argb(alpha, 238, 242, 248)
        canvas.drawLine(shoulderX, shoulderY, palmCx, palmCy + unit * 0.42f, strokePaint)

        canvas.save()
        canvas.translate(palmCx, palmCy)
        // Raised thumb
        val thumbW = unit * 0.40f
        tempRect.set(-thumbW * 0.5f - unit * 0.18f, -unit * 1.45f, thumbW * 0.5f - unit * 0.18f, -unit * 0.25f)
        fillPaint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawRoundRect(tempRect, thumbW * 0.5f, thumbW * 0.5f, fillPaint)
        strokePaint.strokeWidth = (unit * 0.08f).coerceAtLeast(1f)
        strokePaint.color = Color.argb(alpha, 18, 22, 30)
        canvas.drawRoundRect(tempRect, thumbW * 0.5f, thumbW * 0.5f, strokePaint)

        // Compact white fist
        val fistHw = unit * 0.80f
        val fistHh = unit * 0.68f
        tempRect.set(-fistHw, -fistHh, fistHw, fistHh)
        fillPaint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawRoundRect(tempRect, unit * 0.36f, unit * 0.36f, fillPaint)
        canvas.drawRoundRect(tempRect, unit * 0.36f, unit * 0.36f, strokePaint)
        canvas.restore()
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
        val (targetEyePose, targetTopVisual) = OrbStateBus.resolveVisualStyle(snapshot)

        if (currentEyePose == null) {
            currentEyePose = targetEyePose
            prevEyePose = targetEyePose
            eyeTransProgress = 1f
        } else if (currentEyePose != targetEyePose) {
            prevEyePose = currentEyePose
            currentEyePose = targetEyePose
            eyeTransProgress = 0f
        }
        if (eyeTransProgress < 1f) {
            eyeTransProgress = (eyeTransProgress + dt / 0.24f).coerceIn(0f, 1f)
        }

        if (currentTopVisual == null) {
            currentTopVisual = targetTopVisual
            prevTopVisual = targetTopVisual
            topTransProgress = 1f
            topPresenceSmooth = if (targetTopVisual != TopActionVisual.NONE) 1f else 0f
        } else if (currentTopVisual != targetTopVisual) {
            prevTopVisual = currentTopVisual
            currentTopVisual = targetTopVisual
            topTransProgress = 0f
        }
        if (topTransProgress < 1f) {
            topTransProgress = (topTransProgress + dt / 0.30f).coerceIn(0f, 1f)
        }

        val targetPresence = if (targetTopVisual != TopActionVisual.NONE) 1f else 0f
        topPresenceSmooth += (targetPresence - topPresenceSmooth) * (dt * 11f).coerceIn(0.08f, 1f)

        val speed = pulseSpeed.coerceIn(0.5f, 2.0f)
        val t = timeSec * speed

        updateGazeTarget(timeSec, dt, snapshot.runState, targetEyePose, targetTopVisual)

        val isSleepingPose = targetEyePose == EyePose.SLEEPING
        val blinkCycle = t % 3.6f
        val blinkFactor = if (isSleepingPose) 0f else when {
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

        val transDip = if (eyeTransProgress < 1f && !isSleepingPose) sin(eyeTransProgress * PI.toFloat()) * 0.58f else 0f
        val effectiveBlink = maxOf(blinkFactor, transDip)

        val eyesBaseCy = cy + side * (0.02f + 0.065f * topPresenceSmooth)
        val floatBobY = when (targetEyePose) {
            EyePose.SLEEPING -> sin(t * 1.3f) * side * 0.012f
            EyePose.LAUGH_EYES -> -abs(sin(t * 9.5f)) * side * 0.016f
            EyePose.CRY_EYES -> sin(t * 2.4f) * side * 0.008f
            else -> sin(t * 2.1f) * side * 0.010f
        }
        val audioBounce = if (snapshot.runState == JarvisRunState.SPEAKING || snapshot.runState == JarvisRunState.LISTENING) {
            audioLevel * side * 0.016f * abs(sin(t * 14f))
        } else 0f

        val targetHeadTilt = when (targetEyePose) {
            EyePose.WIDE_RINGS -> sin(t * 1.4f) * 3.5f
            EyePose.HALF_MOON_BOUNCE -> sin(t * 2.4f) * 2.2f
            EyePose.THINKING_CURIOUS -> -6.5f + sin(t * 1.4f) * 2.2f
            EyePose.CURVED_HAPPY -> sin(t * 3.2f) * 3.5f
            EyePose.LAUGH_EYES -> sin(t * 7.0f) * 4.5f
            EyePose.CRY_EYES -> -3.5f + sin(t * 2.0f) * 1.8f
            EyePose.BEEPING -> sin(t * 6.0f) * 2.5f
            EyePose.LOVE_HEARTS -> sin(t * 2.8f) * 4.0f
            EyePose.WINK_PLAYFUL -> -4.5f + sin(t * 2.5f) * 2.0f
            EyePose.SURPRISED_WIDE -> sin(t * 12f) * 1.5f
            EyePose.ANGRY_SERIOUS -> sin(t * 10f) * 1.8f
            EyePose.SLEEPING -> 0f
            EyePose.HOODED_DROOP -> if (snapshot.runState == JarvisRunState.ERROR) sin(t * 18f) * 2.5f else -2.5f + sin(t * 0.9f) * 1.5f
            else -> sin(t * 1.1f) * 2.4f
        }
        smoothHeadTilt += (targetHeadTilt - smoothHeadTilt) * (dt * 10f).coerceIn(0.08f, 1f)

        val targetLeftScale = if (targetEyePose == EyePose.THINKING_CURIOUS) 1.12f else 1f
        val targetRightScale = if (targetEyePose == EyePose.THINKING_CURIOUS) 0.50f else 1f
        val targetRightShiftY = if (targetEyePose == EyePose.THINKING_CURIOUS) -side * 0.012f else 0f
        val scaleLerp = (dt * 12f).coerceIn(0.08f, 1f)
        smoothLeftEyeScale += (targetLeftScale - smoothLeftEyeScale) * scaleLerp
        smoothRightEyeScale += (targetRightScale - smoothRightEyeScale) * scaleLerp
        smoothRightEyeShiftY += (targetRightShiftY - smoothRightEyeShiftY) * scaleLerp

        // Draw Top White-Shadow Action Animation (question mark aligns directly above the smaller right eye)
        val eyeSpacing = side * 0.095f
        val topBaseCy = cy - side * 0.175f + sin(t * 2.4f) * side * 0.008f
        val topBaseScale = side * 0.145f * (0.72f + 0.28f * revealScale)
        val pTop = topTransProgress
        val easeTop = easeOutCubic(pTop)
        val popSpring = if (pTop < 1f) 0.70f + 0.30f * easeOutBack(pTop) else 1f

        val outgoingTop = prevTopVisual
        val incomingTop = currentTopVisual ?: targetTopVisual
        if (pTop < 1f && outgoingTop != null && outgoingTop != TopActionVisual.NONE && outgoingTop != incomingTop) {
            val outAlpha = (1f - easeTop * 1.45f).coerceIn(0f, 1f) * revealScale
            if (outAlpha > 0.02f) {
                val outScale = topBaseScale * (1f - easeTop * 0.28f)
                val outX = if (outgoingTop == TopActionVisual.THINKING_QUESTION) cx + eyeSpacing * 1.05f else cx
                val outY = topBaseCy - side * 0.028f * easeTop
                drawTopWhiteShadowAction(canvas, outgoingTop, outX, outY, outScale, t, audioLevel, outAlpha)
            }
        }
        if (incomingTop != TopActionVisual.NONE) {
            val inAlpha = (if (pTop < 1f) ((easeTop - 0.12f) / 0.88f).coerceIn(0f, 1f) else 1f) * revealScale
            if (inAlpha > 0.02f) {
                val inScale = topBaseScale * popSpring
                val inX = if (incomingTop == TopActionVisual.THINKING_QUESTION) cx + eyeSpacing * 1.05f else cx
                val inY = topBaseCy + side * 0.022f * (1f - easeTop)
                drawTopWhiteShadowAction(canvas, incomingTop, inX, inY, inScale, t, audioLevel, inAlpha)
            }
        }

        // Draw Twin Half-Sized Rounded-Square Animated Eyes (zero mouth)
        val eyePop = if (eyeTransProgress < 1f) (0.94f + 0.06f * easeOutBack(eyeTransProgress)) else 1f
        val baseEyeR = side * 0.060f * (0.45f + 0.55f * revealScale) * eyePop
        val finalCy = eyesBaseCy + floatBobY - audioBounce

        val activePose = if (eyeTransProgress < 0.45f && prevEyePose != null) prevEyePose!! else (currentEyePose ?: targetEyePose)
        val poseAlphaFactor = if (eyeTransProgress < 1f) {
            if (eyeTransProgress < 0.45f) (1f - eyeTransProgress / 0.45f * 0.35f) else (0.65f + (eyeTransProgress - 0.45f) / 0.55f * 0.35f)
        } else 1f

        canvas.save()
        canvas.rotate(smoothHeadTilt, cx, finalCy)

        val alphaInt = (255 * revealScale * poseAlphaFactor).toInt().coerceIn(0, 255)
        drawSingleEye(
            canvas = canvas,
            ecx = cx - eyeSpacing,
            ecy = finalCy,
            r = baseEyeR * smoothLeftEyeScale,
            pose = activePose,
            blink = effectiveBlink,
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
            ecy = finalCy + smoothRightEyeShiftY,
            r = baseEyeR * smoothRightEyeScale,
            pose = activePose,
            blink = effectiveBlink,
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

    private fun updateGazeTarget(
        timeSec: Float,
        dt: Float,
        runState: JarvisRunState,
        pose: EyePose,
        topVisual: TopActionVisual
    ) {
        when {
            topVisual == TopActionVisual.THINKING_CLOUD ||
                topVisual == TopActionVisual.THINKING_QUESTION ||
                pose == EyePose.THINKING_CURIOUS -> {
                targetGazeX = 0.34f + 0.12f * sin(timeSec * 1.5f)
                targetGazeY = -0.34f
            }
            runState == JarvisRunState.SPEAKING ||
                pose == EyePose.HALF_MOON_BOUNCE ||
                pose == EyePose.SLEEPING ||
                pose == EyePose.LAUGH_EYES ||
                pose == EyePose.CRY_EYES ||
                pose == EyePose.BEEPING ||
                pose == EyePose.LOVE_HEARTS ||
                pose == EyePose.WINK_PLAYFUL ||
                pose == EyePose.SURPRISED_WIDE ||
                pose == EyePose.ANGRY_SERIOUS -> {
                // Always look straight ahead at the user while replying or expressing emotions
                targetGazeX = 0f
                targetGazeY = 0f
            }
            topVisual == TopActionVisual.TRAINING_REC || topVisual == TopActionVisual.SEARCH_LENS || topVisual == TopActionVisual.NEWS_BROADCAST -> {
                targetGazeX = 0.36f * sin(timeSec * 2.5f)
                targetGazeY = -0.06f
            }
            pose == EyePose.WIDE_RINGS -> {
                targetGazeX = 0.08f * sin(timeSec * 1.6f)
                targetGazeY = -0.06f * cos(timeSec * 1.3f)
            }
            else -> {
                if (timeSec >= nextGazeSwitchSec) {
                    nextGazeSwitchSec = timeSec + 1.4f + ((timeSec * 7f) % 1.4f)
                    val step = (timeSec * 2.3f).toInt() % 5
                    targetGazeX = when (step) {
                        0 -> 0f
                        1 -> 0.24f
                        2 -> -0.22f
                        3 -> 0.12f
                        else -> -0.10f
                    }
                    targetGazeY = when (step) {
                        1, 2 -> -0.08f
                        3 -> 0.08f
                        else -> 0f
                    }
                }
            }
        }
        val lerp = (dt * 9.0f).coerceIn(0.06f, 0.55f)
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
        if (alpha <= 2) return
        val effectiveBlink = if (winkLeft && !isLeft) 0.92f else blink
        val openScaleY = (1f - effectiveBlink * 0.90f).coerceIn(0.08f, 1f)
        val squashX = 1f + effectiveBlink * 0.12f
        val pulseBoost = 1f + audioLevel * 0.08f

        drawCachedGlow(
            canvas = canvas,
            shader = eyeWhiteGlowShader,
            baseRadius = eyeWhiteGlowRadius,
            gx = ecx,
            gy = ecy,
            scale = if (pose == EyePose.SLEEPING) 0.85f else 1f,
            alphaFactor = (alpha / 255f) * (if (pose == EyePose.SLEEPING) 0.65f else 1f)
        )

        val rx = r * squashX * pulseBoost
        val ry = r * openScaleY * pulseBoost
        val eyeCornerR = (min(rx, ry) * 0.36f).coerceAtLeast(1.5f)

        when (pose) {
            EyePose.SLEEPING -> {
                // Thin upright rounded-square sleeping eyes: flat plain horizontal top (no slant), dimmed grey base with white bottom edge
                val breath = 0.5f + 0.5f * sin(t * 1.4f)
                val sleepAlpha = (alpha * (0.88f + 0.12f * breath)).toInt().coerceIn(0, 255)
                val sleepRx = rx * 0.94f
                val sleepBottom = ecy + ry * 0.88f
                val sleepCornerR = (min(sleepRx, ry) * 0.32f).coerceAtLeast(1.5f)
                val sc = canvas.save()
                eyeClipPath.reset()
                tempRect.set(ecx - sleepRx, ecy - ry, ecx + sleepRx, sleepBottom)
                eyeClipPath.addRoundRect(tempRect, sleepCornerR, sleepCornerR, Path.Direction.CW)
                canvas.clipPath(eyeClipPath)

                // Soft dimmed grey base
                val greyTone = (110 + 16 * breath).toInt().coerceIn(96, 134)
                fillPaint.color = Color.argb(sleepAlpha, greyTone, greyTone + 2, greyTone + 6)
                canvas.drawRoundRect(tempRect, sleepCornerR, sleepCornerR, fillPaint)

                // Subtle bright white along the lower edge
                val whiteTop = ecy + ry * (0.50f + 0.04f * (1f - breath))
                fillPaint.color = Color.argb(sleepAlpha, 248, 250, 255)
                canvas.drawRect(ecx - sleepRx * 1.05f, whiteTop, ecx + sleepRx * 1.05f, sleepBottom + ry * 0.06f, fillPaint)

                // Plain flat horizontal top cut (no slant, no curve) keeping only the sleeping eyes slim
                val flatLidY = ecy + ry * (0.08f + 0.05f * (1f - breath))
                fillPaint.color = Color.BLACK
                canvas.drawRect(ecx - sleepRx * 1.08f, ecy - ry * 1.15f, ecx + sleepRx * 1.08f, flatLidY, fillPaint)

                canvas.restoreToCount(sc)
            }

            EyePose.WIDE_RINGS -> {
                if (openScaleY < 0.22f) {
                    strokePaint.strokeWidth = (r * 0.26f).coerceAtLeast(1.8f)
                    strokePaint.color = Color.argb(alpha, 255, 255, 255)
                    canvas.drawLine(ecx - rx * 0.88f, ecy, ecx + rx * 0.88f, ecy, strokePaint)
                } else {
                    strokePaint.strokeWidth = (r * 0.26f).coerceAtLeast(1.8f)
                    strokePaint.color = Color.argb(alpha, 255, 255, 255)
                    tempRect.set(ecx - rx * 0.88f, ecy - ry * 0.88f, ecx + rx * 0.88f, ecy + ry * 0.88f)
                    val ringCorner = (min(rx, ry) * 0.34f).coerceAtLeast(1.5f)
                    canvas.drawRoundRect(tempRect, ringCorner, ringCorner, strokePaint)
                }
            }

            EyePose.CURVED_HAPPY -> {
                strokePaint.strokeWidth = (r * 0.30f).coerceAtLeast(2.0f)
                strokePaint.color = Color.argb(alpha, 255, 255, 255)
                tempRect.set(ecx - rx * 0.90f, ecy - ry * 0.45f, ecx + rx * 0.90f, ecy + ry * 0.92f)
                canvas.drawArc(tempRect, 196f, 148f, false, strokePaint)
            }

            EyePose.LAUGH_EYES -> {
                // Joyful bouncy laughing eyes (^ ^) with outer corner laugh-crinkle lines
                val bounceY = -abs(sin(t * 11f)) * r * 0.12f
                val bounceSquash = 1f + 0.08f * sin(t * 11f)
                val lrx = rx * bounceSquash
                val lry = r * 0.92f
                strokePaint.strokeWidth = (r * 0.31f).coerceAtLeast(2.1f)
                strokePaint.color = Color.argb(alpha, 255, 255, 255)
                tempRect.set(ecx - lrx * 0.92f, ecy - lry * 0.48f + bounceY, ecx + lrx * 0.92f, ecy + lry * 0.92f + bounceY)
                canvas.drawArc(tempRect, 190f, 160f, false, strokePaint)

                // Crisp outer corner laugh crinkles (no mouth)
                strokePaint.strokeWidth = (r * 0.14f).coerceAtLeast(1.3f)
                strokePaint.color = Color.argb((alpha * 0.88f).toInt(), 255, 255, 255)
                val sideDir = if (isLeft) -1f else 1f
                val cxEdge = ecx + sideDir * lrx * 0.98f
                val cyEdge = ecy + r * 0.12f + bounceY
                canvas.drawLine(cxEdge, cyEdge, cxEdge + sideDir * r * 0.28f, cyEdge - r * 0.18f, strokePaint)
                canvas.drawLine(cxEdge, cyEdge + r * 0.10f, cxEdge + sideDir * r * 0.26f, cyEdge + r * 0.18f, strokePaint)
            }

            EyePose.CRY_EYES -> {
                // Sad tilted watery eyes with falling luminous white teardrops (zero mouth)
                val quiverX = sin(t * 16f) * r * 0.025f
                val cryCx = ecx + quiverX
                val cryRy = (ry * 0.88f).coerceAtLeast(1.6f)
                drawClippedWhiteEye(canvas, cryCx, ecy, rx, cryRy, eyeCornerR, alpha) {
                    fillPaint.color = Color.BLACK
                    // Sad inner-upward brow slant
                    canvas.save()
                    canvas.rotate(if (isLeft) -16f else 16f, cryCx, ecy)
                    canvas.drawRect(cryCx - rx * 1.25f, ecy - cryRy * 1.35f, cryCx + rx * 1.25f, ecy - cryRy * 0.22f, fillPaint)
                    canvas.restore()

                    // Shimmering pleading centered pupil
                    val pSize = min(rx, cryRy) * 0.40f
                    tempRect.set(cryCx - pSize, ecy + cryRy * 0.08f - pSize, cryCx + pSize, ecy + cryRy * 0.08f + pSize)
                    canvas.drawRoundRect(tempRect, pSize * 0.42f, pSize * 0.42f, fillPaint)

                    // Bright watery highlight glints inside pupil
                    fillPaint.color = Color.argb(alpha, 255, 255, 255)
                    canvas.drawCircle(cryCx - pSize * 0.35f, ecy - pSize * 0.15f, pSize * 0.24f, fillPaint)
                    canvas.drawCircle(cryCx + pSize * 0.30f, ecy + pSize * 0.32f, pSize * 0.14f, fillPaint)
                }

                // Animated falling glowing teardrops below each eye
                for (dropIdx in 0..1) {
                    val phase = (t * 1.15f + dropIdx * 0.50f + if (isLeft) 0f else 0.25f) % 1f
                    val tearX = cryCx + (if (isLeft) -rx * 0.34f else rx * 0.34f)
                    val tearY = ecy + cryRy * 0.85f + phase * r * 1.05f
                    val tearR = r * (0.20f - dropIdx * 0.03f) * (1f - phase * 0.35f)
                    val tearAlpha = ((1f - phase * 0.85f).coerceIn(0f, 1f) * alpha).toInt()
                    if (tearAlpha > 8 && tearR > 0.8f) {
                        fillPaint.color = Color.argb(tearAlpha, 255, 255, 255)
                        shapePath.reset()
                        shapePath.moveTo(tearX, tearY - tearR * 1.45f)
                        shapePath.cubicTo(
                            tearX + tearR * 0.95f, tearY - tearR * 0.25f,
                            tearX + tearR, tearY + tearR * 0.95f,
                            tearX, tearY + tearR
                        )
                        shapePath.cubicTo(
                            tearX - tearR, tearY + tearR * 0.95f,
                            tearX - tearR * 0.95f, tearY - tearR * 0.25f,
                            tearX, tearY - tearR * 1.45f
                        )
                        shapePath.close()
                        canvas.drawPath(shapePath, fillPaint)
                    }
                }
            }

            EyePose.BEEPING -> {
                // Digital rhythmic pulse / radar-beep eyes synced to beat
                val beat = abs(sin(t * 9.5f))
                val beepScale = 0.90f + 0.16f * beat
                val brx = rx * beepScale
                val bry = ry * beepScale
                val bCorner = (min(brx, bry) * 0.34f).coerceAtLeast(1.5f)
                // Glowing digital outer frame
                strokePaint.strokeWidth = (r * (0.20f + 0.12f * beat)).coerceAtLeast(1.6f)
                strokePaint.color = Color.argb(alpha, 255, 255, 255)
                tempRect.set(ecx - brx * 0.90f, ecy - bry * 0.90f, ecx + brx * 0.90f, ecy + bry * 0.90f)
                canvas.drawRoundRect(tempRect, bCorner, bCorner, strokePaint)

                // Inner pulsing digital core + horizontal equalizer bar
                val coreR = min(brx, bry) * (0.24f + 0.26f * beat)
                val coreAlpha = ((0.55f + 0.45f * beat) * alpha).toInt().coerceIn(0, 255)
                fillPaint.color = Color.argb(coreAlpha, 255, 255, 255)
                tempRect.set(ecx - coreR, ecy - coreR * 0.72f, ecx + coreR, ecy + coreR * 0.72f)
                canvas.drawRoundRect(tempRect, coreR * 0.35f, coreR * 0.35f, fillPaint)
            }

            EyePose.LOVE_HEARTS -> {
                // Warm white eyes with pulsing centered heart pupils
                val beat = 0.88f + 0.18f * abs(sin(t * 5.8f))
                tempRect.set(ecx - rx, ecy - ry, ecx + rx, ecy + ry)
                fillPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawRoundRect(tempRect, eyeCornerR, eyeCornerR, fillPaint)

                val hs = min(rx, ry) * 0.56f * beat
                fillPaint.color = Color.BLACK
                shapePath.reset()
                shapePath.moveTo(ecx, ecy + hs * 0.72f)
                shapePath.cubicTo(
                    ecx - hs * 1.15f, ecy + hs * 0.08f,
                    ecx - hs * 0.95f, ecy - hs * 0.85f,
                    ecx, ecy - hs * 0.28f
                )
                shapePath.cubicTo(
                    ecx + hs * 0.95f, ecy - hs * 0.85f,
                    ecx + hs * 1.15f, ecy + hs * 0.08f,
                    ecx, ecy + hs * 0.72f
                )
                shapePath.close()
                canvas.drawPath(shapePath, fillPaint)
            }

            EyePose.WINK_PLAYFUL -> {
                if (!isLeft) {
                    // Playful crisp winking eye arc
                    strokePaint.strokeWidth = (r * 0.30f).coerceAtLeast(2.0f)
                    strokePaint.color = Color.argb(alpha, 255, 255, 255)
                    tempRect.set(ecx - rx * 0.88f, ecy - r * 0.42f, ecx + rx * 0.88f, ecy + r * 0.82f)
                    canvas.drawArc(tempRect, 196f, 148f, false, strokePaint)
                } else {
                    tempRect.set(ecx - rx, ecy - ry, ecx + rx, ecy + ry)
                    fillPaint.color = Color.argb(alpha, 255, 255, 255)
                    canvas.drawRoundRect(tempRect, eyeCornerR, eyeCornerR, fillPaint)

                    val pupilR = min(rx, ry) * 0.42f
                    fillPaint.color = Color.BLACK
                    tempRect.set(ecx - pupilR, ecy - pupilR, ecx + pupilR, ecy + pupilR)
                    canvas.drawRoundRect(tempRect, pupilR * 0.38f, pupilR * 0.38f, fillPaint)
                }
            }

            EyePose.SURPRISED_WIDE -> {
                val wideRx = rx * 1.08f
                val wideRy = ry * 1.14f
                val wideCorner = (min(wideRx, wideRy) * 0.36f).coerceAtLeast(1.6f)
                tempRect.set(ecx - wideRx, ecy - wideRy, ecx + wideRx, ecy + wideRy)
                fillPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawRoundRect(tempRect, wideCorner, wideCorner, fillPaint)

                val jitterX = sin(t * 24f) * wideRx * 0.04f
                val jitterY = cos(t * 20f) * wideRy * 0.04f
                val pupilR = min(wideRx, wideRy) * 0.25f
                fillPaint.color = Color.BLACK
                tempRect.set(ecx + jitterX - pupilR, ecy + jitterY - pupilR, ecx + jitterX + pupilR, ecy + jitterY + pupilR)
                canvas.drawRoundRect(tempRect, pupilR * 0.40f, pupilR * 0.40f, fillPaint)
            }

            EyePose.ANGRY_SERIOUS -> {
                drawClippedWhiteEye(canvas, ecx, ecy, rx, ry, eyeCornerR, alpha) {
                    fillPaint.color = Color.BLACK
                    canvas.save()
                    canvas.rotate(if (isLeft) 18f else -18f, ecx, ecy)
                    canvas.drawRect(ecx - rx * 1.25f, ecy - ry * 1.35f, ecx + rx * 1.25f, ecy - ry * 0.20f, fillPaint)
                    canvas.restore()
                    val pupilR = min(rx, ry) * 0.38f
                    tempRect.set(ecx - pupilR, ecy + ry * 0.08f - pupilR, ecx + pupilR, ecy + ry * 0.08f + pupilR)
                    canvas.drawRoundRect(tempRect, pupilR * 0.36f, pupilR * 0.36f, fillPaint)
                }
            }

            EyePose.HALF_MOON_BOUNCE -> {
                // Centered straight-looking expressive speaking eyes (NO sideways offset)
                drawClippedWhiteEye(canvas, ecx, ecy, rx, ry, eyeCornerR, alpha) {
                    val pupilR = min(rx, ry) * 0.42f
                    val maxOffX = (rx - pupilR - rx * 0.16f).coerceAtLeast(0f)
                    val maxOffY = (ry - pupilR - ry * 0.16f).coerceAtLeast(0f)
                    val px = ecx + (gazeX * 0.75f).coerceIn(-1f, 1f) * maxOffX
                    val py = ecy + (gazeY * 0.75f).coerceIn(-1f, 1f) * maxOffY
                    fillPaint.color = Color.BLACK
                    tempRect.set(px - pupilR, py - pupilR, px + pupilR, py + pupilR)
                    canvas.drawRoundRect(tempRect, pupilR * 0.38f, pupilR * 0.38f, fillPaint)
                    // Subtle warm lower-lid smile lift synced with audioLevel while speaking
                    val lift = ry * (0.14f + audioLevel * 0.18f)
                    canvas.drawRect(ecx - rx * 1.1f, ecy + ry - lift, ecx + rx * 1.1f, ecy + ry * 1.2f, fillPaint)
                }
            }

            EyePose.HALF_LID_FOCUSED -> {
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

            EyePose.THINKING_CURIOUS -> {
                if (isLeft) {
                    // Attentive larger left eye glancing curiously toward the puzzle
                    tempRect.set(ecx - rx, ecy - ry, ecx + rx, ecy + ry)
                    fillPaint.color = Color.argb(alpha, 255, 255, 255)
                    canvas.drawRoundRect(tempRect, eyeCornerR, eyeCornerR, fillPaint)

                    val pupilR = min(rx, ry) * 0.42f
                    val maxOffX = (rx - pupilR - rx * 0.14f).coerceAtLeast(0f)
                    val maxOffY = (ry - pupilR - ry * 0.14f).coerceAtLeast(0f)
                    val px = ecx + (gazeX * 0.90f).coerceIn(-1f, 1f) * maxOffX
                    val py = ecy + (gazeY * 0.90f).coerceIn(-1f, 1f) * maxOffY
                    fillPaint.color = Color.BLACK
                    tempRect.set(px - pupilR, py - pupilR, px + pupilR, py + pupilR)
                    canvas.drawRoundRect(tempRect, pupilR * 0.38f, pupilR * 0.38f, fillPaint)
                } else {
                    // Noticeably smaller squinted right eye directly beneath the '?'
                    val squintRy = (ry * 0.84f).coerceAtLeast(1.6f)
                    val squintCorner = (min(rx, squintRy) * 0.40f).coerceAtLeast(1.4f)
                    tempRect.set(ecx - rx, ecy - squintRy, ecx + rx, ecy + squintRy)
                    fillPaint.color = Color.argb(alpha, 255, 255, 255)
                    canvas.drawRoundRect(tempRect, squintCorner, squintCorner, fillPaint)

                    val pupilR = min(rx, squintRy) * 0.44f
                    val px = ecx + gazeX * rx * 0.28f
                    val py = ecy - squintRy * 0.18f
                    fillPaint.color = Color.BLACK
                    tempRect.set(px - pupilR, py - pupilR, px + pupilR, py + pupilR)
                    canvas.drawRoundRect(tempRect, pupilR * 0.40f, pupilR * 0.40f, fillPaint)
                }
            }

            EyePose.CRESCENT_GAZE -> {
                tempRect.set(ecx - rx, ecy - ry, ecx + rx, ecy + ry)
                fillPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawRoundRect(tempRect, eyeCornerR, eyeCornerR, fillPaint)

                val pupilR = min(rx, ry) * 0.44f
                val maxOffX = (rx - pupilR - rx * 0.14f).coerceAtLeast(0f)
                val maxOffY = (ry - pupilR - ry * 0.14f).coerceAtLeast(0f)
                val px = ecx + (gazeX * 0.85f).coerceIn(-1f, 1f) * maxOffX
                val py = ecy + (gazeY * 0.85f).coerceIn(-1f, 1f) * maxOffY
                fillPaint.color = Color.BLACK
                tempRect.set(px - pupilR, py - pupilR, px + pupilR, py + pupilR)
                canvas.drawRoundRect(tempRect, pupilR * 0.38f, pupilR * 0.38f, fillPaint)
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
     * Renders ONLY pure glowing white-shadow monochrome shapes above the eyes (zero allocation).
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
        if (alphaMul <= 0.02f) return

        drawCachedGlow(
            canvas = canvas,
            shader = topWhiteGlowShader,
            baseRadius = topWhiteGlowRadius,
            gx = cx,
            gy = cy,
            scale = 1f,
            alphaFactor = alphaMul
        )

        val sw = (s * 0.13f).coerceAtLeast(1.6f)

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

            TopActionVisual.THINKING_QUESTION -> {
                val bob = sin(t * 2.8f) * s * 0.065f
                val wobble = sin(t * 2.1f) * 8f
                val breath = 0.94f + 0.08f * sin(t * 3.4f)
                val qy = cy + bob
                val qs = s * breath

                canvas.save()
                canvas.rotate(wobble, cx, qy)
                drawWhiteShadowStroke(1.06f) { p ->
                    shapePath.reset()
                    shapePath.moveTo(cx - qs * 0.22f, qy - qs * 0.22f)
                    shapePath.cubicTo(
                        cx - qs * 0.22f, qy - qs * 0.50f,
                        cx + qs * 0.26f, qy - qs * 0.50f,
                        cx + qs * 0.24f, qy - qs * 0.18f
                    )
                    shapePath.cubicTo(
                        cx + qs * 0.22f, qy - qs * 0.01f,
                        cx, qy + qs * 0.02f,
                        cx, qy + qs * 0.16f
                    )
                    canvas.drawPath(shapePath, p)
                }
                drawWhiteShadowFill(1.22f) { p, sc ->
                    canvas.drawCircle(cx, qy + qs * 0.37f, qs * 0.095f * sc, p)
                }
                canvas.restore()
            }

            TopActionVisual.LISTENING_EQ -> {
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
                for (i in 0..2) {
                    val phase = (t * 0.48f + i * 0.33f) % 1f
                    val zx = cx + s * (0.06f + i * 0.20f) + sin(t * 1.8f + i * 1.1f) * s * 0.05f
                    val zy = cy + s * 0.28f - phase * s * 0.72f
                    val zs = s * (0.14f + phase * 0.10f)
                    val a = ((1f - abs(phase - 0.45f) * 1.95f).coerceIn(0f, 1f) * 240f * alphaMul).toInt()
                    if (a > 6) {
                        strokePaint.strokeWidth = sw * 1.55f
                        strokePaint.color = Color.argb((a * 0.24f).toInt(), 255, 255, 255)
                        shapePath.reset()
                        shapePath.moveTo(zx - zs, zy - zs)
                        shapePath.lineTo(zx + zs, zy - zs)
                        shapePath.lineTo(zx - zs, zy + zs)
                        shapePath.lineTo(zx + zs, zy + zs)
                        canvas.drawPath(shapePath, strokePaint)

                        strokePaint.strokeWidth = sw * 0.72f
                        strokePaint.color = Color.argb(a, 255, 255, 255)
                        canvas.drawPath(shapePath, strokePaint)
                    }
                }
            }

            TopActionVisual.TRAINING_REC -> {
                drawWhiteShadowStroke(0.85f) { p ->
                    canvas.drawCircle(cx, cy, s * 0.44f, p)
                }
                if (sin(t * 6.5f) > -0.2f) {
                    drawWhiteShadowFill(1.22f) { p, sc ->
                        canvas.drawCircle(cx, cy, s * 0.20f * sc, p)
                    }
                }
            }

            TopActionVisual.SUCCESS_CHECK -> {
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
                val p = (t * 1.5f) % 1f
                drawWhiteShadowStroke(0.8f) { paint ->
                    paint.alpha = ((1f - p) * 220f * alphaMul).toInt()
                    canvas.drawCircle(cx, cy, s * (0.20f + p * 0.45f), paint)
                }
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, s * 0.14f, fillPaint)
            }

            TopActionVisual.OPEN_APP_CARD -> {
                val p = 0.78f + 0.22f * abs(sin(t * 3.2f))
                val r = s * 0.44f * p
                drawWhiteShadowStroke(0.95f) { paint ->
                    tempRect.set(cx - r, cy - r * 0.85f, cx + r, cy + r * 0.85f)
                    canvas.drawRoundRect(tempRect, s * 0.14f, s * 0.14f, paint)
                }
                strokePaint.strokeWidth = sw * 0.85f
                strokePaint.color = Color.argb((220 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawLine(cx - r * 0.5f, cy - r * 0.35f, cx + r * 0.5f, cy - r * 0.35f, strokePaint)
            }

            TopActionVisual.CALL_HANDSET -> {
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
                val r = s * 0.44f
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx, cy, r, paint)
                    canvas.drawLine(cx, cy, cx, cy - r * 0.55f, paint)
                    val angle = t * 4.5f
                    canvas.drawLine(cx, cy, cx + cos(angle) * r * 0.45f, cy + sin(angle) * r * 0.45f, paint)
                }
            }

            TopActionVisual.CALENDAR_TICK -> {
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
                val ox = cos(t * 2.5f) * s * 0.10f
                val oy = sin(t * 2.5f) * s * 0.08f
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx - s * 0.06f + ox, cy - s * 0.06f + oy, s * 0.28f, paint)
                    canvas.drawLine(cx + s * 0.14f + ox, cy + s * 0.14f + oy, cx + s * 0.40f + ox, cy + s * 0.40f + oy, paint)
                }
            }

            TopActionVisual.CAMERA_SHUTTER -> {
                val d = s * 0.42f
                val leg = s * 0.18f
                drawWhiteShadowStroke(0.9f) { paint ->
                    canvas.drawLine(cx - d, cy - d, cx - d + leg, cy - d, paint)
                    canvas.drawLine(cx - d, cy - d, cx - d, cy - d + leg, paint)
                    canvas.drawLine(cx + d, cy - d, cx + d - leg, cy - d, paint)
                    canvas.drawLine(cx + d, cy - d, cx + d, cy - d + leg, paint)
                    canvas.drawLine(cx - d, cy + d, cx - d + leg, cy + d, paint)
                    canvas.drawLine(cx - d, cy + d, cx - d, cy + d - leg, paint)
                    canvas.drawLine(cx + d, cy + d, cx + d - leg, cy + d, paint)
                    canvas.drawLine(cx + d, cy + d, cx + d, cy + d - leg, paint)
                }
                val flash = 0.55f + 0.45f * sin(t * 5f)
                fillPaint.color = Color.argb((235 * flash * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, s * 0.16f, fillPaint)
            }

            TopActionVisual.VIDEO_PLAY_FILM -> {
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
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawLine(cx, cy - s * 0.36f, cx, cy + s * 0.18f, paint)
                }
                drawWhiteShadowFill(1.18f) { paint, sc ->
                    canvas.drawCircle(cx, cy + s * 0.24f, s * 0.18f * sc, paint)
                }
            }

            TopActionVisual.FINANCE_COIN -> {
                val sx = 0.72f + 0.28f * abs(cos(t * 2.4f))
                drawWhiteShadowStroke(0.95f) { paint ->
                    tempRect.set(cx - s * 0.38f * sx, cy - s * 0.38f, cx + s * 0.38f * sx, cy + s * 0.38f)
                    canvas.drawOval(tempRect, paint)
                    canvas.drawLine(cx, cy - s * 0.20f, cx, cy + s * 0.20f, paint)
                }
            }

            TopActionVisual.DESIGN_SPARKLE -> {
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
                val shake = sin(t * 22f) * s * 0.05f
                drawWhiteShadowStroke(0.95f) { paint ->
                    canvas.drawCircle(cx + shake, cy, s * 0.44f, paint)
                    canvas.drawLine(cx + shake, cy - s * 0.22f, cx + shake, cy + s * 0.08f, paint)
                }
                fillPaint.color = Color.argb((240 * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx + shake, cy + s * 0.25f, s * 0.07f, fillPaint)
            }

            TopActionVisual.BEEP_PULSE -> {
                for (i in 0..1) {
                    val p = (t * 1.7f + i * 0.5f) % 1f
                    val r = s * (0.14f + p * 0.48f)
                    val fade = (1f - p)
                    strokePaint.strokeWidth = sw * 1.5f
                    strokePaint.color = Color.argb((55 * fade * alphaMul).toInt(), 255, 255, 255)
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    strokePaint.strokeWidth = sw * 0.75f
                    strokePaint.color = Color.argb((230 * fade * alphaMul).toInt(), 255, 255, 255)
                    canvas.drawCircle(cx, cy, r, strokePaint)
                }
                val flash = 0.6f + 0.4f * abs(sin(t * 9.5f))
                fillPaint.color = Color.argb((245 * flash * alphaMul).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, s * 0.13f, fillPaint)
            }

            TopActionVisual.LAUGH_SPARKS -> {
                for (i in -1..1) {
                    val phase = t * 6.5f + i * 1.1f
                    val sx = cx + i * s * 0.34f
                    val sy = cy - abs(sin(phase)) * s * 0.24f
                    val sr = s * (0.14f + 0.05f * sin(phase))
                    drawWhiteShadowFill(1.18f) { p, sc ->
                        val k = sr * sc
                        shapePath.reset()
                        shapePath.moveTo(sx, sy - k)
                        shapePath.lineTo(sx + k * 0.30f, sy - k * 0.30f)
                        shapePath.lineTo(sx + k, sy)
                        shapePath.lineTo(sx + k * 0.30f, sy + k * 0.30f)
                        shapePath.lineTo(sx, sy + k)
                        shapePath.lineTo(sx - k * 0.30f, sy + k * 0.30f)
                        shapePath.lineTo(sx - k, sy)
                        shapePath.lineTo(sx - k * 0.30f, sy - k * 0.30f)
                        shapePath.close()
                        canvas.drawPath(shapePath, p)
                    }
                }
            }

            TopActionVisual.HEART_GLOW -> {
                val pulse = 0.88f + 0.16f * abs(sin(t * 5.2f))
                val hs = s * 0.42f * pulse
                val bob = sin(t * 2.6f) * s * 0.06f
                drawWhiteShadowFill(1.16f) { p, sc ->
                    val k = hs * sc
                    val hy = cy + bob
                    shapePath.reset()
                    shapePath.moveTo(cx, hy + k * 0.68f)
                    shapePath.cubicTo(
                        cx - k * 1.12f, hy + k * 0.06f,
                        cx - k * 0.92f, hy - k * 0.84f,
                        cx, hy - k * 0.26f
                    )
                    shapePath.cubicTo(
                        cx + k * 0.92f, hy - k * 0.84f,
                        cx + k * 1.12f, hy + k * 0.06f,
                        cx, hy + k * 0.68f
                    )
                    shapePath.close()
                    canvas.drawPath(shapePath, p)
                }
            }
        }
    }

    private fun easeOutCubic(x: Float): Float {
        val inv = 1f - x.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun easeInCubic(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * t
    }

    private fun easeInOutCubic(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f
    }

    private fun easeOutBack(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val u = t - 1f
        return 1f + c3 * u * u * u + c1 * u * u
    }
}
