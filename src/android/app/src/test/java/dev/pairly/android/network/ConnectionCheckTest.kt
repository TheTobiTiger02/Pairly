package dev.pairly.android.network

import dev.pairly.android.network.ConnectionCheck.Outcome
import dev.pairly.android.network.ConnectionCheck.Step
import dev.pairly.android.network.ConnectionCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionCheckTest {
    private fun verdict(find: Outcome, connect: Outcome, streams: Outcome, local: Boolean = true) =
        ConnectionCheck.verdict(local, mapOf(Step.Network to Outcome.Ok, Step.Discovery to find, Step.Session to connect, Step.Streams to streams))

    @Test
    fun namesWhatIsInTheWay() {
        assertEquals(Verdict.AllGood, verdict(Outcome.Ok, Outcome.Ok, Outcome.Ok))
        assertEquals(Verdict.DiscoveryBlocked, verdict(Outcome.Failed, Outcome.Ok, Outcome.Ok))
        assertEquals(Verdict.StreamsBlocked, verdict(Outcome.Ok, Outcome.Ok, Outcome.Failed))
        assertEquals(Verdict.SessionBlocked, verdict(Outcome.Ok, Outcome.Failed, Outcome.Failed))
        assertEquals(Verdict.PairlyClosed, verdict(Outcome.Failed, Outcome.Refused, Outcome.Refused))
        assertEquals(Verdict.PcNotFound, verdict(Outcome.Failed, Outcome.Failed, Outcome.Failed))
        assertEquals(Verdict.PcNotFound, verdict(Outcome.Failed, Outcome.Skipped, Outcome.Skipped))
    }

    @Test
    fun mobileDataOnlyMattersWhenThePcCantBeReached() {
        assertEquals(Verdict.MobileData, verdict(Outcome.Failed, Outcome.Failed, Outcome.Failed, local = false))
        assertEquals(Verdict.DiscoveryBlocked, verdict(Outcome.Failed, Outcome.Ok, Outcome.Ok, local = false))
    }
}
