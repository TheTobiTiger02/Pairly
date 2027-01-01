package dev.pairly.android.continuity.link

import dev.pairly.android.network.PairingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteLinkTest {
    private val print = "ab".repeat(32)
    private val code = "0123456789abcdef".repeat(2)
    // The same form as SetupService.Link in Pairly.Remote, which has its own test.
    private val link = "pairly://remote?v=1&name=Tom%27s%20PC&ip=192.168.1.4,100.64.0.2&port=7820&fp=$print&code=$code"

    @Test fun readsWhatThePcShows() =
        assertEquals(RemoteLink("Tom's PC", listOf("192.168.1.4", "100.64.0.2"), 7820, print, code), RemoteLink.parse(link))

    @Test fun refusesAnythingElse() {
        assertNotNull(RemoteLink.parse(link))
        listOf(
            null, "", "https://example.com", link.replace("remote?", "pair?"), link.replace("v=1", "v=2"), link.dropLast(1), link.replace("7820", "0"),
            link.replace(print, "ab"), link.replace("192.168.1.4", "pc.example.com"),
            // A PC somewhere on the internet is never one's own.
            link.replace("192.168.1.4", "8.8.8.8")
        ).forEach { assertNull(it, RemoteLink.parse(it)) }
        assertNull("not a pairing code", PairingLink.parse(link))
    }
}
