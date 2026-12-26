package com.example.gesture

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.KeyEvent
import com.example.accessibility.JarvisAccess
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood

/**
 * Maps recognized touchless hand gestures to system-wide Accessibility actions,
 * media controls, and AI assistant voice state transitions.
 */
sealed interface TouchlessGestureAction {
    data object OpenPalmWake : TouchlessGestureAction
    data object ClosedFistSleepHome : TouchlessGestureAction
    data object SwipeLeftBack : TouchlessGestureAction
    data object SwipeRightRecents : TouchlessGestureAction
    data object SwipeUpScroll : TouchlessGestureAction
    data object SwipeDownScroll : TouchlessGestureAction
    data class PinchTapOrMedia(val cursorX: Float, val cursorY: Float) : TouchlessGestureAction
    data class PinchHoldLongPress(val cursorX: Float, val cursorY: Float) : TouchlessGestureAction
    data object PeaceNotifications : TouchlessGestureAction
    data object ThreeFingersQuickSettings : TouchlessGestureAction
    data object FourFingersScreenshot : TouchlessGestureAction
    data object ThumbsUpVolumeUp : TouchlessGestureAction
    data object ShakaCallVolumeDown : TouchlessGestureAction
    data class GestureWakeWordTriggered(val preset: GestureWakePreset) : TouchlessGestureAction
    data class CustomMappedAction(
        val label: String,
        val targetAction: GestureTargetAction,
        val payload: String = "",
        val cursorX: Float = 0.5f,
        val cursorY: Float = 0.5f
    ) : TouchlessGestureAction
}

