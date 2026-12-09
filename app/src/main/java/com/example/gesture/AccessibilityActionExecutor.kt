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
}

class AccessibilityActionExecutor(
    private val context: Context,
    private val onWakeAssistant: () -> Unit,
    private val onStopSpeechAndMute: () -> Unit,
    private val onGestureFeedback: (String) -> Unit = {}
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /**
     * Executes the corresponding assistant or OS-level action for a debounced gesture.
     */
    suspend fun execute(action: TouchlessGestureAction): Boolean {
        return try {
            when (action) {
                TouchlessGestureAction.OpenPalmWake -> {
                    vibratePulse(28L)
                    OrbStateBus.setSituation(SituationMood.WAKE, detail = "Gesture: Open Palm Wake")
                    onWakeAssistant()
                    onGestureFeedback("Open Palm -> Assistant awake & listening")
                    true
                }

                TouchlessGestureAction.ClosedFistSleepHome -> {
                    vibratePulse(35L)
                    onStopSpeechAndMute()
                    val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
                    val homeOk = access?.globalActionByName("HOME") ?: false
                    OrbStateBus.setSituation(SituationMood.SLEEPY, detail = "Gesture: Fist Stop & Home")
                    onGestureFeedback(
                        if (homeOk) "Closed Fist -> Mic muted & Home"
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
                    val screenPkg = access?.refreshScreenTree()?.packageName.orEmpty()
                    val onHomeOrSelf = screenPkg.isBlank() ||
                        screenPkg == context.packageName ||
                        JarvisAccess.isLauncherPackagePublic(screenPkg)

                    if (audioManager?.isMusicActive == true && onHomeOrSelf) {
                        val toggled = dispatchMediaPlayPause()
                        OrbStateBus.setSituation(SituationMood.MUSIC, detail = "Gesture: Play/Pause")
                        onGestureFeedback("Pinch -> Media Play/Pause")
                        toggled
                    } else if (access != null) {
                        val tapped = access.tapNormalized(action.cursorX, action.cursorY)
                        if (tapped) {
                            OrbStateBus.setSituation(SituationMood.TAP, detail = "Gesture: Tap")
                            onGestureFeedback("Pinch -> Tapped screen")
                            true
                        } else {
                            val toggled = dispatchMediaPlayPause()
                            onGestureFeedback("Pinch -> Media Play/Pause")
                            toggled
                        }
                    } else {
                        val toggled = dispatchMediaPlayPause()
                        OrbStateBus.setSituation(SituationMood.MUSIC, detail = "Gesture: Play/Pause")
                        onGestureFeedback("Pinch -> Media Play/Pause")
                        toggled
                    }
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

    private suspend fun requireAccessibility(actionLabel: String): JarvisAccess? {
        val access = JarvisAccess.ensureConnected(context, maxWaitMs = 250L)
        if (access == null) {
            OrbStateBus.setSituation(SituationMood.CAUTION, detail = "Enable Accessibility for $actionLabel")
            onGestureFeedback("Enable SAIM Accessibility in Settings for $actionLabel gesture")
        }
        return access
    }

    private fun dispatchMediaPlayPause(): Boolean {
        val am = audioManager ?: return false
        return try {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0))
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
