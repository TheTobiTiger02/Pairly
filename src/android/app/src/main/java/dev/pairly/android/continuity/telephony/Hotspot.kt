package dev.pairly.android.continuity.telephony

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import dev.pairly.android.R
import dev.pairly.android.continuity.handoff.Launcher
import dev.pairly.android.ui.tr

/**
 * Sharing this phone's mobile data with the PC. Android lets no app switch the hotspot on, so the
 * PC's Hotspot button opens the phone's hotspot settings, where it is one tap; the PC then joins.
 */
object Hotspot {
    /** A phone with mobile data; a Wi-Fi-only tablet has nothing to share. */
    fun available(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA)

    fun open(context: Context) {
        // The hotspot page where the phone has one (AOSP and Samsung do), else the network settings.
        val tether = Intent("android.settings.TETHER_SETTINGS")
        val intent = if (tether.resolveActivity(context.packageManager) != null) tether else Intent(Settings.ACTION_WIRELESS_SETTINGS)
        Launcher.start(context, intent, context.tr(R.string.hotspot_prompt))
    }
}
