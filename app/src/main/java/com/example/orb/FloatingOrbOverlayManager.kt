package com.example.orb

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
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

/**
 * System-wide untouchable rounded-corner square floating overlay using TYPE_APPLICATION_OVERLAY.
 * Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so touches pass completely through
 * to any underlying app without obstructing operation.
 * Renders via the exact same SaimEyesRenderer used in the main app Home screen.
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
                val sizePx = (settings.sizeDp * density).toInt().coerceIn(96, 640)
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
    private val startNs = System.nanoTime()
    private var running = true
    private val renderer = SaimEyesRenderer()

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

        val elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000f
        renderer.draw(
            canvas = canvas,
            width = width.toFloat(),
            height = height.toFloat(),
            timeSec = elapsedSec,
            snapshot = snapshot,
            audioLevel = OrbStateBus.latestAudioLevel,
            pulseSpeed = settings.pulseSpeed,
            isOverlay = true
        )
        postInvalidateOnAnimation()
    }
}
