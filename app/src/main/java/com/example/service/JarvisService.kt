package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.AppDatabase
import com.example.data.JarvisConfigStore
import com.example.monitor.PhoneMonitorManager
import com.example.notifications.JarvisNotif
import com.example.orb.FloatingOrbOverlayManager
import com.example.orb.JarvisRunState
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class JarvisService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var configStore: JarvisConfigStore
    private lateinit var overlayManager: FloatingOrbOverlayManager
    private lateinit var monitorManager: PhoneMonitorManager
    private var tickJob: Job? = null
    private var systemEventReceiver: BroadcastReceiver? = null
    private val recentNotifSpoken = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastNotifSpokenAtMs = 0L

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        val notif = buildNotification("SAIM active — ready")
        startForegroundSafe(notif)

        configStore = JarvisConfigStore(this)
        val dao = AppDatabase.getInstance(this).jarvisDao()
        overlayManager = FloatingOrbOverlayManager(this)
        overlayManager.startObserving()
        monitorManager = PhoneMonitorManager(this, configStore, dao)

        JarvisNotif.onNewNotificationCallback = { tracked ->
            if (tracked.priority == "HIGH") {
                OrbStateBus.setSituation(SituationMood.NOTIFICATION, detail = "${tracked.appName}: ${tracked.title}")
            }
            if (tracked.priority != "NOISE" && (tracked.title.isNotBlank() || tracked.text.isNotBlank())) {
                val shouldSpeakType = tracked.priority == "HIGH" || tracked.hasReplyAction
                if (shouldSpeakType) {
                    serviceScope.launch(Dispatchers.IO) {
                        val cfg = runCatching { configStore.getConfig() }.getOrNull()
                        if (cfg == null || !cfg.speakNotifications) return@launch
                        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                        val quietNow = if (cfg.quietStartHour <= cfg.quietEndHour) {
                            hour in cfg.quietStartHour until cfg.quietEndHour
                        } else {
                            hour >= cfg.quietStartHour || hour < cfg.quietEndHour
                        }
                        if (quietNow) return@launch

                        val now = System.currentTimeMillis()
                        val dedupKey = "${tracked.key}|${tracked.title}|${tracked.text.take(40)}"
                        val isDuplicate = (recentNotifSpoken[dedupKey] ?: 0L).let { now - it < 120_000L }
                        val inCooldown = now - lastNotifSpokenAtMs < 8_000L
                        val isIdle = OrbStateBus.state.value.runState == JarvisRunState.IDLE

                        if (isIdle && !isDuplicate && !inCooldown) {
                            lastNotifSpokenAtMs = now
                            if (recentNotifSpoken.size > 30) {
                                val oldest = recentNotifSpoken.keys.firstOrNull()
                                if (oldest != null) recentNotifSpoken.remove(oldest)
                            }
                            recentNotifSpoken[dedupKey] = now
                            val summaryTitle = tracked.title.ifBlank { "नया notification" }
                            val bodyPart = tracked.text.take(90)
                            val spoken = if (bodyPart.isNotBlank()) {
                                "${tracked.appName} से $summaryTitle आया है: $bodyPart"
                            } else {
                                "${tracked.appName} से $summaryTitle आया है।"
                            }
                            serviceScope.launch(Dispatchers.Main.immediate) {
                                OrbStateBus.setSituation(SituationMood.NOTIFICATION, detail = "${tracked.appName}: $summaryTitle")
                                alertListener?.invoke(spoken)
                            }
                        }
                    }
                }
            }
        }

        com.example.accessibility.JarvisAccess.onAppChangedCallback = { pkg, label ->
            serviceScope.launch(Dispatchers.IO) {
                runCatching {
                    monitorManager.evaluateAppOpenTrigger(pkg, label) { alertMsg, mood ->
                        serviceScope.launch {
                            OrbStateBus.setSituation(mood, detail = alertMsg)
                            alertListener?.invoke(alertMsg)
                        }
                    }
                }
            }
        }

        tickJob = serviceScope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching {
                    monitorManager.runTick { alertMsg, mood ->
                        serviceScope.launch {
                            OrbStateBus.setSituation(mood, detail = alertMsg)
                            alertListener?.invoke(alertMsg)
                        }
                    }
                }
                delay(60_000L)
            }
        }

        registerSystemEvents()
    }

    private fun registerSystemEvents() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val isIdleNow = OrbStateBus.state.value.runState == JarvisRunState.IDLE
                val (eventType, mood, detail) = when (action) {
                    Intent.ACTION_POWER_CONNECTED -> Triple("power_connected", SituationMood.CHARGING, "Charger connected")
                    Intent.ACTION_POWER_DISCONNECTED -> Triple("power_disconnected", SituationMood.BATTERY, "Charger removed")
                    Intent.ACTION_BATTERY_OKAY -> Triple("battery_ok", SituationMood.BATTERY, "Battery OK")
                    Intent.ACTION_HEADSET_PLUG -> {
                        val state = intent.getIntExtra("state", -1)
                        if (state == 1) Triple("headset", SituationMood.MUSIC, "Headset connected")
                        else Triple("headset", SituationMood.SLEEPY, "Headset removed")
                    }
                    Intent.ACTION_SCREEN_ON -> Triple("screen_on", if (isIdleNow) SituationMood.SLEEPY else SituationMood.WAKE, "Screen active")
                    Intent.ACTION_USER_PRESENT -> Triple("unlock", SituationMood.SLEEPY, "Phone unlocked")
                    else -> return
                }
                if (!isIdleNow || mood != SituationMood.SLEEPY) {
                    OrbStateBus.setSituation(mood, detail = detail)
                    if (isIdleNow && mood != SituationMood.SLEEPY) {
                        serviceScope.launch {
                            delay(3500L)
                            if (OrbStateBus.state.value.runState == JarvisRunState.IDLE) {
                                val cfg = runCatching { configStore.getConfig() }.getOrNull()
                                val idleDetail = if (cfg?.wakeWordEnabled == false) "Wake word OFF" else "Standby — bolo wake word"
                                OrbStateBus.setRunState(JarvisRunState.IDLE, idleDetail)
                            }
                        }
                    }
                }
                serviceScope.launch(Dispatchers.IO) {
                    runCatching {
                        monitorManager.evaluateEventTrigger(eventType, detail) { alertMsg, alertMood ->
                            serviceScope.launch {
                                OrbStateBus.setSituation(alertMood, detail = alertMsg)
                                alertListener?.invoke(alertMsg)
                            }
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        systemEventReceiver = receiver
    }

    private fun startForegroundSafe(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val fgsType = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            try {
                startForeground(NOTIF_ID, notif, fgsType)
            } catch (_: SecurityException) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundSafe(buildNotification("SAIM active — ready"))
            }
            ACTION_STOP -> {
                stopRequestedListener?.invoke()
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word OFF")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_WAKE -> {
                wakeRequestedListener?.invoke()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        tickJob?.cancel()
        systemEventReceiver?.let { runCatching { unregisterReceiver(it) } }
        systemEventReceiver = null
        JarvisNotif.onNewNotificationCallback = null
        if (::overlayManager.isInitialized) overlayManager.stop()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "SAIM Assistant Service",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(status: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, JarvisService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val wakeIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, JarvisService::class.java).apply { action = ACTION_WAKE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SAIM")
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "WAKE", wakeIntent)
            .addAction(0, "STOP", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_fg_channel"
        private const val NOTIF_ID = 4041
        const val ACTION_START = "com.example.jarvis.START"
        const val ACTION_STOP = "com.example.jarvis.STOP"
        const val ACTION_WAKE = "com.example.jarvis.WAKE"

        @Volatile
        var isRunning: Boolean = false
            private set

        var alertListener: ((String) -> Unit)? = null
        var wakeRequestedListener: (() -> Unit)? = null
        var stopRequestedListener: (() -> Unit)? = null

        fun start(context: Context) {
            val i = Intent(context, JarvisService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, JarvisService::class.java).apply { action = ACTION_STOP }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                stopRequestedListener?.invoke()
                OrbStateBus.setRunState(JarvisRunState.IDLE, "Wake word OFF")
                runCatching { context.stopService(Intent(context, JarvisService::class.java)) }
            }
        }
    }
}
