package dev.pairly.android.continuity.handoff

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.pairly.android.continuity.protocol.PresenceState
import dev.pairly.android.continuity.ui.ContinuityNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Continuity's notification listener. It reads no notifications; the grant is what unlocks the phone's
 * media sessions ([MediaSessions]).
 */
object ContinuityAccessibilityService {
    private const val REVEAL_STEP_MS = 100L
    val instance get() = dev.pairly.android.features.control.PairlyAccessibilityService.instance
    private val rootInActiveWindow get() = instance?.rootInActiveWindow
    fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ctx = instance ?: return
        if (!dev.pairly.android.continuity.readingPages(ctx)) return
        val packageName = event?.packageName?.toString() ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // The active window, not the event's: a keyboard or a toast raises events too, and
            // events that close together arrive merged into the last one.
            BrowserPages.onForeground(rootInActiveWindow?.packageName?.toString() ?: packageName)
        }

        if (packageName in AppPages.packages) {
            if (dev.pairly.android.continuity.enabled(ctx, if (packageName == AppPages.MAPS) "maps" else "chat")) readAppPage(packageName)
            return
        }
        if (!dev.pairly.android.continuity.enabled(ctx, "browser")) return
        val urlBarId = KnownApps.urlBarIds[packageName] ?: return
        val root = rootInActiveWindow ?: return
        val bar = root.findAccessibilityNodeInfosByViewId(urlBarId).firstOrNull() ?: return
        // While the user is typing, the bar holds their query, not the page's address.
        if (bar.isFocused) return
        val url = bar.text?.toString()?.let(ContentLinks::normalizeUrl) ?: return
        BrowserPages.onPage(packageName, url, pageTitle(root))
    }

    private fun browserAllowed() = instance?.let {
        dev.pairly.android.continuity.sharing(it) && dev.pairly.android.continuity.enabled(it, "browser")
    } == true

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var appPageQueued = false

    /**
     * Reads what Maps or WhatsApp shows, once things settle: their screens change many times a
     * second (a moving map), and once per [APP_PAGE_DELAY_MS] is plenty to know the place or chat.
     */
    private fun readAppPage(packageName: String) {
        if (appPageQueued) return
        appPageQueued = true
        handler.postDelayed({
            appPageQueued = false
            val ctx = instance ?: return@postDelayed
            if (!dev.pairly.android.continuity.sharing(ctx) ||
                !dev.pairly.android.continuity.enabled(ctx, if (packageName == AppPages.MAPS) "maps" else "chat")) return@postDelayed
            val root = rootInActiveWindow ?: return@postDelayed
            if (root.packageName?.toString() != packageName) return@postDelayed
            AppPages.read(instance ?: return@postDelayed, packageName, root)?.let { BrowserPages.onPage(packageName, it.url, it.title, it.content) }
        }, APP_PAGE_DELAY_MS)
    }

    /** Chrome and its relatives expose the page title on the toolbar's content description. */
    private fun pageTitle(root: AccessibilityNodeInfo): String? =
        root.findAccessibilityNodeInfosByViewId("com.android.chrome:id/title").firstOrNull()?.text?.toString()

    private const val APP_PAGE_DELAY_MS = 700L

        fun isGranted(context: Context): Boolean =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.contains(ComponentName(context, dev.pairly.android.features.control.PairlyAccessibilityService::class.java).flattenToString()) == true

        /**
         * The full address of the page [packageName] shows, for browsers whose bar shows only the
         * site until it is edited (Samsung Internet). Taps the bar, reads it, and leaves edit mode
         * again; the browser is brought to the front first when something else is (the shade after
         * a notification button, or Continuity itself). Null when it can't be read.
         */
        suspend fun revealUrl(context: Context, packageName: String): String? = withContext(Dispatchers.Main) {
            val service = instance ?: return@withContext null
            if (!browserAllowed()) return@withContext null
            val barId = KnownApps.urlBarIds[packageName] ?: return@withContext null
            fun bar(): AccessibilityNodeInfo? = service.takeIf { browserAllowed() }?.rootInActiveWindow
                ?.takeIf { it.packageName == packageName }
                ?.findAccessibilityNodeInfosByViewId(barId)?.firstOrNull()

            if (bar() == null) {
                if (Build.VERSION.SDK_INT >= 31) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                delay(REVEAL_STEP_MS * 3)
            }
            if (bar() == null) {
                if (!browserAllowed()) return@withContext null
                val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return@withContext null
                context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                repeat(10) { if (bar() == null) delay(REVEAL_STEP_MS) }
            }
            val node = bar() ?: return@withContext null
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            var url: String? = null
            for (attempt in 1..10) {
                delay(REVEAL_STEP_MS)
                val text = bar()?.takeIf { it.isFocused }?.text?.toString()?.let(ContentLinks::normalizeUrl)
                if (text != null && !ContentLinks.isHostOnly(text)) {
                    url = text
                    break
                }
            }
            // Back out of editing: the first Back closes the keyboard, the second leaves the bar.
            repeat(2) {
                if (bar()?.isFocused == true) {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    delay(REVEAL_STEP_MS * 2)
                }
            }
            url
        }

        /**
         * The first words of the page text at the top of the browser's view, when the page is
         * scrolled down (null at its top): sent along, the PC's browser scrolls there too.
         * Read from the accessibility tree the browser exposes for its web content.
         */
        suspend fun readAnchor(packageName: String): String? = withContext(Dispatchers.Main) {
            if (!browserAllowed()) return@withContext null
            // Only a browser in front, and only one that shows its page to accessibility
            // (Chromium's WebView does; Samsung Internet doesn't): otherwise the page goes without.
            val root = instance?.rootInActiveWindow?.takeIf { it.packageName == packageName } ?: return@withContext null
            val web = find(root) { it.className?.contains("WebView") == true } ?: return@withContext null
            val view = android.graphics.Rect().also { web.getBoundsInScreen(it) }
            var above = false
            var anchor: String? = null
            walk(web) { node ->
                val text = node.text?.toString()?.trim().orEmpty()
                if (text.length < 30) return@walk true
                val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                when {
                    !node.isVisibleToUser || bounds.bottom <= view.top -> { above = true; true }
                    else -> {
                        anchor = text.split(Regex("\\s+")).take(8).joinToString(" ").takeIf { it.length >= 20 }
                        anchor == null
                    }
                }
            }
            anchor.takeIf { above }
        }

        private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (match(node)) return node
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                find(child, match)?.let { return it }
            }
            return null
        }

        /** Depth-first, in reading order, until [visit] returns false. */
        private fun walk(node: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Boolean): Boolean {
            if (!visit(node)) return false
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (!walk(child, visit)) return false
            }
            return true
        }
}

object Launcher {
    /**
     * Starts [intent] directly when Continuity may (its accessibility service is bound, Continuity is on
     * screen, or the phone is in use and Continuity was granted "display over other apps"); otherwise
     * posts a notification the user taps to continue. Returns true when the activity was started directly.
     */
    fun start(context: Context, intent: Intent, title: String): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val accessibility = ContinuityAccessibilityService.instance
        val canStartDirectly = accessibility != null || onScreen() || Settings.canDrawOverlays(context)
        if (canStartDirectly && Presence.current(context) == PresenceState.Active) {
            val started = runCatching { (accessibility ?: context).startActivity(intent) }.isSuccess
            if (started) return true
        }

        ContinuityNotifications.continuePrompt(context, intent, title)
        return false
    }

    /** Continuity shows a window (its foreground service alone doesn't count), so Android lets it start activities. */
    private fun onScreen(): Boolean = ActivityManager.RunningAppProcessInfo()
        .also { ActivityManager.getMyMemoryState(it) }.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}

object Presence {
    fun current(context: Context): PresenceState {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return when {
            power?.isInteractive != true -> PresenceState.Idle
            keyguard?.isKeyguardLocked == true -> PresenceState.Locked
            else -> PresenceState.Active
        }
    }
}
