package dev.pairly.android.continuity

import android.content.Context

/** This phone's own switches. */
object ContinuitySettings {
    private const val FILE = "continuity_settings"
    private const val SUGGEST_FROM_PC = "suggest_from_pc"
    private const val WAKE_RELAY = "wake_relay"
    private const val NEARBY = "nearby"
    private const val SWIPES = "swipes"
    private const val SWIPES_OFF_APPS = "swipes_off_apps"
    /** Offer to continue the PC's activity when the phone is unlocked. */
    fun suggestFromPc(context: Context): Boolean = prefs(context).getBoolean(SUGGEST_FROM_PC, false)

    fun setSuggestFromPc(context: Context, value: Boolean) = prefs(context).edit().putBoolean(SUGGEST_FROM_PC, value).apply()

    /** This device wakes the PC for the others while it sleeps (a tablet that stays at home). */
    fun wakeRelay(context: Context): Boolean = prefs(context).getBoolean(WAKE_RELAY, false)

    fun setWakeRelay(context: Context, value: Boolean) = prefs(context).edit().putBoolean(WAKE_RELAY, value).apply()

    /** The PC may notice this phone nearby over Bluetooth, to time its suggestions. */
    fun nearby(context: Context): Boolean = prefs(context).getBoolean(NEARBY, false)

    fun setNearby(context: Context, value: Boolean) = prefs(context).edit().putBoolean(NEARBY, value).apply()

    /** Three-finger swipe up sends to the PC, down continues the PC's activity here (needs Shizuku). */
    fun swipes(context: Context): Boolean = prefs(context).getBoolean(SWIPES, false)

    fun setSwipes(context: Context, value: Boolean) = prefs(context).edit().putBoolean(SWIPES, value).apply()

    /** Apps (packages) in which three-finger swipes do nothing, e.g. games that use them. */
    fun swipesOffApps(context: Context): Set<String> = prefs(context).getStringSet(SWIPES_OFF_APPS, null).orEmpty().toSet()

    fun setSwipesOffApps(context: Context, value: Set<String>) = prefs(context).edit().putStringSet(SWIPES_OFF_APPS, value).apply()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
