package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.automation.RecordedStep
import com.example.automation.TaskTrainingManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

data class ScreenNodeSnapshot(
    val index: Int,
    val viewId: String,
    val label: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val centerX: Int,
    val centerY: Int,
    val normX: Float,
    val normY: Float
)

data class LiveScreenState(
    val packageName: String = "",
    val appLabel: String = "Unknown",
    val isHomeScreen: Boolean = false,
    val nodes: List<ScreenNodeSnapshot> = emptyList(),
    val screenHash: Int = 0,
    val updatedAtMs: Long = 0L
) {
    fun toPromptTree(): String {
        if (nodes.isEmpty()) return "(empty accessibility tree)"
        return nodes.joinToString("\n") { n ->
            val flags = buildString {
                if (n.clickable) append("c")
                if (n.editable) append("e")
                if (n.scrollable) append("s")
            }.ifBlank { "-" }
            "${n.index} | ${n.label} | $flags | ${n.centerX},${n.centerY} | ${n.viewId}"
        }
    }
}

class JarvisAccess : AccessibilityService() {

    private var cachedNodes: List<AccessibilityNodeInfo> = emptyList()
    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val appLabelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile
    private var lastTreeRefreshMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        refreshScreenTree()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        screenshotExecutor.shutdownNow()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        val type = event.eventType

