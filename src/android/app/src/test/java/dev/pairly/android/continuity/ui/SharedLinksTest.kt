package dev.pairly.android.continuity.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedLinksTest {
    @Test
    fun findsTheLinkInSharedText() {
        assertEquals("https://youtu.be/abc", SharedLinks.find("Watch this: https://youtu.be/abc"))
        assertNull(SharedLinks.find("no link here"))
        assertNull(SharedLinks.find("https://example.com/" + "a".repeat(9000)))
    }
}
