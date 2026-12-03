package com.example.orb

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * System-wide untouchable floating orb overlay using TYPE_APPLICATION_OVERLAY.
 * Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so touches pass completely through
 * to any underlying app without obstructing operation.
 */
class FloatingOrbOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var orbView: JarvisFloatingOrbView? = null
    private var keepAliveView: View? = null
    private var observeJob: Job? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun startObserving() {
        if (observeJob != null) return
        observeJob = scope.launch {
            combine(OrbStateBus.overlaySettings, OrbStateBus.state) { settings, orb ->
                settings to orb
            }.collect { (settings, orb) ->
                if (settings.enabled && canDrawOverlays()) {
                    showOrUpdateOrb(settings, orb)
                } else {
                    removeOrb()
                }
            }
        }
        ensureKeepAlivePixel()
    }

    fun stop() {
        observeJob?.cancel()
        observeJob = null
        removeOrb()
        removeKeepAlivePixel()
    }

    private fun ensureKeepAlivePixel() {
        if (!canDrawOverlays() || keepAliveView != null) return
        try {
            val view = View(context).apply { alpha = 0.01f }
            val params = WindowManager.LayoutParams(
                1,
                1,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            windowManager.addView(view, params)
            keepAliveView = view
        } catch (_: Exception) {
        }
    }

    private fun removeKeepAlivePixel() {
        keepAliveView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        keepAliveView = null
    }

    private fun showOrUpdateOrb(settings: OverlaySettings, orb: OrbSnapshot) {
        mainHandler.post {
            try {
                val density = context.resources.displayMetrics.density
                val sizePx = (settings.sizeDp * density).toInt().coerceIn(84, 620)
                val dm = context.resources.displayMetrics
                val screenW = dm.widthPixels
                val screenH = dm.heightPixels

                val (fx, fy) = when (settings.positionPreset) {
                    "TOP_LEFT" -> 0.04f to 0.08f
                    "TOP_CENTER" -> 0.50f - (sizePx.toFloat() / screenW / 2f) to 0.06f
                    "TOP_RIGHT" -> 0.96f - (sizePx.toFloat() / screenW) to 0.08f
                    "CENTER_RIGHT" -> 0.96f - (sizePx.toFloat() / screenW) to 0.45f
                    "BOTTOM_LEFT" -> 0.04f to 0.80f
                    "BOTTOM_RIGHT" -> 0.96f - (sizePx.toFloat() / screenW) to 0.80f
                    else -> settings.offsetXFraction to settings.offsetYFraction
                }

                val targetX = (fx * (screenW - sizePx)).toInt().coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
                val targetY = (fy * (screenH - sizePx)).toInt().coerceIn(0, (screenH - sizePx).coerceAtLeast(0))

                // Critical: FLAG_NOT_TOUCHABLE ensures the floating orb never steals taps or blocks apps
                val flags = (if (settings.untouchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0) or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

                val params = WindowManager.LayoutParams(
                    sizePx,
                    sizePx,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    else
                        @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                    flags,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = targetX
                    y = targetY
                }

                val existing = orbView
                if (existing == null) {
                    val created = JarvisFloatingOrbView(context).apply {
                        alpha = settings.opacity
                        updateState(settings, orb)
                    }
                    windowManager.addView(created, params)
                    orbView = created
                } else {
                    existing.alpha = settings.opacity
                    existing.updateState(settings, orb)
                    windowManager.updateViewLayout(existing, params)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun removeOrb() {
        mainHandler.post {
            orbView?.let {
                try {
                    it.stopAnimation()
                    windowManager.removeView(it)
                } catch (_: Exception) {
                }
            }
            orbView = null
        }
    }
}

private class JarvisFloatingOrbView(context: Context) : View(context) {
    private var settings = OverlaySettings()
    private var snapshot = OrbSnapshot()
    private var startNs = System.nanoTime()
    private var lastFlipCheckMs = 0L
    private var flipAlt = false
    private var running = true

    private val additivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val arcRect = RectF()

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun updateState(newSettings: OverlaySettings, newSnapshot: OrbSnapshot) {
        settings = newSettings
        snapshot = newSnapshot
    }

    fun stopAnimation() {
        running = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!running) return

        val nowNs = System.nanoTime()
        val elapsedSec = (nowNs - startNs) / 1_000_000_000f
        val nowMs = System.currentTimeMillis()
        if (snapshot.situation.secondaryEmoji != null && nowMs - lastFlipCheckMs > 700L) {
            lastFlipCheckMs = nowMs
            flipAlt = !flipAlt
        } else if (snapshot.situation.secondaryEmoji == null) {
            flipAlt = false
        }

        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val minDim = min(w, h)

        val speedMul = settings.pulseSpeed * when (snapshot.runState) {
            JarvisRunState.IDLE -> 0.7f
            JarvisRunState.THINKING -> 2.1f
            JarvisRunState.SPEAKING -> 1.6f + snapshot.audioLevel
            JarvisRunState.TRAINING -> 1.8f
            JarvisRunState.EXECUTING -> 1.9f
            else -> 1.1f
        }
        val t = elapsedSec * speedMul
        val breathe = 1f + 0.05f * sin(t * 2.4f) + snapshot.audioLevel * 0.1f
        val r = minDim * 0.34f * breathe

        val accentInt = shiftHueArgb(
            if (snapshot.runState == JarvisRunState.ERROR) Color.rgb(255, 77, 77)
            else Color.rgb(255, 140, 26),
            settings.hueDegrees
        )
        val warmInt = shiftHueArgb(Color.rgb(255, 185, 85), settings.hueDegrees)

        // Subtle dark backing disc so floating orb + emoji stays legible on white apps
        corePaint.shader = RadialGradient(
            cx, cy, r * 1.35f,
            intArrayOf(
                Color.argb(175, 5, 6, 10),
                Color.argb(110, 5, 6, 10),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 1.35f, corePaint)

        // Radial rays (24 crisp rays for overlay)
        linePaint.strokeWidth = (minDim * 0.012f).coerceAtLeast(1.4f)
        for (i in 0 until 24) {
            val a = (i / 24f) * (2f * PI.toFloat()) + t * 0.25f
            val len = r * (0.68f + 0.32f * (0.5f + 0.5f * sin(t * 2.8f + i * 1.1f)))
            linePaint.color = withAlpha(accentInt, 145)
            canvas.drawLine(
                cx + cos(a) * r * 0.3f,
                cy + sin(a) * r * 0.3f,
                cx + cos(a) * len,
                cy + sin(a) * len,
                linePaint
            )
        }

        // Wireframe icosphere (64 points)
        val rotY = t * 0.6f
        val rotX = t * 0.34f
        val cosY = cos(rotY)
        val sinY = sin(rotY)
        val cosX = cos(rotX)
        val sinX = sin(rotX)
        val sphereR = r * 0.65f
        val pts = OrbGeometry.fibonacciPoints.map { p ->
            val x1 = p.x * cosY - p.z * sinY
            val z1 = p.x * sinY + p.z * cosY
            val y2 = p.y * cosX - z1 * sinX
            val z2 = p.y * sinX + z1 * cosX
            Triple(cx + x1 * sphereR, cy + y2 * sphereR, ((z2 + 1.5f) / 2.5f).coerceIn(0.2f, 1f))
        }
        linePaint.strokeWidth = (minDim * 0.008f).coerceAtLeast(1f)
        for ((ia, ib) in OrbGeometry.edges) {
            val a = pts[ia]
            val b = pts[ib]
            linePaint.color = withAlpha(warmInt, (60 + ((a.third + b.third) * 65)).toInt().coerceIn(40, 210))
            canvas.drawLine(a.first, a.second, b.first, b.second, linePaint)
        }

        // 3 Rotating outer arcs
        for (arcIdx in 0 until 3) {
            val arcR = r * (0.80f + arcIdx * 0.14f)
            val dir = if (arcIdx % 2 == 0) 1f else -1f
            val startDeg = ((t * (35f + arcIdx * 16f) * dir) + arcIdx * 105f) % 360f
            linePaint.strokeWidth = (minDim * (0.024f - arcIdx * 0.004f)).coerceAtLeast(2f)
            linePaint.color = withAlpha(accentInt, 195 - arcIdx * 35)
            arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            canvas.drawArc(arcRect, startDeg, 95f, false, linePaint)
        }

        // Orbiting spark particles (every 3rd particle for super smooth overlay)
        for (idx in OrbGeometry.particles.indices step 3) {
            val pt = OrbGeometry.particles[idx]
            val a = pt.angle + t * pt.speed
            val orbitR = r * pt.radiusMul
            val px = cx + cos(a) * orbitR
            val py = cy + sin(a) * orbitR * cos(pt.tilt)
            additivePaint.color = withAlpha(warmInt, (pt.alpha * 220).toInt().coerceIn(50, 230))
            canvas.drawCircle(px, py, (minDim * 0.012f).coerceAtLeast(1.4f), additivePaint)
        }

        // Solar core glow
        corePaint.shader = RadialGradient(
            cx, cy, r * 0.45f,
            intArrayOf(Color.WHITE, withAlpha(warmInt, 230), withAlpha(accentInt, 130), Color.TRANSPARENT),
            floatArrayOf(0f, 0.3f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 0.45f, corePaint)

        // Centered situation-aware expression / action emoji
        if (settings.showEmoji) {
            val emoji = snapshot.customEmojiOverride ?: if (flipAlt && snapshot.situation.secondaryEmoji != null) {
                snapshot.situation.secondaryEmoji!!
            } else {
                snapshot.situation.primaryEmoji
            }
            if (emoji.isNotBlank()) {
                val pulse = 1f + 0.07f * sin(elapsedSec * 4.5f)
                emojiPaint.textSize = r * 0.68f * settings.emojiScale * pulse
                val fm = emojiPaint.fontMetrics
                val textY = cy - (fm.ascent + fm.descent) / 2f
                canvas.drawText(emoji, cx, textY, emojiPaint)
            }
        }

        postInvalidateOnAnimation()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun shiftHueArgb(color: Int, hueShift: Float): Int {
        if (kotlin.math.abs(hueShift) < 0.5f) return color
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = ((hsv[0] + hueShift) % 360f + 360f) % 360f
        return Color.HSVToColor(Color.alpha(color), hsv)
    }
}
