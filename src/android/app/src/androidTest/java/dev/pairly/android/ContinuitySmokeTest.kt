package dev.pairly.android

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
class ContinuitySmokeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(@StringRes id: Int) = context.getString(id)

    private fun tab(@StringRes id: Int) {
        val matcher = hasText(text(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.waitUntil(30_000) { runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
        compose.onAllNodes(matcher).onFirst().performClick()
        compose.waitForIdle()
    }

    @Test fun continueSetup() {
        val ui = dev.pairly.android.ui.UiPreferences.get(context)
        val old = ui.current
        try {
            ui.update { it.copy(onboardingDone = true) }
            ActivityScenario.launch(MainActivity::class.java).use {
                tab(R.string.continue_title)
                compose.onNodeWithText(text(R.string.continue_handoff)).assertExists()
                compose.onNodeWithText(text(R.string.continue_browser)).assertExists()
                tab(R.string.nav_home)
            }
        } finally { ui.update { old } }
    }
}
