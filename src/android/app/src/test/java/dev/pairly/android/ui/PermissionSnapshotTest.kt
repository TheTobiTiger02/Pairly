package dev.pairly.android.ui

import dev.pairly.android.ui.features.Feature
import dev.pairly.android.ui.features.PermissionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionSnapshotTest {
    @Test
    fun switchedOffIsNeitherOnNorMissing() {
        val snapshot = PermissionSnapshot(granted = setOf(Feature.Messages, Feature.Calls), switchedOff = setOf(Feature.Calls, Feature.Photos))
        assertTrue(snapshot.isOn(Feature.Messages))
        assertFalse(snapshot.isOn(Feature.Calls))
        assertTrue(snapshot.isAllowed(Feature.Calls))
        assertEquals(emptyList<Feature>(), snapshot.missing.filter { it in setOf(Feature.Messages, Feature.Calls, Feature.Photos) })
        assertTrue(Feature.Files in snapshot.missing)
    }
}
