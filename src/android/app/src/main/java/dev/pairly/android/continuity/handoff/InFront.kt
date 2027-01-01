package dev.pairly.android.continuity.handoff

import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityKind

/** Finds what is in front on the PC among the activities it offers. */
internal object InFront {
    private val BROWSERS = setOf("chrome", "msedge", "opera", "firefox", "brave", "vivaldi", "zen", "librewolf", "floorp", "arc")

    private val DOCUMENT_APPS = setOf("acrobat", "acrord32", "sumatrapdf", "foxitpdfreader", "foxitphantompdf", "pdfxedit", "winword", "excel", "powerpnt", "soffice.bin", "notepad", "photos")

    fun showsDocument(activity: Activity) = activity.window?.processName?.lowercase() in DOCUMENT_APPS

    fun isBrowser(activity: Activity) = activity.window?.processName?.lowercase() in BROWSERS

    /**
     * The window in front, or what plays in it. For a browser, the page it shows: every browser
     * reports its own front tab, so the window's title decides.
     */
    fun of(activities: List<Activity>): Activity? {
        val front = activities.filter { it.focused == true }
        val window = front.firstOrNull { it.window != null } ?: return front.firstOrNull()
        if (!isBrowser(window)) return window
        return front.firstOrNull {
            it.window == null && it.kind in setOf(ActivityKind.WebPage, ActivityKind.WebMedia) && it.title.isNotBlank() && window.title.startsWith(it.title)
        } ?: window
    }
}
