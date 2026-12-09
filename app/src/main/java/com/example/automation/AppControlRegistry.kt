package com.example.automation

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.example.accessibility.JarvisAccess
import com.example.data.JarvisRuntimeConfig

enum class AppControlCategory(
    val key: String,
    val title: String,
    val subtitle: String,
    val playbook: String
) {
    MESSAGING(
        key = "MESSAGING",
        title = "Messaging & Chat",
        subtitle = "WhatsApp, Telegram, Messages, Signal, Discord",
        playbook = "Messaging Playbook: Use top Search icon to find contacts with submit=false. Wait for contact row and tap it (ignore 'Ask Meta AI' / suggestions). Inside chat, read latest messages cleanly; to send, type in Message box with submit=false and tap Send button (never Enter/Voice Mic). For unread messages, check 'Unread' filter chip or rows with unread count badges."
    ),
    SOCIAL(
        key = "SOCIAL",
        title = "Social Media & Feeds",
        subtitle = "Instagram, Facebook, Pinterest, X, Snapchat",
        playbook = "Social App Playbook: Use bottom/top Search tab for discovery, tap Search input before typing, submit=true for feeds/tags/pins or submit=false for people/DM lookup. Tap DMs/Inbox icon for messages. Use scroll DOWN/UP smoothly on feeds."
    ),
    VIDEO(
        key = "VIDEO",
        title = "Video & Streaming",
        subtitle = "YouTube, Hotstar, Netflix, Prime Video, MX Player",
        playbook = "Video App Playbook: Tap Search icon/bar -> type query with submit=true -> tap actual video result card (skip Sponsored/Ads). Look for Play, Pause, Next, Like, Subscribe, or Fullscreen controls."
    ),
    MUSIC(
        key = "MUSIC",
        title = "Music & Audio",
        subtitle = "Spotify, YT Music, JioSaavn, Gaana, Wynk",
        playbook = "Music App Playbook: Open Search tab -> type track/artist name -> tap first matching Song card or Play button directly rather than lyrics/menus."
    ),
    BROWSER_SEARCH(
        key = "BROWSER_SEARCH",
        title = "Browsers & Search",
        subtitle = "Chrome, Google, Brave, Firefox, Edge",
        playbook = "Browser Playbook: Tap top URL/Address/Search bar -> type query or URL with submit=true -> wait for page results -> tap target link cleanly."
    ),
    SHOPPING_FOOD(
        key = "SHOPPING_FOOD",
        title = "Shopping & Food Delivery",
        subtitle = "Amazon, Flipkart, Swiggy, Zomato, Blinkit",
        playbook = "Shopping/Food Playbook: Tap top Search bar -> type item with submit=true -> inspect price/rating -> tap 'Add to Cart'. CRITICAL: NEVER tap 'Buy Now', 'Checkout', 'Place Order', or 'Pay' without returning action='confirm' first!"
    ),
    FINANCE_PAY(
        key = "FINANCE_PAY",
        title = "Payments & Banking",
        subtitle = "GPay, PhonePe, Paytm, CRED, Banking apps",
        playbook = "Finance Safety Playbook: Read balance/history cleanly. CRITICAL: NEVER initiate UPI transfer, enter PIN, or tap final 'Pay'/'Send Money' button without returning action='confirm' first!"
    ),
    MAPS_TRAVEL(
        key = "MAPS_TRAVEL",
        title = "Maps, Rides & Travel",
        subtitle = "Google Maps, Uber, Ola, IRCTC, Rapido",
        playbook = "Maps/Travel Playbook: Tap 'Search here'/'Where to' -> type destination with submit=true -> tap matching place/Directions -> return action='confirm' before confirming a paid cab/ticket booking."
    ),
    CALLS_MAIL(
        key = "CALLS_MAIL",
        title = "Phone, Contacts & Mail",
        subtitle = "Dialer, Contacts, Gmail, Outlook, Calendar",
        playbook = "Calls/Mail Playbook: Use Search to find contact/email -> read subject & body cleanly; return action='confirm' before dialing a call or sending an important email."
    ),
    PRODUCTIVITY(
        key = "PRODUCTIVITY",
        title = "Docs, Notes & Media",
        subtitle = "Keep, Drive, Docs, Photos, Gallery, Camera, Files",
        playbook = "Productivity Playbook: Tap '+' / 'New' or Search to locate notes/files. Wait cleanly after camera/save actions."
    ),
    UTILITIES(
        key = "UTILITIES",
        title = "Settings & System Utilities",
        subtitle = "Settings, Clock, Calculator, Play Store",
        playbook = "Utility/Settings Playbook: Check chk=ON/OFF before tapping any toggle switch! In Clock/Alarms, set exact digits carefully; in Settings, use top Search settings when scrolling doesn't show target."
    ),
    OTHER(
        key = "OTHER",
        title = "Other Installed Apps",
        subtitle = "Any other installed app on this phone",
        playbook = "General App Playbook: Inspect visible clickable tabs, Search bars, and list rows carefully from current screen before scrolling or going back."
    );

    companion object {
        fun fromKey(key: String?): AppControlCategory =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: OTHER
    }
}

