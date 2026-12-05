package com.example.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class TrackedNotification(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val priority: String, // HIGH, NORMAL, NOISE
    val timestampMs: Long,
    val hasReplyAction: Boolean
)

class JarvisNotif : NotificationListenerService() {

    private val replyActions = mutableMapOf<String, Pair<Notification.Action, RemoteInput>>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        refreshActive()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return
        val tracked = parseSbn(sbn)
        _notifications.update { list ->
            (listOf(tracked) + list.filterNot { it.key == tracked.key }).take(40)
        }
        onNewNotificationCallback?.invoke(tracked)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        replyActions.remove(sbn.key)
        _notifications.update { list -> list.filterNot { it.key == sbn.key } }
    }

    fun refreshActive() {
        val current = try {
            activeNotifications?.mapNotNull {
                if (it.packageName == packageName) null else parseSbn(it)
            }.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        _notifications.value = current.take(40)
    }

    fun replyToNotification(key: String, replyText: String): Boolean {
        val pair = replyActions[key] ?: return false
        val (action, remoteInput) = pair
        return try {
            val intent = Intent()
            val bundle = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            action.actionIntent.send(this, 0, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun parseSbn(sbn: StatusBarNotification): TrackedNotification {
        val extras = sbn.notification.extras
        val title = (
            extras?.getCharSequence(Notification.EXTRA_TITLE)
                ?: extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)
            )?.toString().orEmpty().trim()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val text = bigText.ifBlank { rawText }
        val pkg = sbn.packageName
        val appName = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg.substringAfterLast(".")
        }

        val replyPair = sbn.notification.actions?.firstNotNullOfOrNull { act ->
            val ri = act.remoteInputs?.firstOrNull()
            if (ri != null) act to ri else null
        }
        if (replyPair != null) {
            replyActions[sbn.key] = replyPair
        }

        val priority = classifyPriority(pkg, title, text)
        return TrackedNotification(
            key = sbn.key,
            packageName = pkg,
            appName = appName,
            title = title,
            text = text,
            priority = priority,
            timestampMs = sbn.postTime,
            hasReplyAction = replyPair != null
        )
    }

    private fun classifyPriority(pkg: String, title: String, text: String): String {
        val combined = "$pkg $title $text".lowercase()
        return when {
            pkg.contains("whatsapp") || pkg.contains("dialer") || pkg.contains("messaging") ||
                pkg.contains("calendar") || combined.contains("otp") || combined.contains("debited") ||
                combined.contains("credited") -> "HIGH"
            combined.contains("sale") || combined.contains("offer") || combined.contains("discount") ||
                combined.contains("promo") -> "NOISE"
            else -> "NORMAL"
        }
    }

    companion object {
        @Volatile
        var instance: JarvisNotif? = null
            private set

        var onNewNotificationCallback: ((TrackedNotification) -> Unit)? = null

        private val _notifications = MutableStateFlow<List<TrackedNotification>>(emptyList())
        val notifications: StateFlow<List<TrackedNotification>> = _notifications.asStateFlow()

        fun isEnabledInSettings(context: Context): Boolean {
            return try {
                val enabledListeners = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                enabledListeners.contains(context.packageName, ignoreCase = true)
            } catch (_: Exception) {
                false
            }
        }

        fun requestRebindIfEnabled(context: Context) {
            if (instance != null || !isEnabledInSettings(context)) return
            runCatching {
                requestRebind(ComponentName(context, JarvisNotif::class.java))
            }
        }

        fun buildReadableSummary(): String {
            val list = _notifications.value
            if (list.isEmpty()) return "अभी कोई नई नोटिफिकेशन नहीं है।"
            val meaningful = list.filter { it.title.isNotBlank() || it.text.isNotBlank() }
                .ifEmpty { list }
            val high = meaningful.filter { it.priority == "HIGH" }
            val noiseCount = meaningful.count { it.priority == "NOISE" }
            val top = (if (high.isNotEmpty()) high else meaningful).take(5)
            val lines = top.joinToString("। ") { n ->
                val detail = listOf(n.title, n.text.take(70)).filter { it.isNotBlank() }.joinToString(": ")
                if (detail.isNotBlank()) "${n.appName} से $detail" else "${n.appName} की notification"
            }
            return "${high.size} ज़रूरी और ${(meaningful.size - high.size).coerceAtLeast(0)} बाकी नोटिफिकेशन्स हैं ($noiseCount प्रमोशनल)। $lines"
        }
    }
}