        // Continuous Screen Watcher: record user actions immediately while Watch & Learn is active
        if (TaskTrainingManager.isRecording.value && pkg.isNotBlank() && pkg != packageName) {
            captureTrainingEvent(event, pkg)
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastTreeRefreshMs = System.currentTimeMillis()
            val state = refreshScreenTree(pkgHint = pkg)
            if (pkg.isNotBlank() && pkg != packageName) {
                onAppChangedCallback?.invoke(pkg, state.appLabel)
            }
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            val now = System.currentTimeMillis()
            val minInterval = if (pkg == packageName) 600L else 350L
            if (now - lastTreeRefreshMs >= minInterval) {
                lastTreeRefreshMs = now
                refreshScreenTree(pkgHint = pkg)
            }
        }
    }

    private fun captureTrainingEvent(event: AccessibilityEvent, pkg: String) {
        val appLabel = resolveAppLabel(pkg)
        val source = try { event.source } catch (_: Exception) { null }
        val bounds = Rect()
        source?.getBoundsInScreen(bounds)
        val dm = resources.displayMetrics
        val normX = if (!bounds.isEmpty && dm.widthPixels > 0) {
            bounds.centerX().toFloat() / dm.widthPixels.toFloat()
        } else 0.5f
        val normY = if (!bounds.isEmpty && dm.heightPixels > 0) {
            bounds.centerY().toFloat() / dm.heightPixels.toFloat()
        } else 0.5f

        val viewId = source?.viewIdResourceName?.substringAfterLast("/") ?: ""
        val nodeText = (source?.text ?: event.text?.firstOrNull() ?: "").toString().trim()
        val contentDesc = (source?.contentDescription ?: event.contentDescription ?: "").toString().trim()

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                TaskTrainingManager.recordStep(
                    RecordedStep(
                        action = "OPEN_APP",
                        packageName = pkg,
                        appLabel = appLabel,
                        text = appLabel
                    )
                )
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                TaskTrainingManager.recordStep(
                    RecordedStep(
                        action = "TAP",
                        packageName = pkg,
                        appLabel = appLabel,
                        viewId = viewId,
                        text = nodeText,
                        contentDesc = contentDesc,
                        normX = normX,
                        normY = normY
                    )
                )
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val typed = event.text?.joinToString("")?.trim().orEmpty()
                if (typed.isNotBlank()) {
                    TaskTrainingManager.recordStep(
                        RecordedStep(
                            action = "TYPE",
                            packageName = pkg,
                            appLabel = appLabel,
                            viewId = viewId,
                            text = nodeText,
                            contentDesc = contentDesc,
                            inputText = typed,
                            normX = normX,
                            normY = normY
                        )
                    )
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val dir = if (event.scrollDeltaY >= 0) "DOWN" else "UP"
                TaskTrainingManager.recordStep(
                    RecordedStep(
                        action = "SCROLL",
                        packageName = pkg,
                        appLabel = appLabel,
                        inputText = dir
                    )
                )
            }
        }
    }

    fun refreshScreenTree(pkgHint: String = ""): LiveScreenState {
        val root = try { rootInActiveWindow } catch (_: Exception) { null }
        val pkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: pkgHint
        val isHome = isLauncherPackage(pkg)
        val label = when {
            pkg == packageName -> "Jarvis"
            isHome -> "HOME SCREEN"
            pkg.isNotBlank() -> resolveAppLabel(pkg)
            else -> "Unknown"
        }

        val dm = resources.displayMetrics
        val sw = dm.widthPixels.coerceAtLeast(1)
        val sh = dm.heightPixels.coerceAtLeast(1)
        val nodeInfos = mutableListOf<AccessibilityNodeInfo>()
        val snapshots = mutableListOf<ScreenNodeSnapshot>()

        if (root != null) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty() && snapshots.size < 120) {
                val node = queue.removeFirst()
                node.refresh()
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val visible = node.isVisibleToUser && !rect.isEmpty &&
                    rect.right > 0 && rect.bottom > 0 && rect.left < sw && rect.top < sh
                if (visible) {
                    val textStr = node.text?.toString()?.trim().orEmpty()
                    val descStr = node.contentDescription?.toString()?.trim().orEmpty()
                    val hintStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString()?.trim().orEmpty()
                    } else ""
                    val combinedLabel = listOf(textStr, descStr, hintStr)
                        .firstOrNull { it.isNotBlank() }
                        ?.take(64)
                        .orEmpty()
                    val important = node.isClickable || node.isEditable || node.isScrollable || combinedLabel.isNotBlank()
                    if (important) {
                        val idx = snapshots.size
                        nodeInfos.add(node)
                        snapshots.add(
                            ScreenNodeSnapshot(
                                index = idx,
                                viewId = node.viewIdResourceName?.substringAfterLast("/") ?: "",
                                label = combinedLabel.ifBlank { node.className?.toString()?.substringAfterLast(".") ?: "view" },
                                clickable = node.isClickable,
                                editable = node.isEditable,
                                scrollable = node.isScrollable,
                                centerX = rect.centerX(),
                                centerY = rect.centerY(),
                                normX = (rect.centerX().toFloat() / sw).coerceIn(0f, 1f),
                                normY = (rect.centerY().toFloat() / sh).coerceIn(0f, 1f)
                            )
                        )
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
        }

        cachedNodes = nodeInfos
        val hash = (pkg.hashCode() * 31) + snapshots.take(30).sumOf {
            it.label.hashCode() + it.centerX * 7 + it.centerY * 13
        }
        val state = LiveScreenState(
            packageName = pkg,
            appLabel = label,
            isHomeScreen = isHome,
            nodes = snapshots,
            screenHash = hash,
            updatedAtMs = System.currentTimeMillis()
        )
        _liveState.value = state
        return state
    }

    suspend fun waitForSettle(maxMs: Long = 1600L): LiveScreenState {
        val start = System.currentTimeMillis()
        var prevHash = refreshScreenTree().screenHash
        delay(80L)
        while (System.currentTimeMillis() - start < maxMs) {
            val next = refreshScreenTree()
            if (next.screenHash == prevHash && next.nodes.isNotEmpty()) {
                return next
            }
            prevHash = next.screenHash
            delay(50L)
        }
        return refreshScreenTree()
    }

    fun tapNode(index: Int): Boolean {
        val node = cachedNodes.getOrNull(index) ?: return false
        node.refresh()
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        while (parent != null) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        val snap = _liveState.value.nodes.getOrNull(index) ?: return false
        return tapNormalized(snap.normX, snap.normY)
    }

    fun tapByHint(viewId: String, text: String, desc: String, normX: Float, normY: Float): Boolean {
        val state = refreshScreenTree()
        val match = state.nodes.firstOrNull { n ->
            (text.isNotBlank() && n.label.equals(text, ignoreCase = true)) ||
                (desc.isNotBlank() && n.label.equals(desc, ignoreCase = true)) ||
                (viewId.isNotBlank() && n.viewId.equals(viewId, ignoreCase = true) && n.clickable)
        } ?: state.nodes.firstOrNull { n ->
            (text.isNotBlank() && n.label.contains(text, ignoreCase = true)) ||
                (desc.isNotBlank() && n.label.contains(desc, ignoreCase = true))
        }

        if (match != null) {
            if (tapNode(match.index)) return true
        }
        return tapNormalized(normX, normY)
    }

    fun typeIntoNode(index: Int, value: String): Boolean {
        val node = cachedNodes.getOrNull(index) ?: return false
        node.refresh()
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true

        // Clipboard paste fallback
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("jarvis_input", value))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Exception) {
            false
        }
    }

    fun typeByHint(viewId: String, hintText: String, value: String, normX: Float, normY: Float): Boolean {
        val state = refreshScreenTree()
        val match = state.nodes.firstOrNull { n ->
            n.editable && (
                (viewId.isNotBlank() && n.viewId.equals(viewId, ignoreCase = true)) ||
                    (hintText.isNotBlank() && n.label.contains(hintText, ignoreCase = true))
                )
        } ?: state.nodes.firstOrNull { it.editable }
        if (match != null) {
            return typeIntoNode(match.index, value)
        }
        tapNormalized(normX, normY)
        val afterTap = refreshScreenTree()
        val focused = afterTap.nodes.firstOrNull { it.editable } ?: return false
        return typeIntoNode(focused.index, value)
    }

    fun tapNormalized(nx: Float, ny: Float): Boolean {
        val dm = resources.displayMetrics
        val x = (nx.coerceIn(0.02f, 0.98f) * dm.widthPixels)
        val y = (ny.coerceIn(0.02f, 0.98f) * dm.heightPixels)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun longPressNormalized(nx: Float, ny: Float): Boolean {
        val dm = resources.displayMetrics
        val x = (nx.coerceIn(0.02f, 0.98f) * dm.widthPixels)
        val y = (ny.coerceIn(0.02f, 0.98f) * dm.heightPixels)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun dragNormalized(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280L): Boolean {
        val dm = resources.displayMetrics
        val path = Path().apply {
            moveTo(x1.coerceIn(0.05f, 0.95f) * dm.widthPixels, y1.coerceIn(0.05f, 0.95f) * dm.heightPixels)
            lineTo(x2.coerceIn(0.05f, 0.95f) * dm.widthPixels, y2.coerceIn(0.05f, 0.95f) * dm.heightPixels)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun scrollDirection(direction: String): Boolean {
        return when (direction.uppercase()) {
            "DOWN", "NEXT" -> dragNormalized(0.5f, 0.76f, 0.5f, 0.25f, 240L)
            "UP", "PREV" -> dragNormalized(0.5f, 0.25f, 0.5f, 0.76f, 240L)
            "LEFT" -> dragNormalized(0.82f, 0.5f, 0.18f, 0.5f, 220L)
            "RIGHT" -> dragNormalized(0.18f, 0.5f, 0.82f, 0.5f, 220L)
            else -> dragNormalized(0.5f, 0.75f, 0.5f, 0.25f, 240L)
        }
    }

    fun globalActionByName(name: String): Boolean {
        return when (name.uppercase()) {
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "LOCK" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else false
            "SCREENSHOT" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            } else false
            else -> false
        }
    }

    suspend fun launchAppWithFallback(appQuery: String): Boolean {
        wakeScreenIfNeeded()
        val queryLower = appQuery.lowercase().trim()
        val cleanQuery = queryLower
            .replace(Regex("(?i)\\b(kholo|open|chalao|app|please)\\b"), "")
            .trim()

        val knownPackages = mapOf(
            "whatsapp" to "com.whatsapp",
            "pinterest" to "com.pinterest",
            "instagram" to "com.instagram.android",
            "youtube" to "com.google.android.youtube",
            "telegram" to "org.telegram.messenger",
            "spotify" to "com.spotify.music",
            "chrome" to "com.android.chrome",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "camera" to "com.android.camera",
            "settings" to "com.android.settings",
            "phone" to "com.google.android.dialer",
            "messages" to "com.google.android.apps.messaging",
            "facebook" to "com.facebook.katana",
            "twitter" to "com.twitter.android",
            "X" to "com.twitter.android",
            "snapchat" to "com.snapchat.android"
        )

        val directPkg = knownPackages.entries.firstOrNull { (k, _) ->
            cleanQuery.contains(k) || k.contains(cleanQuery)
        }?.value

        val pm = packageManager
        if (directPkg != null) {
            val intent = pm.getLaunchIntentForPackage(directPkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            if (intent != null) {
                try {
                    startActivity(intent)
                    delay(550L)
                    if (refreshScreenTree().packageName == directPkg) return true
                } catch (_: Exception) {
                }
            }
        }

        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            label == cleanQuery || label == queryLower ||
                it.activityInfo.packageName.lowercase().contains(cleanQuery)
        } ?: apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            label.contains(cleanQuery) || cleanQuery.contains(label)
        } ?: return false

        val targetPkg = match.activityInfo.packageName
        val targetLabel = match.loadLabel(pm).toString()
        val launchIntent = pm.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        if (launchIntent != null) {
            try {
                startActivity(launchIntent)
                delay(550L)
                if (refreshScreenTree().packageName == targetPkg) return true
            } catch (_: Exception) {
            }
        }

        // Android 15 background-launch fallback via HOME UI click
        performGlobalAction(GLOBAL_ACTION_HOME)
        delay(350L)
        val homeState = refreshScreenTree()
        val iconNode = homeState.nodes.firstOrNull {
            it.label.contains(targetLabel, ignoreCase = true) || it.label.contains(cleanQuery, ignoreCase = true)
        }
        if (iconNode != null && tapNode(iconNode.index)) {
            delay(450L)
            return true
        }
        // Swipe up for app drawer and search
        scrollDirection("DOWN")
        delay(350L)
        val drawerState = refreshScreenTree()
        val drawerMatch = drawerState.nodes.firstOrNull {
            it.label.contains(targetLabel, ignoreCase = true) || it.label.contains(cleanQuery, ignoreCase = true)
        }
        return if (drawerMatch != null) tapNode(drawerMatch.index) else false
    }

    suspend fun captureScreenBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val deferred = CompletableDeferred<Bitmap?>()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val bmp = try {
                            Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )?.copy(Bitmap.Config.ARGB_8888, false)
                        } catch (_: Exception) {
                            null
                        } finally {
                            screenshot.hardwareBuffer.close()
                        }
                        deferred.complete(bmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        deferred.complete(null)
                    }
                }
            )
        } catch (_: Exception) {
            deferred.complete(null)
        }
        return withTimeoutOrNull(2500L) { deferred.await() }
    }

    @Suppress("DEPRECATION")
    fun wakeScreenIfNeeded() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "jarvis:wakeup"
                )
                wl.acquire(2500L)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        appLabelCache[pkg]?.let { return it }
        val resolved = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg.substringAfterLast(".")
        }
        appLabelCache[pkg] = resolved
        return resolved
    }

    private fun isLauncherPackage(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return pkg.contains("launcher", ignoreCase = true) ||
            pkg == "com.google.android.apps.nexuslauncher" ||
            pkg == "com.sec.android.app.launcher" ||
            pkg == "com.miui.home" ||
            pkg == "com.oneplus.launcher"
    }

    companion object {
        @Volatile
        var instance: JarvisAccess? = null
            private set

        var onAppChangedCallback: ((String, String) -> Unit)? = null

        private val _liveState = MutableStateFlow(LiveScreenState())
        val liveState: StateFlow<LiveScreenState> = _liveState.asStateFlow()
    }
}
