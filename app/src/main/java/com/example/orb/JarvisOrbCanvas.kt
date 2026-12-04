package com.example.orb

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import com.example.ui.theme.hueShiftColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

internal data class SpherePoint(val x: Float, val y: Float, val z: Float)
internal data class OrbitParticle(
    val angle: Float,
    val radiusMul: Float,
    val speed: Float,
    val tilt: Float,
    val phase: Float,
    val size: Float,
    val alpha: Float
)

internal object OrbGeometry {
    val fibonacciPoints: List<SpherePoint> by lazy {
        val n = 36
        val goldenAngle = PI * (3.0 - sqrt(5.0))
        List(n) { i ->
            val y = 1.0 - (i / (n - 1.0)) * 2.0
            val radiusAtY = sqrt((1.0 - y * y).coerceAtLeast(0.0))
            val theta = goldenAngle * i
            SpherePoint(
                x = (cos(theta) * radiusAtY).toFloat(),
                y = y.toFloat(),
                z = (sin(theta) * radiusAtY).toFloat()
            )
        }
    }

    val particles: List<OrbitParticle> by lazy {
        val rng = Random(4219)
        List(32) {
            OrbitParticle(
                angle = rng.nextFloat() * (2f * PI.toFloat()),
                radiusMul = 0.88f + rng.nextFloat() * 0.42f,
                speed = (0.18f + rng.nextFloat() * 0.45f) * if (rng.nextBoolean()) 1f else -1f,
                tilt = (rng.nextFloat() - 0.5f) * 0.6f,
                phase = rng.nextFloat() * 6.28f,
                size = 1.2f + rng.nextFloat() * 1.4f,
                alpha = 0.35f + rng.nextFloat() * 0.55f
            )
        }
    }
}

