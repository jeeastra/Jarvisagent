package com.example.monitor

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.Process
import android.os.StatFs
import com.example.data.ActivityLogEntity
import com.example.data.JarvisConfigStore
import com.example.data.JarvisDao
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar

data class AppUsageItem(
    val packageName: String,
    val appLabel: String,
    val minutesToday: Int
)

data class PhoneHealthSnapshot(
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val batteryTempC: Float = 30f,
    val freeStorageGb: Float = 10f,
    val totalScreenMinutesToday: Int = 0,
    val topAppsToday: List<AppUsageItem> = emptyList(),
    val usagePermissionGranted: Boolean = false
)

class PhoneMonitorManager(
    private val context: Context,
    private val configStore: JarvisConfigStore,
    private val dao: JarvisDao
) {
    private val _health = MutableStateFlow(PhoneHealthSnapshot())
    val health: StateFlow<PhoneHealthSnapshot> = _health.asStateFlow()

    private val lastAlertAt = mutableMapOf<String, Long>()
    private var lastMorningBriefDay = -1
    private var freeTimeDay = -1
    private var freeTimeCountToday = 0

    fun hasUsageStatsPermission(): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            @Suppress("DEPRECATION")
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    suspend fun runTick(onAlertSpeak: (String, SituationMood) -> Unit) {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = (level * 100) / scale
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300) / 10f

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024f * 1024f * 1024f)

        val usagePerm = hasUsageStatsPermission()
        val usageList = if (usagePerm) queryTodayUsage() else emptyList()
        val totalMin = usageList.sumOf { it.minutesToday }

        _health.value = PhoneHealthSnapshot(
            batteryPercent = pct,
            isCharging = charging,
            batteryTempC = tempC,
            freeStorageGb = freeGb,
            totalScreenMinutesToday = totalMin,
            topAppsToday = usageList.take(6),
            usagePermissionGranted = usagePerm
        )

        val cfg = configStore.getConfig()
        val quietNow = isQuietHour(cfg.quietStartHour, cfg.quietEndHour)
        if (quietNow) return

        // Check battery & temperature alerts (throttled to once per 20 min)
        if (pct <= 15 && !charging && canFireAlert("battery_low", 20 * 60_000L)) {
            val msg = "Battery sirf $pct percent bachi hai, charger laga lo yaar."
            logAndAlert("BATTERY", msg, SituationMood.BATTERY, onAlertSpeak)
        }
        if (tempC >= 42.0f && canFireAlert("overheat", 15 * 60_000L)) {
            val msg = "Phone kaafi garam ho raha hai, temperature ${tempC.toInt()} degree celsius pahunch gaya."
            logAndAlert("MONITOR", msg, SituationMood.TEMPERATURE, onAlertSpeak)
        }
        if (freeGb < 1.5f && canFireAlert("storage_low", 60 * 60_000L)) {
            val msg = "Storage kaafi kam hai, sirf ${"%.1f".format(freeGb)} GB bachi hai."
            logAndAlert("MONITOR", msg, SituationMood.STORAGE, onAlertSpeak)
        }

        // Check Instagram / daily screen time limits
        val instaMin = usageList.firstOrNull { it.packageName.contains("instagram", true) }?.minutesToday ?: 0
        if (instaMin >= cfg.instaLimitMin && cfg.instaLimitMin > 0 && canFireAlert("insta_limit", 30 * 60_000L)) {
            val msg = "Instagram aaj $instaMin minute ho chuka hai, thoda break le lo."
            logAndAlert("MONITOR", msg, SituationMood.MONITOR_ALERT, onAlertSpeak)
        }
        if (totalMin >= cfg.dailyScreenLimitMin && cfg.dailyScreenLimitMin > 0 && canFireAlert("daily_limit", 45 * 60_000L)) {
            val msg = "Aaj ka screen time ${totalMin / 60} ghante se upar chala gaya, aankho ko aaram do."
            logAndAlert("MONITOR", msg, SituationMood.MONITOR_ALERT, onAlertSpeak)
        }

        // Morning Brief (once per day around configured morningBriefHour)
        val calNow = Calendar.getInstance()
        val dayOfYear = calNow.get(Calendar.DAY_OF_YEAR)
        val hourNow = calNow.get(Calendar.HOUR_OF_DAY)
        if (hourNow == cfg.morningBriefHour && lastMorningBriefDay != dayOfYear) {
            lastMorningBriefDay = dayOfYear
            val msg = "Good morning ${cfg.userName}! Nayi subah, badhiya energy ke saath din shuru karte hai. Puchho toh aaj ka mausam, calendar aur to-do sunau."
            logAndAlert("BRIEF", msg, SituationMood.MORNING_SUN, onAlertSpeak)
        }

        // Free-Time Friendly Check-in (max 3/day between 09:00-22:00 after 30+ min idle)
        if (freeTimeDay != dayOfYear) {
            freeTimeDay = dayOfYear
            freeTimeCountToday = 0
        }
        if (cfg.freeTimeCheckinEnabled && hourNow in 9..21 && freeTimeCountToday < 3) {
            val lastInteraction = configStore.getLastInteractionMs()
            val idleMs = System.currentTimeMillis() - lastInteraction
            if (lastInteraction > 0L && idleMs >= 30 * 60_000L && canFireAlert("free_time_checkin", 90 * 60_000L)) {
                freeTimeCountToday++
                configStore.recordInteraction()
                val msg = "Are ${cfg.userName}, kaafi der se shanti hai! Koi naya idea aaya ya thoda pani pi liya?"
                logAndAlert("CHECKIN", msg, SituationMood.CURIOUS, onAlertSpeak)
            }
        }

        // Evaluate user-defined TriggerEngine rules (time_of_day / battery_low)
        val nowMs = System.currentTimeMillis()
        val cal = Calendar.getInstance()
        val hhmm = "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        val rules = dao.getEnabledTriggers()
        for (rule in rules) {
            val cooldownMs = rule.cooldownSeconds.coerceAtLeast(30) * 1000L
            if (nowMs - rule.lastFiredMs < cooldownMs) continue
            val matched = when (rule.eventType.lowercase()) {
                "time_of_day" -> rule.matchPattern.trim() == hhmm
                "battery_low" -> pct <= (rule.thresholdMinutes.takeIf { it > 0 } ?: 20) && !charging
                else -> false
            }
            if (matched) {
                dao.updateTriggerFired(rule.id, nowMs)
                logAndAlert("TRIGGER", rule.actionSay, SituationMood.MONITOR_ALERT, onAlertSpeak)
            }
        }
    }

    suspend fun evaluateAppOpenTrigger(
        packageName: String,
        appLabel: String,
        onAlertSpeak: (String, SituationMood) -> Unit
    ) {
        val cfg = configStore.getConfig()
        if (isQuietHour(cfg.quietStartHour, cfg.quietEndHour)) return
        val nowMs = System.currentTimeMillis()
        val rules = dao.getEnabledTriggers()
        for (rule in rules) {
            if (!rule.eventType.equals("app_open", ignoreCase = true)) continue
            val cooldownMs = rule.cooldownSeconds.coerceAtLeast(30) * 1000L
            if (nowMs - rule.lastFiredMs < cooldownMs) continue
            if (packageName.contains(rule.matchPattern, true) || appLabel.contains(rule.matchPattern, true)) {
                dao.updateTriggerFired(rule.id, nowMs)
                logAndAlert("TRIGGER", rule.actionSay, SituationMood.MONITOR_ALERT, onAlertSpeak)
            }
        }
    }

    suspend fun evaluateEventTrigger(
        eventType: String,
        detail: String = "",
        onAlertSpeak: (String, SituationMood) -> Unit
    ) {
        val cfg = configStore.getConfig()
        if (isQuietHour(cfg.quietStartHour, cfg.quietEndHour)) return
        val nowMs = System.currentTimeMillis()
        val rules = dao.getEnabledTriggers()
        for (rule in rules) {
            if (!rule.eventType.equals(eventType, ignoreCase = true)) continue
            val cooldownMs = rule.cooldownSeconds.coerceAtLeast(30) * 1000L
            if (nowMs - rule.lastFiredMs < cooldownMs) continue
            if (rule.matchPattern.isBlank() || detail.contains(rule.matchPattern, true)) {
                dao.updateTriggerFired(rule.id, nowMs)
                logAndAlert("TRIGGER", rule.actionSay, SituationMood.MONITOR_ALERT, onAlertSpeak)
            }
        }
    }

    fun buildUsageReportHinglish(): String {
        val h = _health.value
        if (!h.usagePermissionGranted) {
            return "Usage Access permission abhi band hai, Settings se ON kar do toh poora report batau."
        }
        val top = h.topAppsToday.take(3).joinToString(", ") { "${it.appLabel} ${it.minutesToday} minute" }
        return "Aaj kul screen time ${h.totalScreenMinutesToday} minute hai. Top apps: $top. Battery ${h.batteryPercent} percent aur temperature ${h.batteryTempC.toInt()} degree celsius hai."
    }

    private fun queryTodayUsage(): List<AppUsageItem> {
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
            }
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, cal.timeInMillis, System.currentTimeMillis())
            val pm = context.packageManager
            stats
                .filter { it.totalTimeInForeground >= 60_000L }
                .groupBy { it.packageName }
                .map { (pkg, entries) ->
                    val ms = entries.sumOf { it.totalTimeInForeground }
                    val label = try {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    } catch (_: Exception) {
                        pkg.substringAfterLast(".")
                    }
                    AppUsageItem(pkg, label, (ms / 60_000L).toInt())
                }
                .sortedByDescending { it.minutesToday }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun canFireAlert(key: String, cooldownMs: Long): Boolean {
        val now = System.currentTimeMillis()
        val prev = lastAlertAt[key] ?: 0L
        return if (now - prev >= cooldownMs) {
            lastAlertAt[key] = now
            true
        } else false
    }

    private suspend fun logAndAlert(
        cat: String,
        msg: String,
        mood: SituationMood,
        onAlertSpeak: (String, SituationMood) -> Unit
    ) {
        OrbStateBus.setSituation(mood, detail = msg)
        dao.insertActivityLog(ActivityLogEntity(category = cat, emoji = "", summary = msg))
        onAlertSpeak(msg, mood)
    }

    private fun isQuietHour(startHour: Int, endHour: Int): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) hour in startHour until endHour
        else hour >= startHour || hour < endHour
    }
}
