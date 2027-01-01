package dev.pairly.android.continuity.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class DirectControlTest {
    @Test fun `a screen's key says which one the PC means`() =
        assertEquals(listOf(0, 1, -1, 0), listOf(RemoteViews.DESKTOP, "desktop:1", RemoteViews.ALL_SCREENS, "desktop:odd").map(DirectControl::screenOf))
}
