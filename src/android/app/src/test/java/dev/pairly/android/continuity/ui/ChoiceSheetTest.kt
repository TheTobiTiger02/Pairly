package dev.pairly.android.continuity.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.ChoiceKinds
import dev.pairly.android.continuity.protocol.HandoffChoice
import dev.pairly.android.ui.theme.PairlyTheme
import dev.pairly.android.ui.theme.ThemeMode
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class ChoiceSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val apps = (1..14).map { HandoffChoice(ChoiceKinds.APP, "App $it", appId = "app.$it") }
    private var answered: HandoffChoice? = null

    private fun show(preselected: HandoffChoice?) = compose.setContent {
        PairlyTheme(ThemeMode.Light) {
            Column {
                ChoiceSheet(ChoicePrompt.Request(
                    Activity("document:1", "pc", ActivityKind.WindowStream, "Report.pdf", ActivityApp("PDF files", "document"), "2027-01-01T00:00:00Z"),
                    "this phone", true, apps, preselected, CompletableDeferred()
                )) { answered = it }
            }
        }
    }

    @Test
    fun continueStaysVisibleWithManyAppsAndNeedsAPick() {
        show(null)
        compose.onNodeWithText("Continue").assertIsDisplayed().assertIsNotEnabled()
        compose.onNode(isToggleable()).assertIsDisplayed().assertIsOff()

        compose.onNodeWithText("App 14").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Continue").assertIsDisplayed().assertIsEnabled().performClick()

        assertEquals(apps.last().copy(remember = false), answered)
    }

    @Test
    fun aKnownChoiceIsReadyToContinue() {
        show(apps[2])
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithText("Continue").assertIsEnabled().performClick()
        assertEquals(apps[2].copy(remember = true), answered)
    }
}
