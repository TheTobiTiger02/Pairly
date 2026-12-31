package dev.pairly.android.features.sync

import android.content.Context
import dev.pairly.android.ui.features.Feature

/**
 * The user's own switch for each phone feature. Android's permission says whether Pairly may do
 * something; this says whether it should. Turned off, a feature stops at once and keeps its
 * permission, so turning it back on needs no trip to the system settings.
 */
object FeatureSwitches {
    private const val PREFS = "pairly_feature_switches"
    private const val KEY_OFF = "off"

    /** The features that share something with the PC. The rest are plain Android permissions. */
    val switchable = setOf(
        Feature.Notifications, Feature.Messages, Feature.Calls, Feature.Photos, Feature.Files, Feature.RemoteControl, Feature.Mirroring
    )

    @Volatile private var cached: Set<String>? = null

    private fun off(context: Context): Set<String> = cached ?: prefs(context).getStringSet(KEY_OFF, emptySet()).orEmpty().toSet().also { cached = it }

    fun isOn(context: Context, feature: Feature): Boolean = feature.key !in off(context)

    fun turnedOff(context: Context): Set<Feature> = off(context).mapNotNull(Feature::fromKey).toSet()

    fun set(context: Context, feature: Feature, on: Boolean) {
        val next = if (on) off(context) - feature.key else off(context) + feature.key
        cached = next
        prefs(context).edit().putStringSet(KEY_OFF, next).apply()
        // The PC learns the new state and gets an empty (or full) list right away.
        FeatureSyncController.syncAll(context)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