@Composable
fun JarvisOrbCanvas(
    snapshot: OrbSnapshot,
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null
) {
    val timeSecState = remember { mutableFloatStateOf(0f) }
    var flipToggle by remember { mutableStateOf(false) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        var lastNs = 0L
        var accumDt = 0f
        while (true) {
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                lastNs = 0L
                kotlinx.coroutines.delay(150L)
                continue
            }
            withFrameNanos { frameNs ->
                if (lastNs != 0L) {
                    val dt = ((frameNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.06f)
                    accumDt += dt
                    if (accumDt >= 0.030f) {
                        timeSecState.floatValue += accumDt
                        accumDt = 0f
                    }
                }
                lastNs = frameNs
            }
        }
    }

    LaunchedEffect(snapshot.situation) {
        if (snapshot.situation.secondaryEmoji != null) {
            while (true) {
                kotlinx.coroutines.delay(700L)
                flipToggle = !flipToggle
            }
        } else {
            flipToggle = false
        }
    }

    val activeEmoji = remember(snapshot.situation, snapshot.customEmojiOverride, flipToggle) {
        snapshot.customEmojiOverride ?: if (flipToggle && snapshot.situation.secondaryEmoji != null) {
            snapshot.situation.secondaryEmoji
        } else {
            snapshot.situation.primaryEmoji
        }
    }

    val speedMul = when (snapshot.runState) {
        JarvisRunState.IDLE -> 0.55f
        JarvisRunState.WAKE -> 2.1f
        JarvisRunState.LISTENING -> 1.1f
        JarvisRunState.THINKING -> 2.4f
        JarvisRunState.SPEAKING -> 1.65f
        JarvisRunState.TRAINING -> 1.85f
        JarvisRunState.EXECUTING -> 2.0f
        JarvisRunState.ERROR -> 1.4f
    }

    // Pure Stark Monochrome White/Silver HUD by default (hue == 0f); error gets crisp red edge
    val hudWhite = remember(snapshot.hueDegrees, snapshot.runState) {
        val base = when (snapshot.runState) {
            JarvisRunState.ERROR -> Color(0xFFFF5252)
            else -> Color.White
        }
        if (snapshot.runState == JarvisRunState.ERROR) base else hueShiftColor(base, snapshot.hueDegrees)
    }
    val hudSilver = remember(snapshot.hueDegrees, snapshot.runState) {
        if (snapshot.runState == JarvisRunState.ERROR) Color(0xFFB85C5C)
        else hueShiftColor(Color(0xFFA8B0BC), snapshot.hueDegrees)
    }

    val deltaPath = remember { Path() }
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .semantics { contentDescription = "SAIM Orb ${snapshot.runState.label}" }
            .then(
                if (onTap != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onTap
                    )
                } else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val timeSec = timeSecState.floatValue
            val audioLevel = OrbStateBus.latestAudioLevel
            val minDim = size.minDimension
            val cx = size.width / 2f
            val cy = size.height / 2f
            val baseRadius = minDim * 0.35f
            val effectiveSpeedMul = if (snapshot.runState == JarvisRunState.SPEAKING) speedMul + audioLevel * 1.15f else speedMul
            val t = timeSec * effectiveSpeedMul

            val breathe = when (snapshot.runState) {
                JarvisRunState.IDLE -> 1f + 0.015f * sin(timeSec * 1.6f)
                JarvisRunState.LISTENING -> 1f + 0.03f * sin(timeSec * 3.0f) + audioLevel * 0.05f
                JarvisRunState.THINKING -> 1f + 0.035f * sin(timeSec * 5.8f)
                JarvisRunState.SPEAKING -> 1f + 0.025f * sin(timeSec * 4.8f) + audioLevel * 0.08f
                else -> 1f + 0.03f * sin(timeSec * 4.0f)
            }
            val r = baseRadius * breathe
            val thinStroke = (minDim * 0.0032f).coerceAtLeast(1.1f)

            // 1. Subtle outer luminous aura + pure black core chassis
            drawCircle(
                color = hudWhite.copy(alpha = 0.045f),
                radius = r * 1.38f,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = Color.Black,
                radius = r * 1.24f,
                center = Offset(cx, cy)
            )

            // 2. Outer Perimeter Telemetry Hairline Ring + 36 Compass Ticks
            val outerR = r * 1.24f
            drawCircle(
                color = hudSilver.copy(alpha = 0.42f),
                radius = outerR,
                center = Offset(cx, cy),
                style = Stroke(width = thinStroke)
            )
            val tickBaseRot = t * 0.12f
            for (i in 0 until 36) {
                val a = (i / 36f) * (2f * PI.toFloat()) + tickBaseRot
                val isMajor = i % 9 == 0
                val innerTick = outerR * (if (isMajor) 0.945f else 0.97f)
                val cosA = cos(a)
                val sinA = sin(a)
                drawLine(
                    color = hudWhite.copy(alpha = if (isMajor) 0.85f else 0.42f),
                    start = Offset(cx + cosA * innerTick, cy + sinA * innerTick),
                    end = Offset(cx + cosA * outerR, cy + sinA * outerR),
                    strokeWidth = if (isMajor) thinStroke * 1.6f else thinStroke
                )
            }

            // 3. Outer Thin Ring + Orbiting Telemetry Dots
            val trackR = r * 1.14f
            drawCircle(
                color = hudWhite.copy(alpha = 0.25f),
                radius = trackR,
                center = Offset(cx, cy),
                style = Stroke(width = thinStroke)
            )
            for (pt in OrbGeometry.particles) {
                val a = pt.angle + t * pt.speed * 0.7f
                val px = cx + cos(a) * r * pt.radiusMul
                val py = cy + sin(a) * r * pt.radiusMul
                drawCircle(
                    color = hudSilver.copy(alpha = pt.alpha * 0.7f),
                    radius = pt.size * (minDim / 500f).coerceIn(0.6f, 1.4f),
                    center = Offset(px, py)
                )
            }

            // 4. Segmented Radial Power/Equalizer Block Arc (Signature detail from video)
            val blockCount = 14
            val blockRingR = r * 1.01f
            val blockBaseThick = (minDim * 0.032f).coerceAtLeast(4f)
            val blockSweepDeg = (122f / blockCount) * 0.64f
            for (i in 0 until blockCount) {
                val deg = ((-140f + (t * 16f)) + i * (122f / blockCount))
                val wave = 0.55f + 0.45f * sin(t * 3.8f + i * 0.65f)
                val activeBoost = when (snapshot.runState) {
                    JarvisRunState.SPEAKING -> 0.35f + audioLevel * 0.65f * wave
                    JarvisRunState.THINKING -> 0.45f + 0.55f * wave
                    JarvisRunState.LISTENING -> 0.40f + audioLevel * 0.50f * wave
                    else -> 0.72f + 0.28f * wave
                }
                val bThick = blockBaseThick * (0.72f + 0.35f * activeBoost)
                val br = blockRingR
                drawArc(
                    color = hudWhite.copy(alpha = (0.58f + 0.40f * activeBoost).coerceIn(0.4f, 1f)),
                    startAngle = deg,
                    sweepAngle = blockSweepDeg,
                    useCenter = false,
                    topLeft = Offset(cx - br, cy - br),
                    size = Size(br * 2f, br * 2f),
                    style = Stroke(width = bThick, cap = StrokeCap.Butt)
                )
            }

            // 5. Mechanical Vernier Tick Arc (bottom-left counter-rotating scale)
            val rulerInnerR = r * 0.85f
            val rulerOuterR = r * 0.96f
            val rulerRotRad = (-t * 0.22f) + 1.9f
            for (i in 0 until 24) {
                val a = rulerRotRad + (i / 24f) * 2.15f
                val cosA = cos(a)
                val sinA = sin(a)
                val lenMul = if (i % 4 == 0) 1.0f else 0.65f
                val endR = rulerInnerR + (rulerOuterR - rulerInnerR) * lenMul
                drawLine(
                    color = hudWhite.copy(alpha = if (i % 4 == 0) 0.90f else 0.52f),
                    start = Offset(cx + cosA * rulerInnerR, cy + sinA * rulerInnerR),
                    end = Offset(cx + cosA * endR, cy + sinA * endR),
                    strokeWidth = thinStroke * (if (i % 4 == 0) 1.5f else 0.9f)
                )
            }

            // 6. Counter-Rotating Heavy Tactical Curved Arcs & Concentric Hairlines
            val midArcR = r * 0.84f
            val heavyStroke = (minDim * 0.022f).coerceAtLeast(3f)
            val rotDeg = (t * 22f) % 360f
            drawArc(
                color = hudWhite.copy(alpha = 0.94f),
                startAngle = 35f + rotDeg,
                sweepAngle = 82f,
                useCenter = false,
                topLeft = Offset(cx - midArcR, cy - midArcR),
                size = Size(midArcR * 2f, midArcR * 2f),
                style = Stroke(width = heavyStroke, cap = StrokeCap.Butt)
            )
            drawArc(
                color = hudSilver.copy(alpha = 0.72f),
                startAngle = 155f + rotDeg,
                sweepAngle = 46f,
                useCenter = false,
                topLeft = Offset(cx - midArcR, cy - midArcR),
                size = Size(midArcR * 2f, midArcR * 2f),
                style = Stroke(width = heavyStroke * 0.75f, cap = StrokeCap.Butt)
            )

            val innerRingR = r * 0.68f
            drawCircle(
                color = hudSilver.copy(alpha = 0.35f),
                radius = innerRingR,
                center = Offset(cx, cy),
                style = Stroke(width = thinStroke)
            )
            val innerBandR = r * 0.60f
            val bandStroke = (minDim * 0.028f).coerceAtLeast(3.5f)
            drawArc(
                color = hudWhite.copy(alpha = 0.88f),
                startAngle = 105f - (t * 28f),
                sweepAngle = 112f,
                useCenter = false,
                topLeft = Offset(cx - innerBandR, cy - innerBandR),
                size = Size(innerBandR * 2f, innerBandR * 2f),
                style = Stroke(width = bandStroke, cap = StrokeCap.Butt)
            )
            drawArc(
                color = hudSilver.copy(alpha = 0.50f),
                startAngle = 250f - (t * 28f),
                sweepAngle = 64f,
                useCenter = false,
                topLeft = Offset(cx - innerBandR, cy - innerBandR),
                size = Size(innerBandR * 2f, innerBandR * 2f),
                style = Stroke(width = bandStroke * 0.55f, cap = StrokeCap.Butt)
            )

            // 7. Orbiting Delta Triangle Satellite Node (matching right-side pod in video)
            val podOrbitR = r * 0.86f
            val podAngleRad = (0.15f + sin(t * 0.45f) * 0.35f + if (snapshot.runState == JarvisRunState.THINKING) t * 0.8f else 0f)
            val podCx = cx + cos(podAngleRad) * podOrbitR
            val podCy = cy + sin(podAngleRad) * podOrbitR
            val podR = r * 0.175f

            drawCircle(
                color = Color.Black,
                radius = podR * 1.12f,
                center = Offset(podCx, podCy)
            )
            drawCircle(
                color = hudWhite.copy(alpha = 0.92f),
                radius = podR,
                center = Offset(podCx, podCy),
                style = Stroke(width = thinStroke * 1.4f)
            )
            drawCircle(
                color = hudSilver.copy(alpha = 0.55f),
                radius = podR * 0.78f,
                center = Offset(podCx, podCy),
                style = Stroke(width = thinStroke * 0.9f)
            )
            // Crisp white Triangle inside satellite pod
            val triR = podR * 0.48f
            deltaPath.reset()
            deltaPath.moveTo(podCx, podCy - triR)
            deltaPath.lineTo(podCx + triR * 0.88f, podCy + triR * 0.62f)
            deltaPath.lineTo(podCx - triR * 0.88f, podCy + triR * 0.62f)
            deltaPath.close()
            drawPath(
                path = deltaPath,
                color = hudWhite.copy(alpha = 0.96f)
            )

            // 8. Central Core Aperture + Twin Reactor Bars ("||")
            val coreOuterR = r * 0.37f
            drawCircle(
                color = Color.Black,
                radius = coreOuterR,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = hudWhite.copy(alpha = 0.96f),
                radius = coreOuterR,
                center = Offset(cx, cy),
                style = Stroke(width = (minDim * 0.0095f).coerceAtLeast(2f))
            )
            drawCircle(
                color = hudSilver.copy(alpha = 0.48f),
                radius = coreOuterR * 0.82f,
                center = Offset(cx, cy),
                style = Stroke(width = thinStroke)
            )

            // Twin vertical reactor pillars matching video center ("||")
            val barW = (coreOuterR * 0.16f).coerceAtLeast(3f)
            val barSpacing = coreOuterR * 0.24f
            val barPulse = 1f + audioLevel * 0.32f
            val barH = coreOuterR * (if (activeEmoji.isBlank()) 0.72f else 0.56f) * barPulse
            val barAlpha = if (activeEmoji.isBlank()) 0.96f else 0.24f
            val barCorner = CornerRadius(barW * 0.45f, barW * 0.45f)
            drawRoundRect(
                color = hudWhite.copy(alpha = barAlpha),
                topLeft = Offset(cx - barSpacing - barW * 0.5f, cy - barH * 0.5f),
                size = Size(barW, barH),
                cornerRadius = barCorner
            )
            drawRoundRect(
                color = hudWhite.copy(alpha = barAlpha),
                topLeft = Offset(cx + barSpacing - barW * 0.5f, cy - barH * 0.5f),
                size = Size(barW, barH),
                cornerRadius = barCorner
            )
        }

        // 9. Situation-aware centered Emoji inside core aperture
        if (activeEmoji.isNotBlank()) {
            AnimatedContent(
                targetState = activeEmoji,
                transitionSpec = {
                    fadeIn(animationSpec = tween(150)) togetherWith fadeOut(animationSpec = tween(150))
                },
                label = "orb_emoji"
            ) { emoji ->
                Text(
                    text = emoji,
                    fontSize = 32.sp,
                    modifier = Modifier.graphicsLayer {
                        val pulseScale = 1f + 0.06f * sin(timeSecState.floatValue * 4.2f)
                        scaleX = pulseScale
                        scaleY = pulseScale
                    }
                )
            }
        }
    }
}