data class InstalledControlApp(
    val packageName: String,
    val label: String,
    val category: AppControlCategory,
    val hasCustomPlaybook: Boolean = false
)

sealed interface AppControlGateResult {
    data class Allowed(val packageName: String, val label: String, val category: AppControlCategory) : AppControlGateResult
    data class Blocked(val packageName: String, val label: String, val category: AppControlCategory) : AppControlGateResult
}

object AppControlRegistry {

    private val PACKAGE_PLAYBOOKS = mapOf(
        "com.whatsapp" to "WhatsApp Playbook: On main Chats list, top tabs/chips include All/Unread/Favorites/Groups; to read unread messages, tap 'Unread' chip or open chats showing unread count badges. To send message: tap top Search icon -> type contact name (submit=false) -> tap matching contact chat (skip Meta AI/Channels) -> tap bottom 'Message' box -> type message (submit=false) -> tap right green 'Send' button.",
        "com.whatsapp.w4b" to "WhatsApp Business Playbook: Use 'Unread' chip for unread chats, top Search (submit=false) for contact lookup, bottom 'Message' input (submit=false) and Send button.",
        "org.telegram.messenger" to "Telegram Playbook: Tap top-right Search icon -> type username/contact (submit=false) -> tap chat row -> type into 'Message' box (submit=false) -> tap Send icon.",
        "com.google.android.apps.messaging" to "Google Messages Playbook: Tap 'Start chat' or top Search -> pick contact -> type into 'Text message' box -> tap SMS/RCS Send button.",
        "com.instagram.android" to "Instagram Playbook: Bottom bar has Home, Search, Create, Reels, Profile. Top-right Messenger/DM icon opens Chats. For Reels/Profile search use Search tab -> Search input (submit=true).",
        "com.google.android.youtube" to "YouTube Playbook: Tap top Search magnifying glass -> type query with submit=true -> tap first non-ad video title card. Use Play/Pause/Fullscreen/Next/Subscribe buttons cleanly.",
        "com.google.android.apps.youtube.music" to "YT Music Playbook: Tap Search -> type song/artist (submit=true) -> tap Play on Songs section.",
        "com.spotify.music" to "Spotify Playbook: Tap Search tab in bottom nav -> tap 'What do you want to listen to?' -> type song/artist -> tap track row or green Play button.",
        "com.pinterest" to "Pinterest Playbook: Tap bottom Search icon -> tap 'Search for ideas' -> type query with submit=true -> tap pin card.",
        "com.android.chrome" to "Chrome Playbook: Tap address/search bar -> type URL or search query with submit=true -> tap matching web result.",
        "com.google.android.googlequicksearchbox" to "Google Search Playbook: Tap Search bar -> type query with submit=true -> read top card or tap link.",
        "in.amazon.mShop.android.shopping" to "Amazon Playbook: Tap 'Search Amazon.in' bar -> type product with submit=true -> tap product item -> use Add to Cart (NEVER tap Buy Now without confirm).",
        "com.flipkart.android" to "Flipkart Playbook: Tap 'Search for products' bar -> type item with submit=true -> tap product -> use Add to Cart (NEVER Checkout/Pay without confirm).",
        "com.google.android.apps.maps" to "Google Maps Playbook: Tap 'Search here' -> type destination with submit=true -> tap 'Directions' -> tap 'Start'.",
        "com.android.settings" to "Android Settings Playbook: Tap 'Search settings' or scroll cleanly. Always check chk=ON/OFF before tapping any Switch!",
        "com.google.android.gm" to "Gmail Playbook: Look at Inbox/Primary unread emails (bold sender + subject) or tap 'Search in mail'. Return confirm before sending new mail."
    )

