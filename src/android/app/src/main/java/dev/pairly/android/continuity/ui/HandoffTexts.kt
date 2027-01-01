package dev.pairly.android.continuity.ui

import android.content.Context
import dev.pairly.android.R
import dev.pairly.android.ui.tr

/**
 * Handoff details travel between the devices as plain English. This says them in the app's
 * language; anything not listed here is shown as it came.
 */
object HandoffTexts {
    private val exact = mapOf(
        "Not connected to your PC." to R.string.ho_not_connected,
        "Your PC" to R.string.paired_pc_fallback,
        "Nothing to continue from your PC." to R.string.ho_nothing_pc,
        "Nothing is playing or open on this phone right now." to R.string.ho_nothing_phone,
        "Open on this phone" to R.string.now_open_phone,
        "Sending to your PC…" to R.string.ho_sending,
        "Continuing here…" to R.string.ho_continuing,
        "Couldn't open it." to R.string.ho_not_opened,
        "Couldn't open this activity." to R.string.ho_not_opened,
        "Couldn't continue it there." to R.string.ho_not_continued,
        "Couldn't obtain a fresh activity snapshot." to R.string.ho_gone,
        "The original activity is no longer available." to R.string.ho_gone,
        "Connect both devices to recover this handoff." to R.string.ho_connect_both,
        "Destination reported the activity opened." to R.string.handoff_opened,
        "Destination used a fallback." to R.string.handoff_fallback,
        "Opening viewer; screen sharing needs consent…" to R.string.ho_viewer,
        "Stream viewer opened; waiting for picture." to R.string.ho_waiting_picture,
        "Tap the notification to open the stream viewer; no picture is confirmed yet." to R.string.ho_tap,
        "Tap the notification to continue." to R.string.ho_tap,
        "Tap the notification on this phone to continue; the app hasn't opened yet." to R.string.ho_tap,
        "App opened; playback position reconciliation requested, not confirmed." to R.string.ho_position_unsure,
        "App opened; playback and exact position are not confirmed." to R.string.ho_position_unsure,
        "Unsupported link" to R.string.ho_link,
        "Couldn't get the file from your PC." to R.string.documents_failed,
        "No app on this phone opens this kind of file." to R.string.documents_no_app,
        "Pairly can't tell which file this window shows anymore." to R.string.documents_not_found,
        "This can only be continued as a stream, and the PC didn't offer one." to R.string.ho_stream_only,
        "Continuity couldn't tell which page this is. Install the Continuity browser extension on the PC for exact web handoff." to R.string.ho_extension,
        "Couldn't find the exact video, so Continuity opened a search." to R.string.ho_search,
        "No confirmation received. The activity may already have opened." to R.string.handoff_unconfirmed
    )
    private val patterns = listOf(
        Regex("(.+) isn't installed on this phone\\..*") to R.string.ho_not_installed,
        Regex("Continuity can't find (.+) on this phone\\. .* isn't available here\\.") to R.string.ho_not_found,
        Regex("Opened (.+); it can't be given the page itself\\.") to R.string.ho_opened_app,
        Regex("Opened (.+?)[.:] .*") to R.string.ho_opened_app
    )

    fun show(context: Context, text: String): String {
        exact[text]?.let { return context.tr(it) }
        for ((pattern, id) in patterns) pattern.matchEntire(text)?.let { return context.tr(id, it.groupValues[1]) }
        return text
    }
}
