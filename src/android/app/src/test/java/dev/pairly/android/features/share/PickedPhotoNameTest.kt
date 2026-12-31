package dev.pairly.android.features.share

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class PickedPhotoNameTest {
    private val taken = Instant.parse("2026-12-24T18:30:05Z").toEpochMilli()

    @Test
    fun aNumberFromThePhotoPickerBecomesTheDate() {
        assertEquals("IMG_20261224_183005.jpg", FileShareSender.nameByDate("41.jpg", taken, ZoneOffset.UTC))
        assertEquals("VID_20261224_183005.mp4", FileShareSender.nameByDate("1000012.MP4", taken, ZoneOffset.UTC))
    }

    @Test
    fun aRealNameStays() {
        assertEquals("Invoice 12.pdf", FileShareSender.nameByDate("Invoice 12.pdf", taken, ZoneOffset.UTC))
        assertEquals("41.jpg", FileShareSender.nameByDate("41.jpg", null, ZoneOffset.UTC))
    }
}
