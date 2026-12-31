package dev.pairly.android.features.calls

import android.provider.CallLog
import org.junit.Assert.assertEquals
import org.junit.Test

class CallLogKindTest {
    @Test
    fun aDeclinedCallIsNotAMissedOne() {
        assertEquals("declined", CallLogReader.kind(CallLog.Calls.REJECTED_TYPE))
        assertEquals("missed", CallLogReader.kind(CallLog.Calls.MISSED_TYPE))
        assertEquals("outgoing", CallLogReader.kind(CallLog.Calls.OUTGOING_TYPE))
        assertEquals("incoming", CallLogReader.kind(CallLog.Calls.INCOMING_TYPE))
    }
}
