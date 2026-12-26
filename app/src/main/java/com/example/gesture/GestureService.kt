package com.example.gesture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.MainActivity
import com.example.R
import com.example.data.JarvisConfigStore
import com.example.orb.OrbStateBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Background Camera Foreground Service (`FOREGROUND_SERVICE_CAMERA`) running CameraX low-resolution
 * front camera capture + on-device MediaPipe HandLandmarker so touchless hand gestures operate globally.
 */
class GestureService : LifecycleService() {

    private var cameraProvider: ProcessCameraProvider? = null
    private var analyzer: HandGestureAnalyzer? = null
    private var cameraExecutor: ExecutorService? = null
    private lateinit var actionExecutor: AccessibilityActionExecutor
    private lateinit var configStore: JarvisConfigStore

    @Volatile
    private var currentWakePresetKey: String = GestureWakePreset.OPEN_PALM.key

    @Volatile
    private var currentWakeRequired: Boolean = false

    @Volatile
    private var currentCursorSensitivity: Float = 1.25f

    @Volatile
    private var currentCursorSmoothing: Float = 0.55f

    @Volatile
    private var currentOverrides: Map<String, GestureOverrideEntry> = emptyMap()

    @Volatile
    private var currentCustomRules: List<CustomGestureRule> = emptyList()

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        configStore = JarvisConfigStore(applicationContext)
        createNotificationChannel()
        if (!startForegroundCameraSafe()) {
            stopSelf()
            return
        }

        lifecycleScope.launch {
            configStore.configFlow.collectLatest { cfg ->
                currentWakePresetKey = cfg.gestureWakeWord
                currentWakeRequired = cfg.gestureWakeRequired
                currentCursorSensitivity = cfg.gestureCursorSensitivity
                currentCursorSmoothing = cfg.gestureCursorSmoothing
                currentOverrides = GestureCustomizationCodec.decodeOverrides(cfg.gestureOverridesRaw)
                currentCustomRules = GestureCustomizationCodec.decodeCustomRules(cfg.customGesturesRaw)

                analyzer?.updateWakeSettings(cfg.gestureWakeWord, cfg.gestureWakeRequired)
                analyzer?.updateTuning(
                    cursorSensitivity = currentCursorSensitivity,
                    cursorSmoothing = currentCursorSmoothing,
                    overrides = currentOverrides,
                    customRules = currentCustomRules
                )
                val unlocked = analyzer?.isWakeUnlockedNow() ?: !cfg.gestureWakeRequired
                val wakeLabel = GestureWakePreset.fromKey(cfg.gestureWakeWord).label
                OrbStateBus.setGestureModeStatus(
                    enabled = true,
                    handDetected = OrbStateBus.state.value.handDetected,
                    wakeUnlocked = unlocked,
                    wakeWordLabel = wakeLabel,
                    cursorEnabled = cfg.gestureCursorEnabled
                )
            }
        }

        actionExecutor = AccessibilityActionExecutor(
            context = this,
            onWakeAssistant = { onWakeAssistantRequested?.invoke() },
            onStopSpeechAndMute = { onStopAndMuteRequested?.invoke() },
            onRunCommand = { cmd -> onCustomCommandRequested?.invoke(cmd) },
            onGestureFeedback = { feedback ->
                val cur = OrbStateBus.state.value
                val unlocked = analyzer?.isWakeUnlockedNow() ?: !currentWakeRequired
                OrbStateBus.setGestureModeStatus(
                    enabled = true,
                    handDetected = cur.handDetected,
                    lastAction = feedback,
                    wakeUnlocked = unlocked,
                    wakeWordLabel = GestureWakePreset.fromKey(currentWakePresetKey).label,
                    cursorEnabled = cur.cursorEnabled
                )
                updateNotificationStatus(feedback)
                onStatusMessage?.invoke(feedback)
            }
        )

