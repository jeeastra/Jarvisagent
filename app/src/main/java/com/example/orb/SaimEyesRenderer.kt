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
    private var blueRingShader: RadialGradient? = null
    private var blueRingRadius = 10f
    private var blueDotShader: RadialGradient? = null
    private var blueDotRadius = 10f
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

    private var currentEyePose: EyePose? = null
    private var prevEyePose: EyePose? = null
    private var eyeTransProgress = 1f

    private var currentTopVisual: TopActionVisual? = null
    private var prevTopVisual: TopActionVisual? = null
    private var topTransProgress = 1f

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

        blueRingRadius = (side * 0.46f).coerceAtLeast(16f)
        blueRingShader = RadialGradient(
            0f, 0f, blueRingRadius,
            intArrayOf(
                Color.argb(115, 86, 134, 255),
                Color.argb(58, 66, 114, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.32f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )

        blueDotRadius = (side * 0.13f).coerceAtLeast(10f)
        blueDotShader = RadialGradient(
            0f, 0f, blueDotRadius,
            intArrayOf(
                Color.argb(180, 210, 228, 255),
                Color.argb(85, 82, 128, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.18f, 0.55f, 1f),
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

        val introElapsed = (timeSec - wakeStartTimeSec).coerceAtLeast(0f)
        val introDuration = 2.40f

        val saveCount = canvas.save()
        shapePath.reset()
        shapePath.addRoundRect(squareRect, cornerR, cornerR, Path.Direction.CW)
        canvas.clipPath(shapePath)

        if (introElapsed < introDuration) {
            val p = (introElapsed / introDuration).coerceIn(0f, 1f)
            drawVideo1WakeIntro(canvas, cx, cy, side, p)
            if (p > 0.88f) {
                val reveal = easeOutCubic(((p - 0.88f) / 0.12f).coerceIn(0f, 1f))
                drawEyesAndTopAction(canvas, cx, cy, side, timeSec, dt, snapshot, smoothAudio, pulseSpeed, reveal)
            }
        } else {
            drawEyesAndTopAction(canvas, cx, cy, side, timeSec, dt, snapshot, smoothAudio, pulseSpeed, 1f)
        }

        canvas.restoreToCount(saveCount)
    }

    /**
     * Complete Video-1 opening sequence (2.40s) with smooth handoff to eyes:
     * 0.00 - 0.08: Tiny glowing pinpoint spark in pure dark center
     * 0.08 - 0.27: Bottom glowing blue-white U-arc expands upward to close a full glowing circle
     * 0.27 - 0.43: Luminous droplet stretches UPWARD from 6 o'clock rim into the centered white orb dot
     * 0.43 - 0.57: Full crisp glowing ring + centered white orb + subtle blue floor reflection
     * 0.57 - 0.76: 3D tilted rotating crescent/oval orbital sweep around center dot
     * 0.76 - 0.90: Twin symmetric closing aperture wing arcs shrink & fade cleanly into pinpoint
     * 0.90 - 1.00: Subtle pinpoint split softly dissolves into the twin rounded-square Eyes
     */
    private fun drawVideo1WakeIntro(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        side: Float,
        p: Float
    ) {
        val baseRingR = side * 0.27f

        when {
            p < 0.08f -> {
                val k = easeOutCubic((p / 0.08f).coerceIn(0f, 1f))
                val r = side * 0.015f * k
                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx, cy, scale = 0.65f * k, alphaFactor = 0.75f * k)
                fillPaint.color = Color.argb((255 * k).toInt(), 238, 244, 255)
                canvas.drawCircle(cx, cy, r.coerceAtLeast(1.5f), fillPaint)
            }

            p < 0.27f -> {
                val ap = easeOutCubic(((p - 0.08f) / 0.19f).coerceIn(0f, 1f))
                val sweep = 95f + ap * 265f
                val startAngle = 90f - sweep * 0.5f

                drawFloorReflection(canvas, cx, cy + baseRingR * 1.18f, 0.85f, 0.42f * ap)
                drawCachedGlow(canvas, blueRingShader, blueRingRadius, cx, cy, scale = 1f, alphaFactor = ap)

                tempRect.set(cx - baseRingR, cy - baseRingR, cx + baseRingR, cy + baseRingR)
                strokePaint.strokeWidth = (side * 0.046f).coerceAtLeast(2.2f)
                strokePaint.color = Color.argb((122 * ap).toInt(), 82, 128, 255)
                canvas.drawArc(tempRect, startAngle, sweep, false, strokePaint)

                strokePaint.strokeWidth = (side * 0.016f).coerceAtLeast(1.5f)
                strokePaint.color = Color.argb((245 * ap).toInt(), 240, 246, 255)
                canvas.drawArc(tempRect, startAngle, sweep, false, strokePaint)
            }

            p < 0.43f -> {
                val dp = easeInOutCubic(((p - 0.27f) / 0.16f).coerceIn(0f, 1f))
                drawFloorReflection(canvas, cx, cy + baseRingR * 1.18f, 0.88f, 0.45f)
                drawCachedGlow(canvas, blueRingShader, blueRingRadius, cx, cy, scale = 1.05f, alphaFactor = 1f)

                strokePaint.strokeWidth = (side * 0.046f).coerceAtLeast(2.2f)
                strokePaint.color = Color.argb(126, 86, 132, 255)
                canvas.drawCircle(cx, cy, baseRingR, strokePaint)

                strokePaint.strokeWidth = (side * 0.016f).coerceAtLeast(1.5f)
                strokePaint.color = Color.argb(245, 242, 247, 255)
                canvas.drawCircle(cx, cy, baseRingR, strokePaint)

                val dropY = cy + baseRingR * 0.92f * (1f - dp)
                val dropRadius = side * (0.032f + 0.014f * sin(dp * PI.toFloat()))
                val neckStrength = (1f - dp) * 0.95f

                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx, dropY, scale = 0.85f, alphaFactor = 0.9f)

                if (neckStrength > 0.12f) {
                    val neckBot = cy + baseRingR * 0.98f
                    val nw = dropRadius * (0.70f * neckStrength)
                    shapePath.reset()
                    shapePath.moveTo(cx - nw * 1.25f, neckBot)
                    shapePath.quadTo(cx - nw * 0.45f, (dropY + neckBot) * 0.5f, cx - dropRadius * 0.72f, dropY)
                    shapePath.lineTo(cx + dropRadius * 0.72f, dropY)
                    shapePath.quadTo(cx + nw * 0.45f, (dropY + neckBot) * 0.5f, cx + nw * 1.25f, neckBot)
                    shapePath.close()
                    fillPaint.color = Color.argb((210 * neckStrength).toInt(), 215, 228, 255)
                    canvas.drawPath(shapePath, fillPaint)
                }

                fillPaint.color = Color.WHITE
                canvas.drawCircle(cx, dropY, dropRadius, fillPaint)
            }

            p < 0.57f -> {
                val hp = ((p - 0.43f) / 0.14f).coerceIn(0f, 1f)
                val pulse = 1f + 0.03f * sin(hp * PI.toFloat())
                val r = baseRingR * pulse

                drawFloorReflection(canvas, cx, cy + r * 1.18f, 0.88f, 0.45f)
                drawCachedGlow(canvas, blueRingShader, blueRingRadius, cx, cy, scale = 1.05f * pulse, alphaFactor = 1f)

                strokePaint.strokeWidth = (side * 0.046f).coerceAtLeast(2.2f)
                strokePaint.color = Color.argb(128, 86, 132, 255)
                canvas.drawCircle(cx, cy, r, strokePaint)

                strokePaint.strokeWidth = (side * 0.016f).coerceAtLeast(1.5f)
                strokePaint.color = Color.argb(248, 242, 247, 255)
                canvas.drawCircle(cx, cy, r, strokePaint)

                val dotR = side * 0.044f
                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx, cy, scale = 0.95f, alphaFactor = 1f)
                fillPaint.color = Color.WHITE
                canvas.drawCircle(cx, cy, dotR, fillPaint)
            }

            p < 0.76f -> {
                val rp = easeInOutCubic(((p - 0.57f) / 0.19f).coerceIn(0f, 1f))
                val rotDeg = -48f + rp * 82f
                val rx = baseRingR * (0.95f - rp * 0.20f)
                val ry = baseRingR * (0.85f - 0.34f * sin(rp * PI.toFloat()) - rp * 0.16f)

                drawFloorReflection(canvas, cx, cy + baseRingR * 1.15f, 0.75f, 0.32f * (1f - rp * 0.5f))

                canvas.save()
                canvas.rotate(rotDeg, cx, cy)
                drawCachedGlow(canvas, blueRingShader, blueRingRadius, cx, cy, scale = 0.85f, alphaFactor = 0.85f)

                tempRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
                val startAng = -35f + rp * 55f
                val sweepAng = 225f - rp * 35f

                strokePaint.strokeWidth = (side * 0.042f).coerceAtLeast(2f)
                strokePaint.color = Color.argb(115, 86, 132, 255)
                canvas.drawArc(tempRect, startAng, sweepAng, false, strokePaint)

                strokePaint.strokeWidth = (side * 0.016f).coerceAtLeast(1.4f)
                strokePaint.color = Color.argb(240, 236, 244, 255)
                canvas.drawArc(tempRect, startAng, sweepAng, false, strokePaint)
                canvas.restore()

                val dotR = side * (0.040f * (1f - rp * 0.35f))
                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx, cy, scale = 0.82f, alphaFactor = 0.9f)
                fillPaint.color = Color.WHITE
                canvas.drawCircle(cx, cy, dotR, fillPaint)
            }

            p < 0.90f -> {
                val cp = easeInCubic(((p - 0.76f) / 0.14f).coerceIn(0f, 1f))
                val r = baseRingR * (0.74f * (1f - cp * 0.88f))
                val wingAlpha = (240f * (1f - cp * 0.85f)).toInt().coerceIn(0, 255)
                val rotDeg = 20f + cp * 105f

                canvas.save()
                canvas.rotate(rotDeg, cx, cy)
                tempRect.set(cx - r, cy - r, cx + r, cy + r)

                strokePaint.strokeWidth = (side * 0.036f * (1f - cp * 0.5f)).coerceAtLeast(1.6f)
                strokePaint.color = Color.argb((wingAlpha * 0.45f).toInt(), 92, 136, 255)
                canvas.drawArc(tempRect, -45f, 95f, false, strokePaint)
                canvas.drawArc(tempRect, 135f, 95f, false, strokePaint)

                strokePaint.strokeWidth = (side * 0.013f * (1f - cp * 0.4f)).coerceAtLeast(1.2f)
                strokePaint.color = Color.argb(wingAlpha, 238, 244, 255)
                canvas.drawArc(tempRect, -45f, 95f, false, strokePaint)
                canvas.drawArc(tempRect, 135f, 95f, false, strokePaint)
                canvas.restore()

                val dotFade = (1f - cp * 0.35f).coerceIn(0.4f, 1f)
                val dotR = side * (0.025f * (1f - cp * 0.50f)).coerceAtLeast(side * 0.012f)
                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx, cy, scale = 0.65f * dotFade, alphaFactor = dotFade)
                fillPaint.color = Color.argb((240 * dotFade).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, cy, dotR, fillPaint)
            }

            else -> {
                // Smooth pinpoint split gently dissolving into the twin rounded-square eyes
                val splitP = easeOutCubic(((p - 0.90f) / 0.10f).coerceIn(0f, 1f))
                val fadeOut = (1f - splitP).coerceIn(0f, 1f)
                val spreadX = side * 0.095f * splitP
                val targetY = cy + side * 0.02f
                val dotR = side * (0.013f * (1f - splitP * 0.45f))
                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx - spreadX, targetY, scale = 0.35f * fadeOut, alphaFactor = fadeOut * 0.65f)
                drawCachedGlow(canvas, blueDotShader, blueDotRadius, cx + spreadX, targetY, scale = 0.35f * fadeOut, alphaFactor = fadeOut * 0.65f)
                fillPaint.color = Color.argb((190 * fadeOut).toInt(), 235, 244, 255)
                canvas.drawCircle(cx - spreadX, targetY, dotR, fillPaint)
                canvas.drawCircle(cx + spreadX, targetY, dotR, fillPaint)
            }
        }
    }

    private fun drawFloorReflection(canvas: Canvas, cx: Float, fy: Float, scaleX: Float, alphaFactor: Float) {
        if (alphaFactor <= 0.02f) return
        canvas.save()
        canvas.scale(scaleX, 0.28f, cx, fy)
        drawCachedGlow(canvas, blueRingShader, blueRingRadius, cx, fy, scale = 0.72f, alphaFactor = alphaFactor)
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

        updateGazeTarget(timeSec, dt, targetEyePose, targetTopVisual)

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

        val transDip = if (eyeTransProgress < 1f) sin(eyeTransProgress * PI.toFloat()) * 0.58f else 0f
        val effectiveBlink = maxOf(blinkFactor, transDip)

        val eyesBaseCy = cy + side * (0.02f + 0.065f * topPresenceSmooth)
        val floatBobY = sin(t * 2.1f) * side * 0.010f
        val audioBounce = if (snapshot.runState == JarvisRunState.SPEAKING || snapshot.runState == JarvisRunState.LISTENING) {
            audioLevel * side * 0.016f * abs(sin(t * 14f))
        } else 0f

        val targetHeadTilt = when (targetEyePose) {
            EyePose.WIDE_RINGS -> sin(t * 1.4f) * 3.5f
            EyePose.HALF_MOON_BOUNCE -> sin(t * 2.8f) * 4.5f
            EyePose.CURVED_HAPPY -> sin(t * 3.2f) * 3.5f
            EyePose.HOODED_DROOP -> if (snapshot.runState == JarvisRunState.ERROR) sin(t * 18f) * 2.5f else -2.5f + sin(t * 0.9f) * 1.5f
            else -> sin(t * 1.1f) * 2.4f
        }
        smoothHeadTilt += (targetHeadTilt - smoothHeadTilt) * (dt * 10f).coerceIn(0.08f, 1f)

        // Draw Top White-Shadow Action Animation with smooth crossfade + pop-scale transition
        val topCx = cx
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
                val outY = topBaseCy - side * 0.028f * easeTop
                drawTopWhiteShadowAction(canvas, outgoingTop, topCx, outY, outScale, t, audioLevel, outAlpha)
            }
        }
        if (incomingTop != TopActionVisual.NONE) {
            val inAlpha = (if (pTop < 1f) ((easeTop - 0.12f) / 0.88f).coerceIn(0f, 1f) else 1f) * revealScale
            if (inAlpha > 0.02f) {
                val inScale = topBaseScale * popSpring
                val inY = topBaseCy + side * 0.022f * (1f - easeTop)
                drawTopWhiteShadowAction(canvas, incomingTop, topCx, inY, inScale, t, audioLevel, inAlpha)
            }
        }

        // Draw Twin Half-Sized Rounded-Square Animated Eyes
        val eyePop = if (eyeTransProgress < 1f) (0.94f + 0.06f * easeOutBack(eyeTransProgress)) else 1f
        val eyeR = side * 0.060f * (0.45f + 0.55f * revealScale) * eyePop
        val eyeSpacing = side * 0.095f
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
            r = eyeR,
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
            ecy = finalCy,
            r = eyeR,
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
            scale = 1f,
            alphaFactor = alpha / 255f
        )

        val rx = r * squashX * pulseBoost
        val ry = r * openScaleY * pulseBoost
        val eyeCornerR = (min(rx, ry) * 0.36f).coerceAtLeast(1.5f)

        when (pose) {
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

            EyePose.HALF_MOON_BOUNCE -> {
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
