package dev.pairly.android.features.mirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorConsentGateTest {
    @Test fun closeInvalidatesLateConsentAndDoesNotCancelReplacement() {
        MirrorConsentGate.begin("first")
        assertTrue(MirrorConsentGate.cancel("first"))
        assertFalse(MirrorConsentGate.isCurrent("first"))
        assertFalse(MirrorConsentGate.isCurrent(null))
        MirrorConsentGate.begin("second")
        assertFalse(MirrorConsentGate.cancel("first"))
        assertTrue(MirrorConsentGate.isCurrent("second"))
        assertTrue(MirrorConsentGate.cancel("second"))
    }
}
