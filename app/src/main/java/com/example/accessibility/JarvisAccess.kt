package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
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
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.automation.RecordedStep
import com.example.automation.TaskTrainingManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class ScreenNodeSnapshot(
    val index: Int,
    val viewId: String,
    val className: String = "",
    val nodeText: String = "",
    val contentDescription: String = "",
    val label: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val centerX: Int,
    val centerY: Int,
    val normX: Float,
    val normY: Float,
    val focused: Boolean = false,
    val typedText: String = "",
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true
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
                if (n.focused) append("f")
                if (n.checkable) append(if (n.checked) ",chk=ON" else ",chk=OFF")
                if (n.selected) append(",sel")
                if (!n.enabled) append(",dis")
            }.ifBlank { "-" }
            val clsPart = n.className.takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
            val descPart = if (n.contentDescription.isNotBlank() && !n.contentDescription.equals(n.label, ignoreCase = true)) {
                " [desc=\"${n.contentDescription.take(36)}\"]"
            } else ""
            val typedPart = if (n.editable && n.typedText.isNotBlank()) " [typed=\"${n.typedText.take(32)}\"]" else ""
            "${n.index} | ${n.label}$descPart$typedPart$clsPart | $flags | ${n.centerX},${n.centerY} | ${n.viewId}"
        }
    }
}

class JarvisAccess : AccessibilityService() {