        OrbStateBus.setGestureModeStatus(
            enabled = true,
            handDetected = false,
            lastAction = "Starting front camera...",
            wakeUnlocked = !currentWakeRequired,
            wakeWordLabel = GestureWakePreset.fromKey(currentWakePresetKey).label
        )
        cameraExecutor = Executors.newSingleThreadExecutor()
        startCameraPipeline()
    }

    private fun startForegroundCameraSafe(): Boolean {
        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            Log.w(TAG, "CAMERA permission missing; stopping GestureService.")
            onStatusMessage?.invoke("Camera permission allow karo tab Touchless Hand Gesture chalu hoga.")
            OrbStateBus.setGestureModeStatus(enabled = false, handDetected = false)
            return false
        }

        val notif = buildNotification("Touchless Hand Gestures active")
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (se: SecurityException) {
            Log.e(TAG, "Unable to start camera foreground service: ${se.message}", se)
            onStatusMessage?.invoke("Camera foreground service blocked by OS (${se.localizedMessage ?: "permission"}).")
            OrbStateBus.setGestureModeStatus(enabled = false, handDetected = false)
            false
        }
    }

    private fun startCameraPipeline() {
        val executor = cameraExecutor ?: return
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                val cameraSelector = when {
                    provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    else -> {
                        val msg = "Device par koi compatible camera nahi mila."
                        onStatusMessage?.invoke(msg)
                        OrbStateBus.setGestureModeStatus(enabled = false, handDetected = false)
                        stopSelf()
                        return@addListener
                    }
                }

                // Low-resolution stream for battery efficiency (320x240 target)
                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(320, 240),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                val isFront = cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA
                analyzer?.close()
                val gestureAnalyzer = HandGestureAnalyzer(
                    context = applicationContext,
                    isFrontCamera = isFront,
                    wakePreset = GestureWakePreset.fromKey(currentWakePresetKey),
                    wakeWordRequired = currentWakeRequired,
                    cursorSensitivity = currentCursorSensitivity,
                    cursorSmoothing = currentCursorSmoothing,
                    gestureOverrides = currentOverrides,
                    customRules = currentCustomRules,
                    onHandPresenceChanged = { detected ->
                        val unlocked = analyzer?.isWakeUnlockedNow() ?: !currentWakeRequired
                        OrbStateBus.setGestureModeStatus(
                            enabled = true,
                            handDetected = detected,
                            wakeUnlocked = unlocked,
                            wakeWordLabel = GestureWakePreset.fromKey(currentWakePresetKey).label,
                            cursorEnabled = OrbStateBus.state.value.cursorEnabled
                        )
                    },
                    onCursorUpdated = { nx, ny, pinching ->
                        OrbStateBus.updateGestureCursor(nx, ny, pinching)
                    },
                    onGestureTriggered = { action ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            actionExecutor.execute(action)
                        }
                    },
                    onError = { errMsg ->
                        onStatusMessage?.invoke(errMsg)
                    }
                )
                analyzer = gestureAnalyzer
                imageAnalysis.setAnalyzer(executor, gestureAnalyzer)

                provider.unbindAll()
                provider.bindToLifecycle(this, cameraSelector, imageAnalysis)
                val wakeLabel = GestureWakePreset.fromKey(currentWakePresetKey).label
                OrbStateBus.setGestureModeStatus(
                    enabled = true,
                    handDetected = false,
                    lastAction = if (currentWakeRequired) "Ready — Wake: $wakeLabel" else "Gesture sensor ready",
                    wakeUnlocked = !currentWakeRequired,
                    wakeWordLabel = wakeLabel,
                    cursorEnabled = OrbStateBus.state.value.cursorEnabled
                )
            } catch (e: Exception) {
                Log.e(TAG, "CameraX bindToLifecycle failed: ${e.message}", e)
                onStatusMessage?.invoke("Hand gesture camera start nahi ho payi: ${e.localizedMessage ?: "error"}")
                OrbStateBus.setGestureModeStatus(enabled = false, handDetected = false)
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        OrbStateBus.setGestureModeStatus(enabled = false, handDetected = false, wakeUnlocked = false)
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        runCatching { analyzer?.close() }
        analyzer = null
        runCatching { cameraExecutor?.shutdownNow() }
        cameraExecutor = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "SAIM Hand Gesture Control",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotificationStatus(status: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIF_ID, buildNotification(status)) }
    }

    private fun buildNotification(status: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, GestureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SAIM Touchless Gesture Mode")
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "DISABLE", stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "GestureService"
        private const val CHANNEL_ID = "saim_gesture_channel"
        private const val NOTIF_ID = 4049
        const val ACTION_START = "com.example.gesture.START"
        const val ACTION_STOP = "com.example.gesture.STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        var onWakeAssistantRequested: (() -> Unit)? = null
        var onStopAndMuteRequested: (() -> Unit)? = null
        var onCustomCommandRequested: ((String) -> Unit)? = null
        var onStatusMessage: ((String) -> Unit)? = null

        fun start(context: Context) {
            val intent = Intent(context, GestureService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, GestureService::class.java).apply { action = ACTION_STOP }
            runCatching { context.stopService(intent) }
        }
    }
}
