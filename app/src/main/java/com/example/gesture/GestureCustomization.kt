package com.example.gesture

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Every phone / assistant action a built-in or custom hand gesture can trigger.
 */
enum class GestureTargetAction(
    val key: String,
    val label: String,
    val needsPayload: Boolean = false,
    val payloadHint: String = ""
) {
    TAP_CURSOR("TAP_CURSOR", "Tap at Air Cursor"),
    LONG_PRESS_CURSOR("LONG_PRESS_CURSOR", "Long Press at Cursor"),
    BACK("BACK", "Go Back"),
    HOME("HOME", "Go Home & Mute Mic"),
    RECENTS("RECENTS", "Recent Apps"),
    SCROLL_DOWN("SCROLL_DOWN", "Scroll Down"),
    SCROLL_UP("SCROLL_UP", "Scroll Up"),
    NOTIFICATIONS("NOTIFICATIONS", "Notifications Shade"),
    QUICK_SETTINGS("QUICK_SETTINGS", "Quick Settings"),
    SCREENSHOT("SCREENSHOT", "Take Screenshot"),
    VOLUME_UP("VOLUME_UP", "Volume Up"),
    VOLUME_DOWN("VOLUME_DOWN", "Volume Down"),
    MEDIA_PLAY_PAUSE("MEDIA_PLAY_PAUSE", "Media Play / Pause"),
    MEDIA_NEXT("MEDIA_NEXT", "Next Track"),
    WAKE_ASSISTANT("WAKE_ASSISTANT", "Wake Voice Assistant"),
    OPEN_APP("OPEN_APP", "Open App", needsPayload = true, payloadHint = "App name (e.g. WhatsApp, YouTube)"),
    RUN_COMMAND("RUN_COMMAND", "Run SAIM Command", needsPayload = true, payloadHint = "Command (e.g. unread messages padho)"),
    DISABLED("DISABLED", "Disabled (Off)");

    companion object {
        fun fromKey(key: String?): GestureTargetAction? =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) }
    }
}

/**
 * Built-in gesture slots whose action can be edited/remapped or disabled by the user.
 */
enum class GesturePoseSlot(
    val key: String,
    val title: String,
    val poseHint: String,
    val defaultAction: GestureTargetAction
) {
    PINCH_INDEX("PINCH_INDEX", "Index + Thumb Pinch", "Touch Thumb tip to Index tip", GestureTargetAction.TAP_CURSOR),
    PINCH_MIDDLE("PINCH_MIDDLE", "Middle + Thumb Pinch", "Aim with Index, pinch Thumb + Middle", GestureTargetAction.LONG_PRESS_CURSOR),
    OPEN_PALM("OPEN_PALM", "Open Palm (0.8s)", "Show all 5 fingers open", GestureTargetAction.WAKE_ASSISTANT),
    CLOSED_FIST("CLOSED_FIST", "Closed Fist (0.8s)", "Curl all 5 fingers into a fist", GestureTargetAction.HOME),
    SWIPE_LEFT("SWIPE_LEFT", "Swipe Left", "Point Index & swipe left quickly", GestureTargetAction.BACK),
    SWIPE_RIGHT("SWIPE_RIGHT", "Swipe Right", "Point Index & swipe right quickly", GestureTargetAction.RECENTS),
    SWIPE_UP("SWIPE_UP", "Swipe Up", "Point Index & swipe up quickly", GestureTargetAction.SCROLL_DOWN),
    SWIPE_DOWN("SWIPE_DOWN", "Swipe Down", "Point Index & swipe down quickly", GestureTargetAction.SCROLL_UP),
    PEACE_TWO("PEACE_TWO", "Peace Sign (2 Fingers)", "Hold Index + Middle in V shape", GestureTargetAction.NOTIFICATIONS),
    THREE_FINGERS("THREE_FINGERS", "Three Fingers Up", "Hold Index + Middle + Ring up", GestureTargetAction.QUICK_SETTINGS),
    FOUR_FINGERS("FOUR_FINGERS", "Four Fingers Up", "Hold 4 fingers up, Thumb tucked", GestureTargetAction.SCREENSHOT),
    THUMBS_UP("THUMBS_UP", "Thumbs Up", "Point Thumb up, fingers curled", GestureTargetAction.VOLUME_UP),
    SHAKA("SHAKA", "Shaka (Thumb + Pinky)", "Extend Thumb & Pinky only", GestureTargetAction.VOLUME_DOWN);

    companion object {
        fun fromKey(key: String?): GesturePoseSlot? =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) }
    }
}