    private var cachedNodes: List<AccessibilityNodeInfo> = emptyList()
    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val treeRefreshExecutor = Executors.newSingleThreadExecutor()
    private val treeRefreshPending = AtomicBoolean(false)
    private val treeLock = Any()
    private val appLabelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile
    private var lastTreeRefreshMs = 0L
    @Volatile
    private var lastForegroundPkg = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        scheduleBackgroundTreeRefresh("")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        screenshotExecutor.shutdownNow()
        treeRefreshExecutor.shutdownNow()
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
            if (pkg.isNotBlank() && pkg != packageName && pkg != lastForegroundPkg) {
                lastForegroundPkg = pkg
                val cachedLabel = appLabelCache[pkg]
                if (cachedLabel != null) {
                    onAppChangedCallback?.invoke(pkg, cachedLabel)
                } else {
                    treeRefreshExecutor.execute {
                        runCatching { onAppChangedCallback?.invoke(pkg, resolveAppLabel(pkg)) }
                    }
                }
            }
            scheduleBackgroundTreeRefresh(pkg)
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            if (!isAgentLoopActive && !TaskTrainingManager.isRecording.value) return
            val now = System.currentTimeMillis()
            val minInterval = if (pkg == packageName) 600L else 420L
            if (now - lastTreeRefreshMs >= minInterval) {
                lastTreeRefreshMs = now
                scheduleBackgroundTreeRefresh(pkg)
            }
        }
    }

    private fun scheduleBackgroundTreeRefresh(pkgHint: String) {
        if (!treeRefreshPending.compareAndSet(false, true)) return
        try {
            treeRefreshExecutor.execute {
                try {
                    refreshScreenTree(pkgHint = pkgHint)
                } catch (_: Exception) {
                } finally {
                    treeRefreshPending.set(false)
                }
            }
        } catch (_: Exception) {
            treeRefreshPending.set(false)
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
                val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && event.scrollDeltaY < 0) "UP" else "DOWN"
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

    private fun isCandidateControlWindow(win: AccessibilityWindowInfo): Boolean {
        val root = win.root ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return false
        if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
            win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
        ) {
            return false
        }
        if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
            return true
        }
        return win.type == AccessibilityWindowInfo.TYPE_SYSTEM && (
            pkg.contains("permission", ignoreCase = true) ||
                pkg == "com.android.systemui" ||
                pkg == "android" ||
                pkg.contains("packageinstaller", ignoreCase = true)
            )
    }

    private fun resolveBestActiveRoot(): AccessibilityNodeInfo? {
        val active = try { rootInActiveWindow } catch (_: Exception) { null }
        val activePkg = active?.packageName?.toString().orEmpty()
        val winList = try { windows } catch (_: Exception) { null }

        if (isAgentLoopActive && !winList.isNullOrEmpty()) {
            val candidates = winList
                .filter { isCandidateControlWindow(it) }
                .sortedByDescending { it.layer }
            val dialogOrFocused = candidates.firstOrNull { it.isFocused && it.isActive }
                ?: candidates.firstOrNull { it.isFocused || it.isActive }
                ?: candidates.firstOrNull()
            if (dialogOrFocused?.root != null) return dialogOrFocused.root
        }

        val preferExternal = isAgentLoopActive && activePkg == packageName
        if (active != null && !preferExternal) {
            return active
        }
        if (!winList.isNullOrEmpty()) {
            val externalRoot = winList
                .filter { isCandidateControlWindow(it) }
                .sortedByDescending { it.layer }
                .firstOrNull()
                ?.root
            if (externalRoot != null) return externalRoot
            val anyRoot = winList.lastOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null
            }?.root ?: winList.lastOrNull { it.root != null }?.root
            if (anyRoot != null) return anyRoot
        }
        return active
    }

    private fun collectDescendantSummary(root: AccessibilityNodeInfo, limitParts: Int = 4): String {
        val parts = mutableListOf<String>()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { q.add(it) }
        }
        var visited = 0
        while (q.isNotEmpty() && parts.size < limitParts && visited < 26) {
            val c = q.removeFirst()
            visited++
            val t = c.text?.toString()?.trim().orEmpty()
            val d = c.contentDescription?.toString()?.trim().orEmpty()
            val piece = t.ifBlank { d }.take(36)
            if (piece.isNotBlank() && parts.none { it.equals(piece, ignoreCase = true) }) {
                parts.add(piece)
            }
            for (i in 0 until c.childCount) {
                c.getChild(i)?.let { q.add(it) }
            }
        }
        return parts.joinToString(" · ").take(80)
    }

    fun refreshScreenTree(pkgHint: String = ""): LiveScreenState = synchronized(treeLock) {
        val root = resolveBestActiveRoot()
        val pkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: pkgHint
        val isHome = isLauncherPackage(pkg)
        val label = when {
            pkg == packageName -> "SAIM"
            isHome -> "HOME SCREEN"
            pkg.isNotBlank() -> resolveAppLabel(pkg)
            else -> "Unknown"
        }

        val (swRaw, shRaw) = getScreenSizePx()
        val sw = swRaw.coerceAtLeast(1)
        val sh = shRaw.coerceAtLeast(1)
        val nodeInfos = mutableListOf<AccessibilityNodeInfo>()
        val snapshots = mutableListOf<ScreenNodeSnapshot>()

        if (root != null) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty() && snapshots.size < 240) {
                val node = queue.removeFirst()
                if (!node.refresh()) continue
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
                    val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
                    val actualTyped = if (node.isEditable && !showingHint && textStr != hintStr) textStr else ""

                    var combinedLabel = listOf(textStr, descStr, hintStr)
                        .firstOrNull { it.isNotBlank() }
                        ?.take(64)
                        .orEmpty()
                    if (combinedLabel.isBlank() && (node.isClickable || node.isEditable)) {
                        combinedLabel = collectDescendantSummary(node)
                    }
                    val important = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable || combinedLabel.isNotBlank()
                    if (important) {
                        val idx = snapshots.size
                        val simpleClass = node.className?.toString()?.substringAfterLast(".") ?: "view"
                        nodeInfos.add(node)
                        snapshots.add(
                            ScreenNodeSnapshot(
                                index = idx,
                                viewId = node.viewIdResourceName?.substringAfterLast("/") ?: "",
                                className = simpleClass,
                                nodeText = textStr.take(64),
                                contentDescription = descStr.take(64),
                                label = combinedLabel.ifBlank { simpleClass },
                                clickable = node.isClickable,
                                editable = node.isEditable,
                                scrollable = node.isScrollable,
                                centerX = rect.centerX(),
                                centerY = rect.centerY(),
                                normX = (rect.centerX().toFloat() / sw).coerceIn(0f, 1f),
                                normY = (rect.centerY().toFloat() / sh).coerceIn(0f, 1f),
                                focused = node.isFocused,
                                typedText = actualTyped.take(40),
                                checkable = node.isCheckable,
                                checked = node.isChecked,
                                selected = node.isSelected,
                                enabled = node.isEnabled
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
        val hash = (pkg.hashCode() * 31) + snapshots.take(50).sumOf {
            it.label.hashCode() +
                it.typedText.hashCode() * 3 +
                (if (it.focused) 19 else 0) +
                (if (it.checked) 37 else 0) +
                (if (it.selected) 53 else 0) +
                it.centerX * 7 +
                it.centerY * 13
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
        return@synchronized state
    }

    suspend fun waitForSettle(maxMs: Long = 1600L, beforeHash: Int? = null): LiveScreenState {
        val start = System.currentTimeMillis()
        // Give Android animations / window transitions time to start before checking stability
        delay(280L)
        var lastState = refreshScreenTree()
        // If we know the hash before the action, wait briefly for the screen to actually transition first
        if (beforeHash != null) {
            val transitionDeadline = start + minOf(950L, maxMs)
            while (lastState.screenHash == beforeHash && System.currentTimeMillis() < transitionDeadline) {
                delay(90L)
                lastState = refreshScreenTree()
            }
        }
        var stableHits = 0
        while (System.currentTimeMillis() - start < maxMs) {
            delay(110L)
            val next = refreshScreenTree()
            if (next.screenHash == lastState.screenHash && next.nodes.isNotEmpty()) {
                stableHits++
                if (stableHits >= 1) return next
            } else {
                stableHits = 0
            }
            lastState = next
        }
        return refreshScreenTree()
    }

    private fun getScreenSizePx(): Pair<Int, Int> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
            val dm = resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        } catch (_: Exception) {
            val dm = resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private suspend fun dispatchGestureAwait(
        gesture: GestureDescription,
        timeoutMs: Long = 1800L
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val mainHandler = Handler(Looper.getMainLooper())
        val dispatched = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (!deferred.isCompleted) deferred.complete(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (!deferred.isCompleted) deferred.complete(false)
                    }
                },
                mainHandler
            )
        } catch (_: Exception) {
            false
        }
        if (!dispatched) return false
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
    }

    suspend fun tapNode(index: Int): Boolean {
        val prevSnap = _liveState.value.nodes.getOrNull(index)
        var node = cachedNodes.getOrNull(index)
        if (node != null && !runCatching { node.refresh() }.getOrDefault(false) && prevSnap != null) {
            val fresh = refreshScreenTree()
            val relocatedIdx = fresh.nodes.indexOfFirst { n ->
                (prevSnap.viewId.isNotBlank() && n.viewId == prevSnap.viewId && n.label == prevSnap.label) ||
                    (prevSnap.label.isNotBlank() && n.label == prevSnap.label && n.clickable == prevSnap.clickable)
            }
            if (relocatedIdx >= 0) {
                node = cachedNodes.getOrNull(relocatedIdx)
            }
        }
        if (node != null) {
            try {
                if (node.refresh()) {
                    if (node.isClickable && node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                    var parent = node.parent
                    var depth = 0
                    while (parent != null && depth < 5) {
                        if (parent.isClickable && parent.isEnabled && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return true
                        }
                        parent = parent.parent
                        depth++
                    }
                }
            } catch (_: Exception) {
            }
        }
        val snap = prevSnap ?: _liveState.value.nodes.getOrNull(index) ?: return false
        return tapNormalized(snap.normX, snap.normY)
    }

    suspend fun clickText(
        query: String,
        fallbackNormX: Float = Float.NaN,
        fallbackNormY: Float = Float.NaN
    ): Boolean {
        val clean = query.trim()
        if (clean.isBlank()) {
            return if (!fallbackNormX.isNaN() && !fallbackNormY.isNaN()) {
                tapNormalized(fallbackNormX, fallbackNormY)
            } else false
        }
        val state = refreshScreenTree()
        val exactMatch = state.nodes.firstOrNull { n ->
            n.nodeText.equals(clean, ignoreCase = true) ||
                n.contentDescription.equals(clean, ignoreCase = true) ||
                n.label.equals(clean, ignoreCase = true)
        }
        val partialClickableMatch = state.nodes.firstOrNull { n ->
            (n.clickable || n.checkable) && (
                n.nodeText.contains(clean, ignoreCase = true) ||
                    n.contentDescription.contains(clean, ignoreCase = true) ||
                    n.label.contains(clean, ignoreCase = true)
                )
        }
        val partialAnyMatch = state.nodes.firstOrNull { n ->
            n.nodeText.contains(clean, ignoreCase = true) ||
                n.contentDescription.contains(clean, ignoreCase = true) ||
                n.label.contains(clean, ignoreCase = true)
        }
        val target = exactMatch ?: partialClickableMatch ?: partialAnyMatch
        if (target != null && tapNode(target.index)) return true
        return if (!fallbackNormX.isNaN() && !fallbackNormY.isNaN()) {
            tapNormalized(fallbackNormX, fallbackNormY)
        } else false
    }

    suspend fun clickCoords(rawX: Float, rawY: Float): Boolean {
        val (sw, sh) = getScreenSizePx()
        val nx = if (rawX > 1.0f && sw > 0) rawX / sw.toFloat() else rawX
        val ny = if (rawY > 1.0f && sh > 0) rawY / sh.toFloat() else rawY
        return tapNormalized(nx, ny)
    }

    suspend fun tapByHint(viewId: String, text: String, desc: String, normX: Float, normY: Float): Boolean {
        val state = refreshScreenTree()
        val match = state.nodes.firstOrNull { n ->
            (text.isNotBlank() && (n.nodeText.equals(text, ignoreCase = true) || n.label.equals(text, ignoreCase = true))) ||
                (desc.isNotBlank() && (n.contentDescription.equals(desc, ignoreCase = true) || n.label.equals(desc, ignoreCase = true))) ||
                (viewId.isNotBlank() && n.viewId.equals(viewId, ignoreCase = true) && n.clickable)
        } ?: state.nodes.firstOrNull { n ->
            (text.isNotBlank() && (n.nodeText.contains(text, ignoreCase = true) || n.label.contains(text, ignoreCase = true))) ||
                (desc.isNotBlank() && (n.contentDescription.contains(desc, ignoreCase = true) || n.label.contains(desc, ignoreCase = true)))
        }

        if (match != null) {
            if (tapNode(match.index)) return true
        }
        return tapNormalized(normX, normY)
    }

    suspend fun typeIntoNode(index: Int, value: String, submit: Boolean = false): Boolean {
        val snap = _liveState.value.nodes.getOrNull(index)
        val node = cachedNodes.getOrNull(index) ?: return false
        val alreadyEditableAndFocused = runCatching {
            node.refresh() && node.isEditable && node.isFocused
        }.getOrDefault(false)
        if (alreadyEditableAndFocused) {
            val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                runCatching { node.isShowingHintText }.getOrDefault(false)
            val currentText = runCatching { node.text?.toString()?.trim().orEmpty() }.getOrDefault("")
            if (!showingHint && currentText == value.trim()) {
                return true
            }
        } else {
            var clickedOk = false
            try {
                node.refresh()
                if (!node.isEditable || !node.isFocused) {
                    clickedOk = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            } catch (_: Exception) {
            }
            if (!clickedOk && snap != null) {
                tapNormalized(snap.normX, snap.normY)
            }
        }
        // After click/focus, some search bars replace the tapped view with the actual focused EditText
        var targetNode = node
        val maxFocusTries = if (runCatching { node.refresh(); node.isEditable }.getOrDefault(false)) 1 else 4
        var triedGestureFocus = false
        for (attempt in 1..maxFocusTries) {
            delay(if (attempt == 1) 160L else 140L)
            val resolved = try {
                val refreshed = refreshScreenTree()
                val focused = resolveBestActiveRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                when {
                    focused != null && focused.isEditable -> focused
                    else -> {
                        node.refresh()
                        if (node.isEditable) {
                            node
                        } else {
                            refreshed.nodes.indexOfFirst { it.editable }
                                .takeIf { it >= 0 }
                                ?.let { cachedNodes.getOrNull(it) }
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
            if (resolved != null) {
                targetNode = resolved
                break
            }
            if (!triedGestureFocus && snap != null) {
                triedGestureFocus = true
                tapNormalized(snap.normX, snap.normY)
            }
        }

        val targetShowingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            runCatching { targetNode.isShowingHintText }.getOrDefault(false)
        val targetExistingText = runCatching { targetNode.text?.toString()?.trim().orEmpty() }.getOrDefault("")
        if (!targetShowingHint && targetExistingText == value.trim()) {
            return true
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        var typedOk = try {
            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Exception) {
            false
        }

        if (!typedOk) {
            typedOk = try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("jarvis_input", value))
                targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (_: Exception) {
                false
            }
        }

        if (typedOk && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            delay(140L)
            try {
                targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {
            }
        }
        return typedOk
    }

    suspend fun typeByHint(
        viewId: String,
        hintText: String,
        value: String,
        normX: Float,
        normY: Float,
        submit: Boolean = false
    ): Boolean {
        val state = refreshScreenTree()
        val match = state.nodes.firstOrNull { n ->
            n.editable && (
                (viewId.isNotBlank() && n.viewId.equals(viewId, ignoreCase = true)) ||
                    (hintText.isNotBlank() && n.label.contains(hintText, ignoreCase = true))
                )
        } ?: state.nodes.firstOrNull { it.editable }
        if (match != null) {
            if (typeIntoNode(match.index, value, submit = submit)) return true
        }
        if (!tapNormalized(normX, normY)) return false
        delay(320L)
        val afterTap = refreshScreenTree()
        val focused = afterTap.nodes.firstOrNull { it.editable } ?: return false
        return typeIntoNode(focused.index, value, submit = submit)
    }

    suspend fun tapNormalized(nx: Float, ny: Float): Boolean {
        val (sw, sh) = getScreenSizePx()
        val x = (nx.coerceIn(0.02f, 0.98f) * sw)
        val y = (ny.coerceIn(0.02f, 0.98f) * sh)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build(), 1400L)
    }

    suspend fun longPressNormalized(nx: Float, ny: Float): Boolean {
        val (sw, sh) = getScreenSizePx()
        val x = (nx.coerceIn(0.02f, 0.98f) * sw)
        val y = (ny.coerceIn(0.02f, 0.98f) * sh)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build(), 2000L)
    }

    suspend fun dragNormalized(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280L): Boolean {
        val (sw, sh) = getScreenSizePx()
        val path = Path().apply {
            moveTo(x1.coerceIn(0.05f, 0.95f) * sw, y1.coerceIn(0.05f, 0.95f) * sh)
            lineTo(x2.coerceIn(0.05f, 0.95f) * sw, y2.coerceIn(0.05f, 0.95f) * sh)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build(), durationMs + 1400L)
    }

    suspend fun scrollDirection(direction: String): Boolean {
        return when (direction.uppercase()) {
            "DOWN", "NEXT" -> dragNormalized(0.5f, 0.76f, 0.5f, 0.25f, 260L)
            "UP", "PREV" -> dragNormalized(0.5f, 0.25f, 0.5f, 0.76f, 260L)
            "LEFT" -> dragNormalized(0.82f, 0.5f, 0.18f, 0.5f, 230L)
            "RIGHT" -> dragNormalized(0.18f, 0.5f, 0.82f, 0.5f, 230L)
            else -> dragNormalized(0.5f, 0.75f, 0.5f, 0.25f, 260L)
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

    private suspend fun tryLaunchAndWaitForForeground(targetPkg: String): Boolean {
        val currentScreen = refreshScreenTree()
        if (currentScreen.packageName == targetPkg) {
            // Already in target app — do NOT relaunch with CLEAR_TOP / RESET_TASK_IF_NEEDED or open search/chat will reset!
            return true
        }
        val pm = packageManager
        val launchIntent = pm.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        } ?: return false
        return try {
            startActivity(launchIntent)
            // Poll up to ~2000ms so slow cold starts don't mistakenly trigger HOME fallback
            repeat(16) {
                delay(125L)
                val current = refreshScreenTree()
                val curPkg = current.packageName
                if (curPkg == targetPkg) return true
                if (curPkg.isNotBlank() && curPkg != packageName && !current.isHomeScreen && it >= 4) {
                    // Some apps trampoline to a related package/splash screen
                    return true
                }
            }
            val finalPkg = refreshScreenTree().packageName
            // If startActivity succeeded and we are not still stuck on SAIM or blank launcher, treat transition as active
            finalPkg != packageName && !isLauncherPackage(finalPkg)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun launchAppByPackageOrQuery(appLabel: String, packageName: String): Boolean {
        if (packageName.isNotBlank() && tryLaunchAndWaitForForeground(packageName)) {
            return true
        }
        return launchAppWithFallback(appLabel.ifBlank { packageName })
    }

    suspend fun launchAppWithFallback(appQuery: String): Boolean {
        wakeScreenIfNeeded()
        val queryLower = appQuery.lowercase().trim()
        val cleanQuery = queryLower
            .replace(Regex("(?i)\\b(kholo|khol|open|chalao|karo|kar|app|please|do)\\b"), " ")
            .replace(Regex("(खोलो|खोल|चलाओ|ओपन|करो|कर दो|ऐप)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { queryLower }

        val directPkg = resolveKnownPackage(cleanQuery) ?: resolveKnownPackage(queryLower)
        if (directPkg != null && tryLaunchAndWaitForForeground(directPkg)) {
            return true
        }

        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val match = apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            label == cleanQuery || label == queryLower ||
                it.activityInfo.packageName.lowercase().contains(cleanQuery)
        } ?: apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            label.contains(cleanQuery) || (label.length >= 3 && cleanQuery.contains(label))
        }

        val targetPkg = match?.activityInfo?.packageName
        val targetLabel = match?.loadLabel(pm)?.toString().orEmpty()
        if (targetPkg != null && tryLaunchAndWaitForForeground(targetPkg)) {
            return true
        }

        // Last-resort launcher UI fallback
        if (cleanQuery.isBlank() && targetLabel.isBlank()) return false
        performGlobalAction(GLOBAL_ACTION_HOME)
        delay(350L)
        val homeState = refreshScreenTree()
        val iconNode = homeState.nodes.firstOrNull {
            (targetLabel.isNotBlank() && it.label.contains(targetLabel, ignoreCase = true)) ||
                it.label.contains(cleanQuery, ignoreCase = true)
        }
        if (iconNode != null && tapNode(iconNode.index)) {
            delay(500L)
            return true
        }
        scrollDirection("DOWN")
        delay(400L)
        val drawerState = refreshScreenTree()
        val drawerMatch = drawerState.nodes.firstOrNull {
            (targetLabel.isNotBlank() && it.label.contains(targetLabel, ignoreCase = true)) ||
                it.label.contains(cleanQuery, ignoreCase = true)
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

    private fun isLauncherPackage(pkg: String): Boolean = Companion.isLauncherPackagePublic(pkg)

    companion object {
        @Volatile
        var instance: JarvisAccess? = null
            private set

        @Volatile
        var isAgentLoopActive: Boolean = false

        var onAppChangedCallback: ((String, String) -> Unit)? = null

        private val _liveState = MutableStateFlow(LiveScreenState())
        val liveState: StateFlow<LiveScreenState> = _liveState.asStateFlow()

        fun isLauncherPackagePublic(pkg: String): Boolean {
            if (pkg.isBlank()) return false
            return pkg.contains("launcher", ignoreCase = true) ||
                pkg == "com.google.android.apps.nexuslauncher" ||
                pkg == "com.sec.android.app.launcher" ||
                pkg == "com.miui.home" ||
                pkg == "com.oneplus.launcher"
        }

        fun isSystemNeutralPackage(pkg: String): Boolean {
            if (pkg.isBlank()) return true
            return isLauncherPackagePublic(pkg) ||
                pkg == "com.android.systemui" ||
                pkg == "android" ||
                pkg.contains("permissioncontroller", ignoreCase = true) ||
                pkg.contains("packageinstaller", ignoreCase = true) ||
                pkg.contains("inputmethod", ignoreCase = true)
        }

        fun isEnabledInSystemSettings(context: Context): Boolean {
            val amHit = runCatching {
                val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                val list = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .orEmpty()
                list.any { info ->
                    val svcPkg = info.resolveInfo?.serviceInfo?.packageName
                    svcPkg == context.packageName || info.id.contains(context.packageName, ignoreCase = true)
                }
            }.getOrDefault(false)
            if (amHit) return true

            return try {
                val services = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                if (services.isBlank()) return false
                val enabled = Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0
                ) == 1
                enabled && (services.contains("${context.packageName}/", ignoreCase = true) ||
                    services.contains("JarvisAccess", ignoreCase = true))
            } catch (_: Exception) {
                false
            }
        }

        suspend fun ensureConnected(context: Context, maxWaitMs: Long = 650L): JarvisAccess? {
            instance?.let { return it }
            if (!isEnabledInSystemSettings(context)) return null
            val steps = (maxWaitMs / 100L).toInt().coerceIn(1, 10)
            repeat(steps) {
                delay(100L)
                instance?.let { return it }
            }
            return instance
        }

        fun diagnoseUnavailable(context: Context): String {
            if (instance != null) return ""
            return if (isEnabledInSystemSettings(context)) {
                "SAIM Accessibility Settings में ON है, लेकिन Android ने service को अस्थायी रूप से disconnect किया हुआ है। Settings -> Accessibility -> SAIM को एक बार OFF करके फिर ON करें।"
            } else {
                "SAIM Accessibility अभी चालू नहीं है। पहले Settings में जाकर SAIM Accessibility ऑन करें।"
            }
        }

        private val KNOWN_APP_PACKAGES = listOf(
            "whatsapp business" to "com.whatsapp.w4b",
            "whatsapp" to "com.whatsapp",
            "व्हाट्सएप" to "com.whatsapp",
            "वाट्सएप" to "com.whatsapp",
            "what's app" to "com.whatsapp",
            "pinterest" to "com.pinterest",
            "पिनटेरेस्ट" to "com.pinterest",
            "messaging" to "com.google.android.apps.messaging",
            "instagram" to "com.instagram.android",
            "इंस्टाग्राम" to "com.instagram.android",
            "इंस्टा" to "com.instagram.android",
            "insta" to "com.instagram.android",
            "youtube" to "com.google.android.youtube",
            "यूट्यूब" to "com.google.android.youtube",
            "telegram" to "org.telegram.messenger",
            "टेलीग्राम" to "org.telegram.messenger",
            "spotify" to "com.spotify.music",
            "स्पॉटीफाई" to "com.spotify.music",
            "chrome" to "com.android.chrome",
            "क्रोम" to "com.android.chrome",
            "gmail" to "com.google.android.gm",
            "जीमेल" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "मैप्स" to "com.google.android.apps.maps",
            "camera" to "com.android.camera",
            "कैमरा" to "com.android.camera",
            "settings" to "com.android.settings",
            "सेटिंग्स" to "com.android.settings",
            "सेटिंग" to "com.android.settings",
            "dialer" to "com.google.android.dialer",
            "phone" to "com.google.android.dialer",
            "फ़ोन" to "com.google.android.dialer",
            "messages" to "com.google.android.apps.messaging",
            "मैसेज" to "com.google.android.apps.messaging",
            "facebook" to "com.facebook.katana",
            "फेसबुक" to "com.facebook.katana",
            "twitter" to "com.twitter.android",
            "snapchat" to "com.snapchat.android",
            "स्नैपचैट" to "com.snapchat.android",
            "amazon" to "in.amazon.mShop.android.shopping",
            "अमेज़न" to "in.amazon.mShop.android.shopping",
            "flipkart" to "com.flipkart.android",
            "फ्लिपकार्ट" to "com.flipkart.android",
            "paytm" to "net.one97.paytm",
            "पेटीएम" to "net.one97.paytm",
            "phonepe" to "com.phonepe.app",
            "फोनपे" to "com.phonepe.app",
            "gpay" to "com.google.android.apps.nbu.paisa.user",
            "google pay" to "com.google.android.apps.nbu.paisa.user",
            "जीपे" to "com.google.android.apps.nbu.paisa.user",
            "photos" to "com.google.android.apps.photos",
            "gallery" to "com.google.android.apps.photos",
            "गैलरी" to "com.google.android.apps.photos",
            "play store" to "com.android.vending",
            "प्ले स्टोर" to "com.android.vending",
            "calculator" to "com.google.android.calculator",
            "कैलकुलेटर" to "com.google.android.calculator",
            "clock" to "com.google.android.deskclock",
            "calendar" to "com.google.android.calendar",
            "कैलेंडर" to "com.google.android.calendar"
        )

        fun resolveKnownPackage(rawQuery: String): String? {
            val q = rawQuery.lowercase().trim()
            if (q.isBlank()) return null
            if (q == "x") return "com.twitter.android"
            return KNOWN_APP_PACKAGES.firstOrNull { (alias, _) -> q == alias }?.second
                ?: KNOWN_APP_PACKAGES.firstOrNull { (alias, _) -> q.contains(alias) }?.second
                ?: KNOWN_APP_PACKAGES.firstOrNull { (alias, _) -> q.length >= 4 && alias.contains(q) }?.second
        }
    }
}