    private val KNOWN_PACKAGE_CATEGORIES = mapOf(
        "com.whatsapp" to AppControlCategory.MESSAGING,
        "com.whatsapp.w4b" to AppControlCategory.MESSAGING,
        "org.telegram.messenger" to AppControlCategory.MESSAGING,
        "org.telegram.plus" to AppControlCategory.MESSAGING,
        "com.google.android.apps.messaging" to AppControlCategory.MESSAGING,
        "org.thoughtcrime.securesms" to AppControlCategory.MESSAGING,
        "com.discord" to AppControlCategory.MESSAGING,
        "com.facebook.orca" to AppControlCategory.MESSAGING,
        "com.snapchat.android" to AppControlCategory.MESSAGING,
        "com.truecaller" to AppControlCategory.MESSAGING,
        "com.Slack" to AppControlCategory.MESSAGING,

        "com.instagram.android" to AppControlCategory.SOCIAL,
        "com.facebook.katana" to AppControlCategory.SOCIAL,
        "com.pinterest" to AppControlCategory.SOCIAL,
        "com.twitter.android" to AppControlCategory.SOCIAL,
        "com.instagram.barcelona" to AppControlCategory.SOCIAL,
        "com.reddit.frontpage" to AppControlCategory.SOCIAL,
        "com.linkedin.android" to AppControlCategory.SOCIAL,
        "in.mohalla.sharechat" to AppControlCategory.SOCIAL,

        "com.google.android.youtube" to AppControlCategory.VIDEO,
        "com.google.android.apps.youtube.creator" to AppControlCategory.VIDEO,
        "in.startv.hotstar" to AppControlCategory.VIDEO,
        "com.netflix.mediaclient" to AppControlCategory.VIDEO,
        "com.amazon.avod.thirdpartyclient" to AppControlCategory.VIDEO,
        "com.jio.media.ondemand" to AppControlCategory.VIDEO,
        "com.mxtech.videoplayer.ad" to AppControlCategory.VIDEO,
        "org.videolan.vlc" to AppControlCategory.VIDEO,

        "com.spotify.music" to AppControlCategory.MUSIC,
        "com.google.android.apps.youtube.music" to AppControlCategory.MUSIC,
        "com.jio.media.jiobeats" to AppControlCategory.MUSIC,
        "com.gaana" to AppControlCategory.MUSIC,
        "com.bsbportal.music" to AppControlCategory.MUSIC,
        "com.apple.android.music" to AppControlCategory.MUSIC,
        "com.amazon.mp3" to AppControlCategory.MUSIC,
        "com.sec.android.app.music" to AppControlCategory.MUSIC,

        "com.android.chrome" to AppControlCategory.BROWSER_SEARCH,
        "com.google.android.googlequicksearchbox" to AppControlCategory.BROWSER_SEARCH,
        "com.brave.browser" to AppControlCategory.BROWSER_SEARCH,
        "org.mozilla.firefox" to AppControlCategory.BROWSER_SEARCH,
        "com.microsoft.emmx" to AppControlCategory.BROWSER_SEARCH,
        "com.sec.android.app.sbrowser" to AppControlCategory.BROWSER_SEARCH,

        "in.amazon.mShop.android.shopping" to AppControlCategory.SHOPPING_FOOD,
        "com.flipkart.android" to AppControlCategory.SHOPPING_FOOD,
        "com.myntra.android" to AppControlCategory.SHOPPING_FOOD,
        "com.meesho.supply" to AppControlCategory.SHOPPING_FOOD,
        "in.swiggy.android" to AppControlCategory.SHOPPING_FOOD,
        "com.application.zomato" to AppControlCategory.SHOPPING_FOOD,
        "com.grofers.customerapp" to AppControlCategory.SHOPPING_FOOD,
        "com.zeptoconsumerapp" to AppControlCategory.SHOPPING_FOOD,

        "com.google.android.apps.nbu.paisa.user" to AppControlCategory.FINANCE_PAY,
        "com.phonepe.app" to AppControlCategory.FINANCE_PAY,
        "net.one97.paytm" to AppControlCategory.FINANCE_PAY,
        "in.org.npci.upiapp" to AppControlCategory.FINANCE_PAY,
        "com.dreamplug.androidapp" to AppControlCategory.FINANCE_PAY,

        "com.google.android.apps.maps" to AppControlCategory.MAPS_TRAVEL,
        "com.ubercab" to AppControlCategory.MAPS_TRAVEL,
        "com.olacabs.customer" to AppControlCategory.MAPS_TRAVEL,
        "com.rapido.passenger" to AppControlCategory.MAPS_TRAVEL,
        "cris.org.in.prs.ima" to AppControlCategory.MAPS_TRAVEL,

        "com.google.android.dialer" to AppControlCategory.CALLS_MAIL,
        "com.samsung.android.dialer" to AppControlCategory.CALLS_MAIL,
        "com.google.android.contacts" to AppControlCategory.CALLS_MAIL,
        "com.google.android.gm" to AppControlCategory.CALLS_MAIL,
        "com.microsoft.office.outlook" to AppControlCategory.CALLS_MAIL,
        "com.google.android.calendar" to AppControlCategory.CALLS_MAIL,

        "com.google.android.keep" to AppControlCategory.PRODUCTIVITY,
        "com.google.android.apps.docs" to AppControlCategory.PRODUCTIVITY,
        "com.google.android.apps.photos" to AppControlCategory.PRODUCTIVITY,
        "com.android.camera" to AppControlCategory.PRODUCTIVITY,
        "com.google.android.documentsui" to AppControlCategory.PRODUCTIVITY,

        "com.android.settings" to AppControlCategory.UTILITIES,
        "com.google.android.deskclock" to AppControlCategory.UTILITIES,
        "com.google.android.calculator" to AppControlCategory.UTILITIES,
        "com.android.vending" to AppControlCategory.UTILITIES
    )

