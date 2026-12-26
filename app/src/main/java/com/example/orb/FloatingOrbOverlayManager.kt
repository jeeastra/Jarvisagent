package com.example.orb

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * System-wide untouchable rounded-corner square floating overlay using TYPE_APPLICATION_OVERLAY.
 * Uses a hardware-accelerated TextureView rendered on a dedicated RenderThread + Choreographer
 * so main-thread spikes (SpeechRecognizer, Accessibility, Compose UI) never stutter or freeze it.
 * Also drives the pass-through Air Cursor reticle when touchless hand tracking is active.
 */
class FloatingOrbOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var orbView: JarvisFloatingOrbView? = null
    private var cursorView: FloatingCursorView? = null
    private var observeJob: Job? = null
    private var cursorObserveJob: Job? = null

    private var lastSizePx = -1
    private var lastTargetX = Int.MIN_VALUE
    private var lastTargetY = Int.MIN_VALUE
    private var lastFlags = 0
    private var lastOpacity = -1f

    private var lastCursorX = Int.MIN_VALUE
    private var lastCursorY = Int.MIN_VALUE
    private var cursorTargetPxX = 0f
    private var cursorTargetPxY = 0f
    private var cursorRenderedPxX = 0f
    private var cursorRenderedPxY = 0f
    private var cursorHasRendered = false
    private var cursorAnimRunning = false
    private var lastCursorFrameNs = 0L

    private val cursorFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val view = cursorView
            if (!cursorAnimRunning || view == null || !view.isAttachedToWindow) {
                cursorAnimRunning = false
                lastCursorFrameNs = 0L
                return
            }
            val dtSec = if (lastCursorFrameNs == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastCursorFrameNs).coerceIn(1_000_000L, 50_000_000L)) / 1_000_000_000f
            }
            lastCursorFrameNs = frameTimeNanos

            val dx = cursorTargetPxX - cursorRenderedPxX
            val dy = cursorTargetPxY - cursorRenderedPxY
            val distSq = dx * dx + dy * dy

            if (distSq < 0.25f) {
                cursorRenderedPxX = cursorTargetPxX
                cursorRenderedPxY = cursorTargetPxY
                applyCursorWindowPosition(view, cursorRenderedPxX.toInt(), cursorRenderedPxY.toInt())
                cursorAnimRunning = false
                lastCursorFrameNs = 0L
                return
            }

            // Frame-rate independent exponential easing (~28 rad/s = crisp yet silky-smooth glide)
            val blend = (1.0 - kotlin.math.exp(-28.0 * dtSec)).toFloat().coerceIn(0.18f, 0.92f)
            cursorRenderedPxX += dx * blend
            cursorRenderedPxY += dy * blend
            applyCursorWindowPosition(view, cursorRenderedPxX.toInt(), cursorRenderedPxY.toInt())

            if (cursorAnimRunning) {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun startObserving() {
        if (observeJob == null) {
            observeJob = scope.launch {
                combine(OrbStateBus.overlaySettings, OrbStateBus.state) { settings, orb ->
                    settings to orb
                }.collect { (settings, orb) ->
                    val canDraw = canDrawOverlays()
                    if (settings.enabled && canDraw) {
                        showOrUpdateOrb(settings, orb)
                    } else {
                        removeOrb()
                    }
                }
            }
        }
        if (cursorObserveJob == null) {
            cursorObserveJob = scope.launch {
                OrbStateBus.cursorState.collect { cursor ->
                    if (cursor.visible && canDrawOverlays()) {
                        showOrUpdateCursor(cursor)
                    } else {
                        removeCursor()
                    }
                }
            }
        }
    }

    fun stop() {
        observeJob?.cancel()
        observeJob = null
        cursorObserveJob?.cancel()
        cursorObserveJob = null
        removeOrb()
        removeCursor()
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    private fun getFullScreenSizePx(): Pair<Int, Int> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
            val realMetrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.getRealMetrics(realMetrics)
            if (realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
                realMetrics.widthPixels to realMetrics.heightPixels
            } else {
                val dm = context.resources.displayMetrics
                dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
            }
        } catch (_: Exception) {
            val dm = context.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun applyCursorWindowPosition(view: FloatingCursorView, pxX: Int, pxY: Int) {
        if (lastCursorX == pxX && lastCursorY == pxY) return
        val params = (view.layoutParams as? WindowManager.LayoutParams) ?: return
        params.x = pxX
        params.y = pxY
        runCatching { windowManager.updateViewLayout(view, params) }
        lastCursorX = pxX
        lastCursorY = pxY
    }

    private fun showOrUpdateCursor(cursor: GestureCursorSnapshot) {
        runOnMain {
            try {
                val dm = context.resources.displayMetrics
                val density = dm.density
                val sizePx = (44f * density).toInt().coerceIn(64, 180)
                val (screenW, screenH) = getFullScreenSizePx()
                val maxW = (screenW - sizePx).coerceAtLeast(0)
                val maxH = (screenH - sizePx).coerceAtLeast(0)
                val targetX = (cursor.cursorX * screenW - sizePx / 2f).coerceIn(0f, maxW.toFloat())
                val targetY = (cursor.cursorY * screenH - sizePx / 2f).coerceIn(0f, maxH.toFloat())

                val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

                val existing = cursorView
                if (existing == null) {
                    val initX = targetX.toInt()
                    val initY = targetY.toInt()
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
                        x = initX
                        y = initY
                    }
                    val created = FloatingCursorView(context).apply {
                        updateVisualState(cursor.unlocked, cursor.isPinching)
                    }
                    windowManager.addView(created, params)
                    cursorView = created
                    cursorTargetPxX = targetX
                    cursorTargetPxY = targetY
                    cursorRenderedPxX = targetX
                    cursorRenderedPxY = targetY
                    cursorHasRendered = true
                    lastCursorX = initX
                    lastCursorY = initY
                } else {
                    existing.updateVisualState(cursor.unlocked, cursor.isPinching)
                    cursorTargetPxX = targetX
                    cursorTargetPxY = targetY
                    if (!cursorHasRendered) {
                        cursorRenderedPxX = targetX
                        cursorRenderedPxY = targetY
                        cursorHasRendered = true
                        applyCursorWindowPosition(existing, targetX.toInt(), targetY.toInt())
                    } else if (!cursorAnimRunning) {
                        cursorAnimRunning = true
                        lastCursorFrameNs = 0L
                        Choreographer.getInstance().postFrameCallback(cursorFrameCallback)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun removeCursor() {
        runOnMain {
            cursorAnimRunning = false
            lastCursorFrameNs = 0L
            runCatching { Choreographer.getInstance().removeFrameCallback(cursorFrameCallback) }
            cursorView?.let {
                runCatching { windowManager.removeView(it) }
            }
            cursorView = null
            cursorHasRendered = false
            lastCursorX = Int.MIN_VALUE
            lastCursorY = Int.MIN_VALUE
        }
    }

    private fun showOrUpdateOrb(settings: OverlaySettings, orb: OrbSnapshot) {
        // Fast path: if view is already attached and state-only update occurred, update lock-free immediately
        val currentView = orbView
        if (currentView != null) {
            currentView.updateState(settings, orb)
        }

        runOnMain {
            try {
                val dm = context.resources.displayMetrics
                val density = dm.density
                val sizePx = (settings.sizeDp * density).toInt().coerceIn(96, 640)
                val screenW = dm.widthPixels.coerceAtLeast(sizePx)
                val screenH = dm.heightPixels.coerceAtLeast(sizePx)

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
                // Always enforce FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE so touches safely pass through
                val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

                val existing = orbView
                if (existing == null) {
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
                    lastSizePx = sizePx
                    lastTargetX = targetX
                    lastTargetY = targetY
                    lastFlags = flags
                    lastOpacity = settings.opacity
                } else {
                    existing.updateState(settings, orb)
                    val layoutChanged = lastSizePx != sizePx ||
                        lastTargetX != targetX ||
                        lastTargetY != targetY ||
                        lastFlags != flags
                    if (lastOpacity != settings.opacity) {
                        existing.alpha = settings.opacity
                        lastOpacity = settings.opacity
                    }
                    if (layoutChanged) {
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
                        windowManager.updateViewLayout(existing, params)
                        lastSizePx = sizePx
                        lastTargetX = targetX
                        lastTargetY = targetY
                        lastFlags = flags
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun removeOrb() {
        runOnMain {
            orbView?.let {
                try {
                    it.stopAnimation()
                    windowManager.removeView(it)
                } catch (_: Exception) {
                }
            }
            orbView = null
            lastSizePx = -1
            lastTargetX = Int.MIN_VALUE
            lastTargetY = Int.MIN_VALUE
            lastFlags = 0
            lastOpacity = -1f
        }
    }
}

private class FloatingCursorView(context: Context) : View(context) {
    private var unlocked: Boolean = true
    private var pinching: Boolean = false

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun updateVisualState(isUnlocked: Boolean, isPinching: Boolean) {
        if (unlocked != isUnlocked || pinching != isPinching) {
            unlocked = isUnlocked
            pinching = isPinching
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val maxR = minOf(cx, cy) - 4f
        if (maxR <= 2f) return

        val accentColor = when {
            pinching -> Color.parseColor("#00E5FF")
            unlocked -> Color.parseColor("#34D399")
            else -> Color.parseColor("#F59E0B")
        }
        val ringR = if (pinching) maxR * 0.56f else maxR * 0.82f

        haloPaint.color = Color.argb(if (pinching) 90 else 44, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        canvas.drawCircle(cx, cy, maxR, haloPaint)

        ringPaint.color = accentColor
        ringPaint.strokeWidth = if (pinching) 7f else 4.5f
        canvas.drawCircle(cx, cy, ringR, ringPaint)

        dotPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, if (pinching) 7f else 5f, dotPaint)
        dotPaint.color = accentColor
        canvas.drawCircle(cx, cy, if (pinching) 4f else 2.8f, dotPaint)
    }
}

private class JarvisFloatingOrbView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    @Volatile
    private var settings = OverlaySettings()

    @Volatile
    private var snapshot = OrbSnapshot()

    @Volatile
    private var running = false

    @Volatile
    private var surfaceWidth = 0

    @Volatile
    private var surfaceHeight = 0

    private var startNs = -1L
    private val renderer = SaimEyesRenderer()

    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null
    private var renderSurface: Surface? = null
    private var choreographer: Choreographer? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val activeSurface = renderSurface
            if (!running || !isAvailable || activeSurface == null || !activeSurface.isValid) return
            if (startNs < 0L) startNs = frameTimeNanos
            val w = surfaceWidth
            val h = surfaceHeight
            if (w > 2 && h > 2) {
                val canvas = try {
                    activeSurface.lockHardwareCanvas()
                } catch (_: Throwable) {
                    try {
                        activeSurface.lockCanvas(null)
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (canvas != null) {
                    try {
                        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                        val elapsedSec = (frameTimeNanos - startNs).coerceAtLeast(0L) / 1_000_000_000f
                        renderer.draw(
                            canvas = canvas,
                            width = w.toFloat(),
                            height = h.toFloat(),
                            timeSec = elapsedSec,
                            snapshot = snapshot,
                            audioLevel = OrbStateBus.latestAudioLevel,
                            pulseSpeed = settings.pulseSpeed,
                            isOverlay = true
                        )
                    } catch (_: Throwable) {
                    } finally {
                        try {
                            activeSurface.unlockCanvasAndPost(canvas)
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
            if (running) {
                choreographer?.postFrameCallback(this)
            }
        }
    }

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun updateState(newSettings: OverlaySettings, newSnapshot: OrbSnapshot) {
        settings = newSettings
        snapshot = newSnapshot
    }

    fun stopAnimation() {
        stopRenderThread()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        startRenderThread(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        stopRenderThread()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun startRenderThread(surfaceTexture: SurfaceTexture) {
        stopRenderThread()
        running = true
        val createdSurface = Surface(surfaceTexture)
        renderSurface = createdSurface
        val thread = HandlerThread("SaimOverlayRender", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        val handler = Handler(thread.looper)
        renderThread = thread
        renderHandler = handler
        handler.post {
            if (!running) {
                runCatching { createdSurface.release() }
                return@post
            }
            choreographer = Choreographer.getInstance()
            choreographer?.postFrameCallback(frameCallback)
        }
    }

    private fun stopRenderThread() {
        running = false
        val handler = renderHandler
        val thread = renderThread
        val surfaceToRelease = renderSurface
        renderHandler = null
        renderThread = null
        renderSurface = null
        if (handler != null && thread != null && thread.isAlive) {
            val done = CountDownLatch(1)
            handler.post {
                try {
                    choreographer?.removeFrameCallback(frameCallback)
                } catch (_: Throwable) {
                }
                choreographer = null
                runCatching { surfaceToRelease?.release() }
                done.countDown()
            }
            runCatching { done.await(120L, TimeUnit.MILLISECONDS) }
            runCatching { thread.quitSafely() }
        } else {
            runCatching { surfaceToRelease?.release() }
        }
    }
}
