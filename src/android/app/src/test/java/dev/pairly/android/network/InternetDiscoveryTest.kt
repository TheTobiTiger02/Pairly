package dev.pairly.android.network

import org.junit.Assert.*
import org.junit.Test

class InternetDiscoveryTest {
    @Test fun coordinationCannotRedirectToPrivateHosts() {
        for (invalid in listOf("localhost", "127.0.0.1", "169.254.169.254", "10.1.1.1",
            "172.20.1.1", "192.168.1.2", "100.64.1.1", "224.1.2.3", "012.2.3.4", "1.1.1.1:8080")) {
            assertFalse(invalid, InternetDiscovery.publicAddress(invalid))
        }
        assertTrue(InternetDiscovery.publicAddress("203.0.113.8"))
    }
}