    fun loadInstalledLaunchableApps(context: Context): List<InstalledControlApp> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL) }
            .getOrDefault(emptyList())
        val seenPkgs = HashSet<String>()
        val list = mutableListOf<InstalledControlApp>()
        for (ri in resolved) {
            val act = ri.activityInfo ?: continue
            val pkg = act.packageName ?: continue
            if (pkg == context.packageName || !seenPkgs.add(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString().trim() }
                .getOrDefault("")
                .ifBlank { pkg.substringAfterLast(".") }
            val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val cat = classifyApp(pkg, label, appInfo)
            list.add(
                InstalledControlApp(
                    packageName = pkg,
                    label = label,
                    category = cat,
                    hasCustomPlaybook = pkg in PACKAGE_PLAYBOOKS
                )
            )
        }
        return list.sortedWith(compareBy<InstalledControlApp> { it.category.ordinal }.thenBy { it.label.lowercase() })
    }

    fun classifyApp(packageName: String, appLabel: String, appInfo: ApplicationInfo? = null): AppControlCategory {
        KNOWN_PACKAGE_CATEGORIES[packageName]?.let { return it }
        val p = packageName.lowercase()
        val l = appLabel.lowercase()
        val combined = "$p $l"

        when {
            combined.containsAny("whatsapp", "telegram", "signal", "messenger", "sms", "messaging", "chat", "discord", "slack", "snapchat", "viber") ->
                return AppControlCategory.MESSAGING
            combined.containsAny("instagram", "facebook", "pinterest", "twitter", "reddit", "threads", "linkedin", "sharechat", "moj", "josh") ->
                return AppControlCategory.SOCIAL
            combined.containsAny("youtube", "netflix", "hotstar", "prime video", "jiocinema", "mxplayer", "vlc", "sonyliv", "zee5", "video player") ->
                return AppControlCategory.VIDEO
            combined.containsAny("spotify", "music", "saavn", "gaana", "wynk", "audible", "podcast", "radio", "fm") ->
                return AppControlCategory.MUSIC
            combined.containsAny("chrome", "browser", "firefox", "brave", "opera", "edge", "duckduckgo", "google app") ->
                return AppControlCategory.BROWSER_SEARCH
            combined.containsAny("amazon", "flipkart", "myntra", "meesho", "ajio", "swiggy", "zomato", "blinkit", "zepto", "bigbasket", "nykaa", "shop") ->
                return AppControlCategory.SHOPPING_FOOD
            combined.containsAny("paytm", "phonepe", "gpay", "google pay", "bhim", "upi", "bank", "cred", "groww", "zerodha", "wallet", "paisa") ->
                return AppControlCategory.FINANCE_PAY
            combined.containsAny("maps", "uber", "ola", "rapido", "irctc", "makemytrip", "redbus", "metro", "rail", "navigation") ->
                return AppControlCategory.MAPS_TRAVEL
            combined.containsAny("dialer", "phone", "contacts", "gmail", "mail", "outlook", "calendar") ->
                return AppControlCategory.CALLS_MAIL
            combined.containsAny("notes", "keep", "docs", "sheets", "drive", "pdf", "camera", "gallery", "photos", "files", "recorder", "scanner") ->
                return AppControlCategory.PRODUCTIVITY
            combined.containsAny("settings", "clock", "alarm", "calculator", "play store", "vending", "weather", "compass") ->
                return AppControlCategory.UTILITIES
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appInfo != null) {
            return when (appInfo.category) {
                ApplicationInfo.CATEGORY_SOCIAL -> AppControlCategory.SOCIAL
                ApplicationInfo.CATEGORY_VIDEO -> AppControlCategory.VIDEO
                ApplicationInfo.CATEGORY_AUDIO -> AppControlCategory.MUSIC
                ApplicationInfo.CATEGORY_MAPS -> AppControlCategory.MAPS_TRAVEL
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppControlCategory.PRODUCTIVITY
                else -> AppControlCategory.OTHER
            }
        }
        return AppControlCategory.OTHER
    }

    fun isPackageAllowed(
        packageName: String,
        category: AppControlCategory,
        cfg: JarvisRuntimeConfig,
        selfPackageName: String = ""
    ): Boolean {
        if (packageName.isBlank()) return true
        if (selfPackageName.isNotBlank() && packageName == selfPackageName) return true
        if (JarvisAccess.isSystemNeutralPackage(packageName)) return true
        if (packageName in cfg.blockedControlPackages) return false
        if (packageName in cfg.allowedControlPackages) return true
        if (category.key in cfg.allowedControlCategories) return true
        return false
    }

    fun pruneMissingPackages(
        cfg: JarvisRuntimeConfig,
        currentPackages: Set<String>
    ): JarvisRuntimeConfig {
        if (currentPackages.isEmpty()) return cfg
        val prunedAllowed = cfg.allowedControlPackages.intersect(currentPackages)
        val prunedBlocked = cfg.blockedControlPackages.intersect(currentPackages)
        return if (prunedAllowed.size != cfg.allowedControlPackages.size ||
            prunedBlocked.size != cfg.blockedControlPackages.size
        ) {
            cfg.copy(
                allowedControlPackages = prunedAllowed,
                blockedControlPackages = prunedBlocked
            )
        } else {
            cfg
        }
    }

    fun resolveAppForPackage(
        context: Context,
        packageName: String,
        installedApps: List<InstalledControlApp>
    ): InstalledControlApp {
        installedApps.firstOrNull { it.packageName == packageName }?.let { return it }
        val pm = context.packageManager
        val appInfo = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
        val label = if (appInfo != null) {
            runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(packageName.substringAfterLast("."))
        } else {
            packageName.substringAfterLast(".")
        }
        val cat = classifyApp(packageName, label, appInfo)
        return InstalledControlApp(
            packageName = packageName,
            label = label,
            category = cat,
            hasCustomPlaybook = packageName in PACKAGE_PLAYBOOKS
        )
    }

    fun detectTargetAppInCommand(
        commandText: String,
        installedApps: List<InstalledControlApp>
    ): InstalledControlApp? {
        val lower = commandText.lowercase().trim()
        if (lower.isBlank()) return null

        val knownPkg = JarvisAccess.resolveKnownPackage(lower)
        if (knownPkg != null) {
            installedApps.firstOrNull { it.packageName == knownPkg }?.let { return it }
            val fallbackLabel = knownPkg.substringAfterLast(".")
                .replaceFirstChar { it.uppercase() }
            return InstalledControlApp(
                packageName = knownPkg,
                label = fallbackLabel,
                category = KNOWN_PACKAGE_CATEGORIES[knownPkg] ?: AppControlCategory.OTHER,
                hasCustomPlaybook = knownPkg in PACKAGE_PLAYBOOKS
            )
        }

        val sortedByLength = installedApps.sortedByDescending { it.label.length }
        for (app in sortedByLength) {
            val lbl = app.label.lowercase().trim()
            if (lbl.length < 3) continue
            val regex = Regex("(?i)(?:^|\\W)${Regex.escape(lbl)}(?:\\W|$)")
            if (regex.containsMatchIn(lower)) {
                return app
            }
        }
        return null
    }

    fun buildAgentPlaybookPrompt(
        packageName: String,
        appLabel: String,
        category: AppControlCategory
    ): String {
        val specific = PACKAGE_PLAYBOOKS[packageName]
        return buildString {
            appendLine("APP PROFILE (${appLabel.ifBlank { packageName }} | Type=${category.title}):")
            if (specific != null) {
                appendLine("- App-Specific Guide: $specific")
            }
            appendLine("- App-Type Guide (applies to all ${category.title} apps): ${category.playbook}")
        }.trim()
    }

    private fun String.containsAny(vararg keys: String): Boolean = keys.any { this.contains(it) }
}
