package dev.pairly.android.continuity.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcPowerTest {
    private val off = 1_800_000_000_000L

    @Test fun backWithinMinutesCountsAsTurningItselfOn() {
        assertTrue(PcPower.returnedByItself(off, off + 45_000))
        assertTrue(PcPower.returnedByItself(off, off + 9 * 60_000))
    }

    @Test fun notWhileItGoesDownOrLongAfterOrWhenItWasntTurnedOff() {
        assertFalse(PcPower.returnedByItself(off, off + 5_000))
        assertFalse(PcPower.returnedByItself(off, off + 60 * 60_000))
        assertFalse(PcPower.returnedByItself(0, off))
    }
}
