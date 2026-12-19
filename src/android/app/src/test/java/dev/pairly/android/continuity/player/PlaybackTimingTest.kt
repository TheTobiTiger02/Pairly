package dev.pairly.android.continuity.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTimingTest {
    @Test fun correctionInterpolatesAndHonorsOriginalAudio() {
        val points = listOf(SoundPoint(10, 100), SoundPoint(20, 300))
        assertEquals(-100, soundCorrection(points, 0.0, 0, false))
        assertEquals(-180, soundCorrection(points, 15.0, 20, false))
        assertEquals(-300, soundCorrection(points, 100.0, 0, false))
        assertEquals(20, soundCorrection(points, 15.0, 20, true))
        assertEquals(2000, soundCorrection(emptyList(), 15.0, 9999, false))
    }
}