class AccessibilityActionExecutor(
    private val context: Context,
    private val onWakeAssistant: () -> Unit,
    private val onStopSpeechAndMute: () -> Unit,
    private val onRunCommand: (String) -> Unit = {},
    private val onGestureFeedback: (String) -> Unit = {}
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /**
     * Executes the corresponding assistant or OS-level action for a debounced gesture.
     */
    suspend fun execute(action: TouchlessGestureAction): Boolean {
        return try {
            when (action) {
                is TouchlessGestureAction.GestureWakeWordTriggered -> {
                    vibratePulse(40L)
                    OrbStateBus.setSituation(SituationMood.WAKE, detail = "Gesture Wake: ${action.preset.label}")
                    onGestureFeedback("${action.preset.label} -> Gesture Wake Unlocked! Phone ready")
                    true
                }

                TouchlessGestureAction.OpenPalmWake -> {
                    vibratePulse(28L)
                    OrbStateBus.setSituation(SituationMood.WAKE, detail = "Gesture: Open Palm Wake")
                    onWakeAssistant()
                    onGestureFeedback("Open Palm -> Assistant awake & unlocked")
                    true
                }

                TouchlessGestureAction.ClosedFistSleepHome -> {
                    vibratePulse(35L)
                    onStopSpeechAndMute()
                    val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
                    val homeOk = access?.globalActionByName("HOME") ?: false
                    OrbStateBus.setSituation(SituationMood.SLEEPY, detail = "Gesture: Fist Stop & Home")
                    onGestureFeedback(
                        if (homeOk) "Closed Fist -> Home & Locked"
                        else "Closed Fist -> Mic muted (enable Accessibility for Home)"
                    )
                    homeOk
                }

                TouchlessGestureAction.SwipeLeftBack -> {
                    val access = requireAccessibility("Back") ?: return false
                    vibratePulse(20L)
                    val ok = access.globalActionByName("BACK")
                    OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "Gesture: Back")
                    onGestureFeedback("Swipe Left -> Back")
                    ok
                }

                TouchlessGestureAction.SwipeRightRecents -> {
                    val access = requireAccessibility("Recents") ?: return false
                    vibratePulse(20L)
                    val ok = access.globalActionByName("RECENTS")
                    OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "Gesture: Recents")
                    onGestureFeedback("Swipe Right -> Recents")
                    ok
                }

                TouchlessGestureAction.SwipeUpScroll -> {
                    val access = requireAccessibility("Scroll") ?: return false
                    vibratePulse(16L)
                    // Moving hand UP naturally pushes the page upward to scroll down
                    val ok = access.scrollDirection("DOWN")
                    OrbStateBus.setSituation(SituationMood.SCROLL, detail = "Gesture: Scroll Down")
                    onGestureFeedback("Swipe Up -> Scrolled Down")
                    ok
                }

                TouchlessGestureAction.SwipeDownScroll -> {
                    val access = requireAccessibility("Scroll") ?: return false
                    vibratePulse(16L)
                    // Moving hand DOWN naturally pulls the page downward to scroll up
                    val ok = access.scrollDirection("UP")
                    OrbStateBus.setSituation(SituationMood.SCROLL, detail = "Gesture: Scroll Up")
                    onGestureFeedback("Swipe Down -> Scrolled Up")
                    ok
                }

                is TouchlessGestureAction.PinchTapOrMedia -> {
                    vibratePulse(22L)
                    val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
                    if (access != null && access.tapNormalized(action.cursorX, action.cursorY)) {
                        OrbStateBus.setSituation(SituationMood.TAP, detail = "Gesture: Tap")
                        onGestureFeedback("Pinch -> Tapped screen")
                        true
                    } else {
                        val toggled = dispatchMediaPlayPause()
                        OrbStateBus.setSituation(SituationMood.MUSIC, detail = "Gesture: Play/Pause")
                        onGestureFeedback(
                            if (toggled) "Pinch -> Media Play/Pause"
                            else "Enable Accessibility to tap anywhere with Pinch"
                        )
                        toggled
                    }
                }

                is TouchlessGestureAction.PinchHoldLongPress -> {
                    val access = requireAccessibility("Long Press") ?: return false
                    vibratePulse(38L)
                    val ok = access.longPressNormalized(action.cursorX, action.cursorY)
                    OrbStateBus.setSituation(SituationMood.TAP, detail = "Gesture: Long Press")
                    onGestureFeedback("Middle-Pinch -> Long Press at cursor")
                    ok
                }

                TouchlessGestureAction.PeaceNotifications -> {
                    val access = requireAccessibility("Notifications") ?: return false
                    vibratePulse(22L)
                    val ok = access.globalActionByName("NOTIFICATIONS")
                    OrbStateBus.setSituation(SituationMood.NOTIFICATION, detail = "Gesture: Notifications")
                    onGestureFeedback("Peace 2-Fingers -> Notifications")
                    ok
                }

                TouchlessGestureAction.ThreeFingersQuickSettings -> {
                    val access = requireAccessibility("Quick Settings") ?: return false
                    vibratePulse(22L)
                    val ok = access.globalActionByName("QUICK_SETTINGS")
                    OrbStateBus.setSituation(SituationMood.SETTINGS_GEAR, detail = "Gesture: Quick Settings")
                    onGestureFeedback("3 Fingers -> Quick Settings")
                    ok
                }

                TouchlessGestureAction.FourFingersScreenshot -> {
                    val access = requireAccessibility("Screenshot") ?: return false
                    vibratePulse(28L)
                    val ok = access.globalActionByName("SCREENSHOT")
                    OrbStateBus.setSituation(SituationMood.CAMERA, detail = "Gesture: Screenshot")
                    onGestureFeedback(
                        if (ok) "4 Fingers -> Screenshot captured"
                        else "4 Fingers -> Screenshot needs Android 9+"
                    )
                    ok
                }

                TouchlessGestureAction.ThumbsUpVolumeUp -> {
                    vibratePulse(18L)
                    adjustVolume(AudioManager.ADJUST_RAISE)
                    OrbStateBus.setSituation(SituationMood.THUMBS_UP, detail = "Gesture: Volume Up")
                    onGestureFeedback("Thumbs Up -> Volume Up")
                    true
                }

                TouchlessGestureAction.ShakaCallVolumeDown -> {
                    vibratePulse(18L)
                    adjustVolume(AudioManager.ADJUST_LOWER)
                    OrbStateBus.setSituation(SituationMood.MUSIC, detail = "Gesture: Volume Down")
                    onGestureFeedback("Shaka -> Volume Down")
                    true
                }

                is TouchlessGestureAction.CustomMappedAction -> {
                    executeCustomAction(action)
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Gesture action execution failed: ${e.message}", e)
            onGestureFeedback("Gesture action error: ${e.localizedMessage ?: "unknown"}")
            false
        }
    }

    private suspend fun executeCustomAction(action: TouchlessGestureAction.CustomMappedAction): Boolean {
        val label = action.label.ifBlank { "Gesture" }
        return when (action.targetAction) {
            GestureTargetAction.DISABLED -> false
            GestureTargetAction.TAP_CURSOR -> {
                vibratePulse(22L)
                val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
                if (access != null && access.tapNormalized(action.cursorX, action.cursorY)) {
                    OrbStateBus.setSituation(SituationMood.TAP, detail = "$label: Tap")
                    onGestureFeedback("$label -> Tapped screen")
                    true
                } else {
                    val toggled = dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    onGestureFeedback(if (toggled) "$label -> Play/Pause" else "Enable Accessibility to Tap")
                    toggled
                }
            }
            GestureTargetAction.LONG_PRESS_CURSOR -> {
                val access = requireAccessibility("Long Press") ?: return false
                vibratePulse(36L)
                val ok = access.longPressNormalized(action.cursorX, action.cursorY)
                OrbStateBus.setSituation(SituationMood.TAP, detail = "$label: Long Press")
                onGestureFeedback("$label -> Long Press")
                ok
            }
            GestureTargetAction.BACK -> {
                val access = requireAccessibility("Back") ?: return false
                vibratePulse(20L)
                val ok = access.globalActionByName("BACK")
                OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "$label: Back")
                onGestureFeedback("$label -> Back")
                ok
            }
            GestureTargetAction.HOME -> {
                vibratePulse(32L)
                onStopSpeechAndMute()
                val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
                val ok = access?.globalActionByName("HOME") ?: false
                OrbStateBus.setSituation(SituationMood.SLEEPY, detail = "$label: Home")
                onGestureFeedback(if (ok) "$label -> Home" else "$label -> Muted mic")
                ok
            }
            GestureTargetAction.RECENTS -> {
                val access = requireAccessibility("Recents") ?: return false
                vibratePulse(20L)
                val ok = access.globalActionByName("RECENTS")
                OrbStateBus.setSituation(SituationMood.PHONE_AGENT, detail = "$label: Recents")
                onGestureFeedback("$label -> Recents")
                ok
            }
            GestureTargetAction.SCROLL_DOWN -> {
                val access = requireAccessibility("Scroll") ?: return false
                vibratePulse(16L)
                val ok = access.scrollDirection("DOWN")
                OrbStateBus.setSituation(SituationMood.SCROLL, detail = "$label: Scroll Down")
                onGestureFeedback("$label -> Scroll Down")
                ok
            }
            GestureTargetAction.SCROLL_UP -> {
                val access = requireAccessibility("Scroll") ?: return false
                vibratePulse(16L)
                val ok = access.scrollDirection("UP")
                OrbStateBus.setSituation(SituationMood.SCROLL, detail = "$label: Scroll Up")
                onGestureFeedback("$label -> Scroll Up")
                ok
            }
            GestureTargetAction.NOTIFICATIONS -> {
                val access = requireAccessibility("Notifications") ?: return false
                vibratePulse(22L)
                val ok = access.globalActionByName("NOTIFICATIONS")
                OrbStateBus.setSituation(SituationMood.NOTIFICATION, detail = "$label: Notifications")
                onGestureFeedback("$label -> Notifications")
                ok
            }
            GestureTargetAction.QUICK_SETTINGS -> {
                val access = requireAccessibility("Quick Settings") ?: return false
                vibratePulse(22L)
                val ok = access.globalActionByName("QUICK_SETTINGS")
                OrbStateBus.setSituation(SituationMood.SETTINGS_GEAR, detail = "$label: Quick Settings")
                onGestureFeedback("$label -> Quick Settings")
                ok
            }
            GestureTargetAction.SCREENSHOT -> {
                val access = requireAccessibility("Screenshot") ?: return false
                vibratePulse(28L)
                val ok = access.globalActionByName("SCREENSHOT")
                OrbStateBus.setSituation(SituationMood.CAMERA, detail = "$label: Screenshot")
                onGestureFeedback(if (ok) "$label -> Screenshot" else "Screenshot needs Android 9+")
                ok
            }
            GestureTargetAction.VOLUME_UP -> {
                vibratePulse(18L)
                adjustVolume(AudioManager.ADJUST_RAISE)
                OrbStateBus.setSituation(SituationMood.THUMBS_UP, detail = "$label: Vol+")
                onGestureFeedback("$label -> Volume Up")
                true
            }
            GestureTargetAction.VOLUME_DOWN -> {
                vibratePulse(18L)
                adjustVolume(AudioManager.ADJUST_LOWER)
                OrbStateBus.setSituation(SituationMood.MUSIC, detail = "$label: Vol-")
                onGestureFeedback("$label -> Volume Down")
                true
            }
            GestureTargetAction.MEDIA_PLAY_PAUSE -> {
                vibratePulse(20L)
                val ok = dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                OrbStateBus.setSituation(SituationMood.MUSIC, detail = "$label: Play/Pause")
                onGestureFeedback("$label -> Media Play/Pause")
                ok
            }
            GestureTargetAction.MEDIA_NEXT -> {
                vibratePulse(20L)
                val ok = dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                OrbStateBus.setSituation(SituationMood.MUSIC, detail = "$label: Next Track")
                onGestureFeedback("$label -> Next Track")
                ok
            }
            GestureTargetAction.WAKE_ASSISTANT -> {
                vibratePulse(28L)
                OrbStateBus.setSituation(SituationMood.WAKE, detail = "$label: Wake")
                onWakeAssistant()
                onGestureFeedback("$label -> Assistant awake")
                true
            }
            GestureTargetAction.OPEN_APP -> {
                val query = action.payload.trim()
                if (query.isBlank()) {
                    onGestureFeedback("$label -> App name not set")
                    return false
                }
                vibratePulse(24L)
                val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
                val ok = if (access != null) {
                    access.launchAppWithFallback(query)
                } else {
                    launchAppViaPackageManager(query)
                }
                OrbStateBus.setSituation(SituationMood.OPEN_APP, detail = "$label: $query")
                onGestureFeedback(if (ok) "$label -> Opened $query" else "$label -> App '$query' not found")
                ok
            }
            GestureTargetAction.RUN_COMMAND -> {
                val cmd = action.payload.trim()
                if (cmd.isBlank()) {
                    onGestureFeedback("$label -> Command empty")
                    return false
                }
                vibratePulse(26L)
                OrbStateBus.setSituation(SituationMood.THINKING, detail = "$label: $cmd")
                onRunCommand(cmd)
                onGestureFeedback("$label -> $cmd")
                true
            }
        }
    }

    private fun launchAppViaPackageManager(appQuery: String): Boolean {
        return try {
            val pm = context.packageManager
            val knownPkg = JarvisAccess.resolveKnownPackage(appQuery)
            val intent = knownPkg?.let { pm.getLaunchIntentForPackage(it) } ?: run {
                val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                    addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                }
                val match = pm.queryIntentActivities(launcher, 0).firstOrNull {
                    it.loadLabel(pm).toString().contains(appQuery, ignoreCase = true)
                }
                match?.activityInfo?.packageName?.let { pm.getLaunchIntentForPackage(it) }
            }
            if (intent != null) {
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun adjustVolume(direction: Int) {
        try {
            audioManager?.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                direction,
                AudioManager.FLAG_SHOW_UI
            )
        } catch (_: Exception) {
        }
    }

    private suspend fun requireAccessibility(actionLabel: String): JarvisAccess? {
        val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
        if (access == null) {
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Enable Accessibility for $actionLabel")
            onGestureFeedback("Enable SAIM Accessibility in Settings for $actionLabel gesture")
        }
        return access
    }

    private fun dispatchMediaPlayPause(): Boolean = dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)

    private fun dispatchMediaKey(keyCode: Int): Boolean {
        val am = audioManager ?: return false
        return try {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Media key dispatch failed: ${e.message}")
            false
        }
    }

    private fun vibratePulse(durationMs: Long) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (!vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(durationMs)
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "AccessActionExecutor"
    }
}
