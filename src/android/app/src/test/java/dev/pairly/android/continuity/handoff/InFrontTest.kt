package dev.pairly.android.continuity.handoff

import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.ActivityWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InFrontTest {
    private fun window(title: String, process: String, focused: Boolean = true) = Activity(
        "window:$title", "pc", ActivityKind.WindowStream, title, ActivityApp(process, process), "2027-01-01T00:00:00Z",
        window = ActivityWindow(title, process), focused = focused)

    private fun tab(title: String, focused: Boolean = true) = Activity(
        "tab:$title", "pc", ActivityKind.WebPage, title, ActivityApp("Chrome", "chrome"), "2027-01-01T00:00:00Z",
        url = "https://example.com/$title", focused = focused)

    @Test fun aBrowserWindowMeansTheTabItShows() {
        val found = InFront.of(listOf(tab("Other browser"), tab("News"), window("News - Google Chrome", "chrome")))
        assertEquals("tab:News", found?.id)
    }

    @Test fun anAppInFrontWinsOverATabBehindIt() {
        assertEquals("window:News - Word", InFront.of(listOf(tab("News"), window("News - Word", "WINWORD")))?.id)
    }

    @Test fun aBrowserWithoutTheExtensionIsOnlyAWindow() {
        val found = InFront.of(listOf(window("Mail - Firefox", "firefox")))!!
        assertEquals("window:Mail - Firefox", found.id)
        assertEquals(true, InFront.isBrowser(found))
    }

    @Test fun nothingInFrontIsNothing() = assertNull(InFront.of(listOf(window("Word", "WINWORD", focused = false))))
}
