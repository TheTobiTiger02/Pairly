package dev.pairly.android.ui

import android.content.Context
import android.content.SharedPreferences
import dev.pairly.android.network.ConnectionSettings
import dev.pairly.android.ui.onboarding.OnboardingStep
import dev.pairly.android.ui.theme.Accent
import dev.pairly.android.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UiPrefs(
    val themeMode: ThemeMode = ThemeMode.System,
    val accent: Accent = Accent.System,
    val onboardingDone: Boolean = false,
    val onboardingStep: OnboardingStep = OnboardingStep.Welcome,
    val lastSeenVersion: String = "",
    /** The user put Home's Power mode suggestion away. */
    val powerOfferDismissed: Boolean = false
)

/**
 * Appearance and onboarding progress. SharedPreferences rather than DataStore so the first frame
 * already knows whether to show onboarding (no flash of the wrong screen).
 */
class UiPreferences private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("pairly_ui", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read(context))
    val prefsFlow: StateFlow<UiPrefs> = state.asStateFlow()
    val current: UiPrefs get() = state.value

    private fun read(context: Context): UiPrefs {
        // Phones paired before onboarding existed skip it after updating.
        val pairedBefore = ConnectionSettings(context).trustKey.isNotBlank()
        return UiPrefs(
            themeMode = enumOr(prefs.getString(KEY_THEME, null), ThemeMode.System),
            accent = readAccent(),
            onboardingDone = prefs.getBoolean(KEY_ONBOARDING_DONE, pairedBefore),
            onboardingStep = enumOr(prefs.getString(KEY_ONBOARDING_STEP, null), OnboardingStep.Welcome),
            lastSeenVersion = prefs.getString(KEY_LAST_SEEN, "").orEmpty(),
            powerOfferDismissed = prefs.getBoolean(KEY_POWER_OFFER, false)
        )
    }

    private fun readAccent(): Accent {
        val saved = prefs.getString(KEY_ACCENT, null)?.let { enumOr(it, Accent.System) }
            // Before accents existed, the styles of that time carried a color.
            ?: when (prefs.getString(KEY_STYLE, null)) {
                "Daybreak" -> Accent.Coral
                "Aurora" -> Accent.Indigo
                else -> Accent.System
            }
        // Violet used to be the default and was saved along with every other change, so it says
        // nothing about what the user picked. Now the phone's own colors are the default.
        return if (saved == Accent.Violet && prefs.getInt(KEY_LOOK, 1) < LOOK) Accent.System else saved
    }

    fun update(change: (UiPrefs) -> UiPrefs) {
        val next = change(state.value)
        state.value = next
        prefs.edit()
            .putString(KEY_THEME, next.themeMode.name)
            .putString(KEY_ACCENT, next.accent.name)
            .putInt(KEY_LOOK, LOOK)
            .remove(KEY_DYNAMIC)
            .putBoolean(KEY_ONBOARDING_DONE, next.onboardingDone)
            .putString(KEY_ONBOARDING_STEP, next.onboardingStep.name)
            .putString(KEY_LAST_SEEN, next.lastSeenVersion)
            .putBoolean(KEY_POWER_OFFER, next.powerOfferDismissed)
            .apply()
    }

    companion object {
        private const val KEY_THEME = "theme_mode"
        private const val KEY_STYLE = "app_style"
        private const val KEY_DYNAMIC = "dynamic_color"
        private const val KEY_ACCENT = "accent"
        private const val KEY_LOOK = "look"
        /** The Native design. */
        private const val LOOK = 2
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_ONBOARDING_STEP = "onboarding_step"
        private const val KEY_LAST_SEEN = "last_seen_version"
        private const val KEY_POWER_OFFER = "power_offer_dismissed"

        @Volatile private var instance: UiPreferences? = null

        fun get(context: Context): UiPreferences =
            instance ?: synchronized(this) {
                instance ?: UiPreferences(context.applicationContext).also { instance = it }
            }

        private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
            enumValues<T>().firstOrNull { it.name == name } ?: fallback
    }
}
