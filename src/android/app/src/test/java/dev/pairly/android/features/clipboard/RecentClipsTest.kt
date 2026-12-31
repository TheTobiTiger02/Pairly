package dev.pairly.android.features.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentClipsTest {
    @Test
    fun keepsAWebAddressAndNothingElse() {
        assertEquals("https://example.com/a?b=c", RecentClips.linkIn("  https://example.com/a?b=c\n"))
        assertNull(RecentClips.linkIn("correct horse battery staple"))
        assertNull(RecentClips.linkIn("Look at https://example.com"))
        assertNull(RecentClips.linkIn("javascript:alert(1)"))
    }
}
