package com.example.orb

import android.graphics.Paint
import android.graphics.Typeface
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import com.example.ui.theme.hueShiftColor
import kotlin.math.PI
import kotlin.math.acos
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
        val n = 42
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

    val edges: List<Pair<Int, Int>> by lazy {
        val pts = fibonacciPoints
        val list = mutableListOf<Pair<Int, Int>>()
        for (i in pts.indices) {
            for (j in i + 1 until pts.size) {
                val dx = pts[i].x - pts[j].x
                val dy = pts[i].y - pts[j].y
                val dz = pts[i].z - pts[j].z
                val distSq = dx * dx + dy * dy + dz * dz
                if (distSq < 0.27f) {
                    list.add(i to j)
                }
            }
        }
        list
    }

    val particles: List<OrbitParticle> by lazy {
        val rng = Random(4219)
        List(64) {
            OrbitParticle(
                angle = rng.nextFloat() * (2f * PI.toFloat()),
                radiusMul = 0.72f + rng.nextFloat() * 0.44f,
                speed = (0.25f + rng.nextFloat() * 0.85f) * if (rng.nextBoolean()) 1f else -1f,
                tilt = (rng.nextFloat() - 0.5f) * 1.15f,
                phase = rng.nextFloat() * 6.28f,
                size = 1.3f + rng.nextFloat() * 2.2f,
                alpha = 0.32f + rng.nextFloat() * 0.58f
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
    // Keep timeSec in a state object read ONLY inside Canvas/graphicsLayer so Compose never recomposes 30-60x/sec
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
                    // ~30fps smooth pacing cuts emulator & GPU load in half while staying fluid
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
        JarvisRunState.WAKE -> 1.9f
        JarvisRunState.LISTENING -> 0.9f
        JarvisRunState.THINKING -> 2.1f
        JarvisRunState.SPEAKING -> 1.5f
        JarvisRunState.TRAINING -> 1.7f
        JarvisRunState.EXECUTING -> 1.85f
        JarvisRunState.ERROR -> 1.3f
    }

    val baseAccent = remember(snapshot.hueDegrees, snapshot.runState) {
        val raw = when (snapshot.runState) {
            JarvisRunState.ERROR -> Color(0xFFFF4D4D)
            JarvisRunState.TRAINING -> Color(0xFFFFA726)
            else -> Color(0xFFFF8C1A)
        }
        hueShiftColor(raw, snapshot.hueDegrees)
    }
    val brightCore = remember(snapshot.hueDegrees) {
        hueShiftColor(Color(0xFFFFF4D2), snapshot.hueDegrees * 0.25f)
    }
    val warmGlow = remember(snapshot.hueDegrees, snapshot.runState) {
        val raw = if (snapshot.runState == JarvisRunState.ERROR) Color(0xFFFF7A59) else Color(0xFFFFB347)
        hueShiftColor(raw, snapshot.hueDegrees)
    }

    // Reusable projection scratch buffers (zero per-frame allocations)
    val projX = remember { FloatArray(OrbGeometry.fibonacciPoints.size) }
    val projY = remember { FloatArray(OrbGeometry.fibonacciPoints.size) }
    val projDepth = remember { FloatArray(OrbGeometry.fibonacciPoints.size) }

    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .semantics { contentDescription = "Jarvis Orb ${snapshot.runState.label}" }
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
            val baseRadius = minDim * 0.34f
            val effectiveSpeedMul = if (snapshot.runState == JarvisRunState.SPEAKING) speedMul + audioLevel * 1.1f else speedMul
            val t = timeSec * effectiveSpeedMul

            val breathe = when (snapshot.runState) {
                JarvisRunState.IDLE -> 1f + 0.03f * sin(timeSec * 1.8f)
                JarvisRunState.LISTENING -> 1f + 0.05f * sin(timeSec * 3.2f) + audioLevel * 0.08f
                JarvisRunState.THINKING -> 1f + 0.07f * sin(timeSec * 6.5f)
                JarvisRunState.SPEAKING -> 1f + 0.04f * sin(timeSec * 5f) + audioLevel * 0.16f
                JarvisRunState.TRAINING -> 1f + 0.06f * sin(timeSec * 4.5f)
                else -> 1f + 0.05f * sin(timeSec * 4.2f)
            }
            val r = baseRadius * breathe

            // 1. Lightweight layered ambient outer glow (no per-frame gradient allocations)
            drawCircle(
                color = baseAccent.copy(alpha = 0.09f),
                radius = r * 1.68f,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = baseAccent.copy(alpha = 0.14f),
                radius = r * 1.18f,
                center = Offset(cx, cy)
            )

            // 2. 18 crisp radial audio-reactive rays (zero Brush allocations)
            val rayCount = 18
            val rayBaseAmp = when (snapshot.runState) {
                JarvisRunState.SPEAKING -> 0.28f + audioLevel * 0.55f
                JarvisRunState.THINKING -> 0.35f + 0.15f * sin(t * 2f)
                JarvisRunState.LISTENING -> 0.22f + audioLevel * 0.38f
                JarvisRunState.TRAINING -> 0.30f
                else -> 0.16f
            }
            val rayStroke = (minDim * 0.0048f).coerceAtLeast(1.5f)
            val rayColor = brightCore.copy(alpha = 0.48f)
            for (i in 0 until rayCount) {
                val angle = (i.toFloat() / rayCount) * (2f * PI.toFloat()) + t * 0.18f
                val cosA = cos(angle)
                val sinA = sin(angle)
                val pulse = 0.5f + 0.5f * sin(t * 2.7f + i * 1.3f)
                val innerR = r * 0.28f
                val outerR = r * (0.72f + rayBaseAmp * pulse)
                drawLine(
                    color = rayColor,
                    start = Offset(cx + cosA * innerR, cy + sinA * innerR),
                    end = Offset(cx + cosA * outerR, cy + sinA * outerR),
                    strokeWidth = rayStroke,
                    cap = StrokeCap.Round
                )
            }

            // 3. Rotating 42-point Fibonacci wireframe icosphere (zero allocations)
            val rotY = t * 0.55f
            val rotX = t * 0.31f
            val cosY = cos(rotY)
            val sinY = sin(rotY)
            val cosX = cos(rotX)
            val sinX = sin(rotX)
            val sphereR = r * 0.66f
            val pts = OrbGeometry.fibonacciPoints
            for (i in pts.indices) {
                val p = pts[i]
                val x1 = p.x * cosY - p.z * sinY
                val z1 = p.x * sinY + p.z * cosY
                val y2 = p.y * cosX - z1 * sinX
                val z2 = p.y * sinX + z1 * cosX
                projX[i] = cx + x1 * sphereR
                projY[i] = cy + y2 * sphereR
                projDepth[i] = ((z2 + 1.5f) / 2.5f).coerceIn(0.15f, 1f)
            }

            val wireStroke = (minDim * 0.0032f).coerceAtLeast(1.1f)
            for ((aIdx, bIdx) in OrbGeometry.edges) {
                val avgDepth = ((projDepth[aIdx] + projDepth[bIdx]) * 0.5f).coerceIn(0.15f, 1f)
                drawLine(
                    color = warmGlow.copy(alpha = 0.20f + avgDepth * 0.45f),
                    start = Offset(projX[aIdx], projY[aIdx]),
                    end = Offset(projX[bIdx], projY[bIdx]),
                    strokeWidth = wireStroke
                )
            }

            // 4. 5 thick rotating segmented arcs + thin outer orbital rings
            for (arcIdx in 0 until 5) {
                val arcR = r * (0.76f + arcIdx * 0.105f)
                val dir = if (arcIdx % 2 == 0) 1f else -1f
                val startDeg = ((t * (28f + arcIdx * 11f) * dir) + arcIdx * 67f) % 360f
                val sweepDeg = 72f + (arcIdx % 3) * 34f
                val arcStroke = (minDim * (0.011f - arcIdx * 0.0012f)).coerceAtLeast(2f)

                drawArc(
                    color = baseAccent.copy(alpha = 0.78f - arcIdx * 0.09f),
                    startAngle = startDeg,
                    sweepAngle = sweepDeg,
                    useCenter = false,
                    topLeft = Offset(cx - arcR, cy - arcR),
                    size = Size(arcR * 2f, arcR * 2f),
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round)
                )

                drawCircle(
                    color = warmGlow.copy(alpha = 0.24f - arcIdx * 0.025f),
                    radius = arcR * 1.03f,
                    center = Offset(cx, cy),
                    style = Stroke(width = (minDim * 0.0022f).coerceAtLeast(1f))
                )
            }

            // 5. 110 orbiting energy particles
            val ptScale = (minDim / 420f).coerceIn(0.6f, 1.5f)
            for (pt in OrbGeometry.particles) {
                val a = pt.angle + t * pt.speed
                val orbitR = r * pt.radiusMul * (1f + 0.05f * sin(t * 2f + pt.phase))
                val px = cx + cos(a) * orbitR
                val py = cy + sin(a) * orbitR * cos(pt.tilt) + cos(a + pt.phase) * orbitR * 0.14f * sin(pt.tilt)
                drawCircle(
                    color = warmGlow.copy(alpha = pt.alpha),
                    radius = pt.size * ptScale,
                    center = Offset(px, py)
                )
            }

            // 6. Glowing white-gold solar core (layered discs, zero per-frame gradient allocation)
            drawCircle(
                color = baseAccent.copy(alpha = 0.42f),
                radius = r * 0.42f,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = brightCore.copy(alpha = 0.78f),
                radius = r * 0.28f,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.92f),
                radius = r * 0.16f,
                center = Offset(cx, cy)
            )
        }

        // 7. Situation-aware centered Emoji with 150ms cross-fade & gentle pulse inside graphicsLayer (no recomposition)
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
                    fontSize = 36.sp,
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
