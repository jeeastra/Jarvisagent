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

    private var lastLayoutKey: String? = null

    private fun showOrUpdateOrb(settings: OverlaySettings, orb: OrbSnapshot) {
        mainHandler.post {
            try {
                val dm = context.resources.displayMetrics
                val density = dm.density
                val sizePx = (settings.sizeDp * density).toInt().coerceIn(84, 620)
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
                val layoutKey = "$sizePx|$targetX|$targetY|${settings.untouchable}|${settings.opacity}"

                // Critical: FLAG_NOT_TOUCHABLE ensures the floating orb never steals taps or blocks apps
                val existing = orbView
                if (existing == null) {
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
                    val created = JarvisFloatingOrbView(context).apply {
                        alpha = settings.opacity
                        updateState(settings, orb)
                    }
                    windowManager.addView(created, params)
                    orbView = created
                    lastLayoutKey = layoutKey
                } else {
                    existing.updateState(settings, orb)
                    if (lastLayoutKey != layoutKey) {
                        val flags = (if (settings.untouchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0) or
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        val params = (existing.layoutParams as? WindowManager.LayoutParams) ?: WindowManager.LayoutParams(
                            sizePx,
                            sizePx,
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            else
                                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                            flags,
                            PixelFormat.TRANSLUCENT
                        )
                        params.width = sizePx
                        params.height = sizePx
                        params.flags = flags
                        params.gravity = Gravity.TOP or Gravity.START
                        params.x = targetX
                        params.y = targetY
                        existing.alpha = settings.opacity
                        windowManager.updateViewLayout(existing, params)
                        lastLayoutKey = layoutKey
                    }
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
            lastLayoutKey = null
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

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val backingPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val arcRect = RectF()
    private val barRect = RectF()
    private val deltaPath = android.graphics.Path()

    private var cachedWidth = -1
    private var cachedHeight = -1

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

        val audioLevel = OrbStateBus.latestAudioLevel
        val speedMul = settings.pulseSpeed * when (snapshot.runState) {
            JarvisRunState.IDLE -> 0.65f
            JarvisRunState.THINKING -> 2.3f
            JarvisRunState.SPEAKING -> 1.65f + audioLevel * 1.1f
            JarvisRunState.TRAINING -> 1.85f
            JarvisRunState.EXECUTING -> 2.0f
            else -> 1.15f
        }
        val t = elapsedSec * speedMul
        val breathe = 1f + 0.025f * sin(t * 2.0f) + audioLevel * 0.06f
        val r = minDim * 0.35f * breathe

        val hudWhite = if (snapshot.runState == JarvisRunState.ERROR) {
            Color.rgb(255, 82, 82)
        } else {
            shiftHueArgb(Color.WHITE, settings.hueDegrees)
        }
        val hudSilver = if (snapshot.runState == JarvisRunState.ERROR) {
            Color.rgb(184, 92, 92)
        } else {
            shiftHueArgb(Color.rgb(168, 176, 188), settings.hueDegrees)
        }

        if (cachedWidth != width || cachedHeight != height) {
            cachedWidth = width
            cachedHeight = height
            val baseR = minDim * 0.36f
            backingPaint.shader = RadialGradient(
                cx, cy, baseR * 1.38f,
                intArrayOf(
                    Color.argb(230, 0, 0, 0),
                    Color.argb(185, 0, 0, 0),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0.55f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Pure black backing disc so crisp white HUD stays sharp over white/light apps
        canvas.drawCircle(cx, cy, r * 1.36f, backingPaint)

        val thinStroke = (minDim * 0.008f).coerceAtLeast(1.1f)

        // 1. Outer perimeter telemetry ring & ticks
        val outerR = r * 1.24f
        strokePaint.strokeWidth = thinStroke
        strokePaint.color = withAlpha(hudSilver, 115)
        canvas.drawCircle(cx, cy, outerR, strokePaint)

        val tickRot = t * 0.14f
        for (i in 0 until 24) {
            val a = (i / 24f) * (2f * PI.toFloat()) + tickRot
            val isMajor = i % 6 == 0
            val inR = outerR * (if (isMajor) 0.93f else 0.96f)
            val cosA = cos(a)
            val sinA = sin(a)
            strokePaint.strokeWidth = if (isMajor) thinStroke * 1.4f else thinStroke * 0.85f
            strokePaint.color = withAlpha(hudWhite, if (isMajor) 215 else 110)
            canvas.drawLine(cx + cosA * inR, cy + sinA * inR, cx + cosA * outerR, cy + sinA * outerR, strokePaint)
        }

        // 2. Segmented radial power block arc (12 blocks)
        val blockCount = 12
        val blockRingR = r * 1.02f
        val blockThick = (minDim * 0.042f).coerceAtLeast(3f)
        val blockStartBase = -140f + t * 18f
        val blockSweepDeg = (124f / blockCount) * 0.62f
        arcRect.set(cx - blockRingR, cy - blockRingR, cx + blockRingR, cy + blockRingR)
        for (i in 0 until blockCount) {
            val deg = blockStartBase + i * (124f / blockCount)
            val wave = 0.55f + 0.45f * sin(t * 3.8f + i * 0.65f)
            val alpha = (145 + (105 * wave)).toInt().coerceIn(90, 250)
            strokePaint.strokeWidth = blockThick * (0.75f + 0.28f * wave)
            strokePaint.color = withAlpha(hudWhite, alpha)
            canvas.drawArc(arcRect, deg, blockSweepDeg, false, strokePaint)
        }

        // 3. Counter-rotating solid tactical arcs
        val midArcR = r * 0.84f
        arcRect.set(cx - midArcR, cy - midArcR, cx + midArcR, cy + midArcR)
        val rotDeg = (t * 24f) % 360f
        strokePaint.strokeWidth = (minDim * 0.032f).coerceAtLeast(2.2f)
        strokePaint.color = withAlpha(hudWhite, 235)
        canvas.drawArc(arcRect, 35f + rotDeg, 84f, false, strokePaint)
        strokePaint.strokeWidth = (minDim * 0.022f).coerceAtLeast(1.6f)
        strokePaint.color = withAlpha(hudSilver, 185)
        canvas.drawArc(arcRect, 155f + rotDeg, 48f, false, strokePaint)

        // Inner counter-rotating band
        val innerBandR = r * 0.62f
        arcRect.set(cx - innerBandR, cy - innerBandR, cx + innerBandR, cy + innerBandR)
        strokePaint.strokeWidth = (minDim * 0.036f).coerceAtLeast(2.5f)
        strokePaint.color = withAlpha(hudWhite, 220)
        canvas.drawArc(arcRect, 105f - t * 30f, 110f, false, strokePaint)

        // 4. Orbiting Delta Triangle Satellite Node
        val podOrbitR = r * 0.86f
        val podAngle = 0.15f + sin(t * 0.45f) * 0.35f + if (snapshot.runState == JarvisRunState.THINKING) t * 0.8f else 0f
        val podCx = cx + cos(podAngle) * podOrbitR
        val podCy = cy + sin(podAngle) * podOrbitR
        val podR = r * 0.18f

        fillPaint.color = Color.BLACK
        canvas.drawCircle(podCx, podCy, podR * 1.12f, fillPaint)
        strokePaint.strokeWidth = thinStroke * 1.3f
        strokePaint.color = withAlpha(hudWhite, 235)
        canvas.drawCircle(podCx, podCy, podR, strokePaint)

        val triR = podR * 0.48f
        deltaPath.reset()
        deltaPath.moveTo(podCx, podCy - triR)
        deltaPath.lineTo(podCx + triR * 0.88f, podCy + triR * 0.62f)
        deltaPath.lineTo(podCx - triR * 0.88f, podCy + triR * 0.62f)
        deltaPath.close()
        fillPaint.color = withAlpha(hudWhite, 245)
        canvas.drawPath(deltaPath, fillPaint)

        // 5. Central Core Aperture + Twin Vertical Bars ("||")
        val coreR = r * 0.38f
        fillPaint.color = Color.BLACK
        canvas.drawCircle(cx, cy, coreR, fillPaint)
        strokePaint.strokeWidth = (minDim * 0.018f).coerceAtLeast(1.8f)
        strokePaint.color = withAlpha(hudWhite, 245)
        canvas.drawCircle(cx, cy, coreR, strokePaint)

        val emoji = if (settings.showEmoji) {
            snapshot.customEmojiOverride ?: if (flipAlt && snapshot.situation.secondaryEmoji != null) {
                snapshot.situation.secondaryEmoji!!
            } else {
                snapshot.situation.primaryEmoji
            }
        } else ""

        val barW = (coreR * 0.17f).coerceAtLeast(2f)
        val barSpacing = coreR * 0.24f
        val barH = coreR * (if (emoji.isBlank()) 0.72f else 0.54f) * (1f + audioLevel * 0.3f)
        fillPaint.color = withAlpha(hudWhite, if (emoji.isBlank()) 245 else 64)
        barRect.set(cx - barSpacing - barW * 0.5f, cy - barH * 0.5f, cx - barSpacing + barW * 0.5f, cy + barH * 0.5f)
        canvas.drawRoundRect(barRect, barW * 0.45f, barW * 0.45f, fillPaint)
        barRect.set(cx + barSpacing - barW * 0.5f, cy - barH * 0.5f, cx + barSpacing + barW * 0.5f, cy + barH * 0.5f)
        canvas.drawRoundRect(barRect, barW * 0.45f, barW * 0.45f, fillPaint)

        // 6. Centered situation-aware expression / action emoji
        if (emoji.isNotBlank()) {
            val pulse = 1f + 0.07f * sin(elapsedSec * 4.5f)
            emojiPaint.textSize = r * 0.58f * settings.emojiScale * pulse
            val fm = emojiPaint.fontMetrics
            val textY = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(emoji, cx, textY, emojiPaint)
        }

        postInvalidateDelayed(33L)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun shiftHueArgb(color: Int, hueShift: Float): Int {
        if (kotlin.math.abs(hueShift) < 0.5f) return color
        val hsv = floatArrayOf(0f, 0.85f, 1f)
        hsv[0] = ((28f + hueShift) % 360f + 360f) % 360f
        return Color.HSVToColor(Color.alpha(color), hsv)
    }
}