/**
 * Additional distinct hand poses users can bind when creating new custom gestures.
 */
enum class CustomHandPose(
    val key: String,
    val title: String,
    val guide: String,
    val defaultHoldMs: Long = 550L
) {
    ROCK_HORNS("ROCK_HORNS", "Rock / Horns (Index + Pinky)", "Extend Index + Pinky, curl Middle + Ring", 600L),
    FINGER_GUN("FINGER_GUN", "Finger Gun (Thumb + Index)", "Extend Thumb + Index L-shape, hold steady", 600L),
    SPIDERMAN_WEB("SPIDERMAN_WEB", "Spider Pose (Thumb+Index+Pinky)", "Extend Thumb, Index & Pinky, curl Middle+Ring", 600L),
    RING_PINCH("RING_PINCH", "Thumb + Ring Pinch", "Touch Thumb tip to Ring tip", 120L),
    PINKY_PINCH("PINKY_PINCH", "Thumb + Pinky Pinch", "Touch Thumb tip to Pinky tip", 120L),
    PINKY_UP("PINKY_UP", "Pinky Only Up", "Raise Pinky finger alone, curl others", 650L);

    companion object {
        fun fromKey(key: String?): CustomHandPose? =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) }
    }
}

data class GestureOverrideEntry(
    val slotKey: String,
    val actionKey: String,
    val payload: String = ""
)

data class CustomGestureRule(
    val id: String,
    val name: String,
    val poseKey: String,
    val actionKey: String,
    val payload: String = "",
    val holdMs: Long = 600L,
    val enabled: Boolean = true
)

object GestureCustomizationCodec {

    private fun enc(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name())

    private fun dec(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)

    fun encodeOverrides(map: Map<String, GestureOverrideEntry>): String {
        if (map.isEmpty()) return ""
        return map.values.joinToString(";") { entry ->
            "${enc(entry.slotKey)}|${enc(entry.actionKey)}|${enc(entry.payload)}"
        }
    }

    fun decodeOverrides(raw: String?): Map<String, GestureOverrideEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, GestureOverrideEntry>()
        raw.split(";").forEach { item ->
            if (item.isBlank()) return@forEach
            val parts = item.split("|")
            if (parts.size >= 2) {
                val slotKey = dec(parts[0])
                val actionKey = dec(parts[1])
                val payload = if (parts.size >= 3) dec(parts[2]) else ""
                if (GesturePoseSlot.fromKey(slotKey) != null && GestureTargetAction.fromKey(actionKey) != null) {
                    result[slotKey] = GestureOverrideEntry(slotKey, actionKey, payload)
                }
            }
        }
        return result
    }

    fun encodeCustomRules(rules: List<CustomGestureRule>): String {
        if (rules.isEmpty()) return ""
        return rules.joinToString(";") { r ->
            listOf(
                enc(r.id),
                enc(r.name),
                enc(r.poseKey),
                enc(r.actionKey),
                enc(r.payload),
                r.holdMs.toString(),
                r.enabled.toString()
            ).joinToString("|")
        }
    }

    fun decodeCustomRules(raw: String?): List<CustomGestureRule> {
        if (raw.isNullOrBlank()) return emptyList()
        val list = mutableListOf<CustomGestureRule>()
        raw.split(";").forEach { item ->
            if (item.isBlank()) return@forEach
            val parts = item.split("|")
            if (parts.size >= 4) {
                val id = dec(parts[0]).ifBlank { "cg_${list.size + 1}" }
                val name = dec(parts[1]).ifBlank { "Custom Gesture" }
                val poseKey = dec(parts[2])
                val actionKey = dec(parts[3])
                val payload = if (parts.size >= 5) dec(parts[4]) else ""
                val holdMs = parts.getOrNull(5)?.toLongOrNull()?.coerceIn(100L, 2500L) ?: 600L
                val enabled = parts.getOrNull(6)?.toBooleanStrictOrNull() ?: true
                if (CustomHandPose.fromKey(poseKey) != null && GestureTargetAction.fromKey(actionKey) != null) {
                    list.add(CustomGestureRule(id, name, poseKey, actionKey, payload, holdMs, enabled))
                }
            }
        }
        return list
    }

    fun formatActionSummary(action: GestureTargetAction, payload: String): String {
        return when {
            action.needsPayload && payload.isNotBlank() -> "${action.label}: ${payload.trim()}"
            else -> action.label
        }
    }
}
