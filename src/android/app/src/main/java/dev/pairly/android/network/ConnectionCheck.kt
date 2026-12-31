package dev.pairly.android.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Walks the way to the PC step by step and names the part that blocks: this phone's network,
 * finding the PC (UDP 7817), the connection itself (TCP 7818) and pictures, sound and files (TCP 7819).
 */
object ConnectionCheck {
    enum class Step(val port: String?) { Network(null), Discovery("UDP 7817"), Session("TCP 7818"), Streams("TCP 7819") }

    /** Refused: the PC answers, but nothing listens there. Failed: no answer at all. */
    enum class Outcome { Ok, Failed, Refused, Skipped }

    enum class Verdict { AllGood, NoNetwork, MobileData, PcNotFound, PairlyClosed, SessionBlocked, StreamsBlocked, DiscoveryBlocked }

    private const val SESSION_PORT = 7818
    private const val STREAM_PORT = 7819
    private const val TIMEOUT_MS = 3_000

    /** Runs every step and reports each as it ends. */
    suspend fun run(context: Context, onStep: (Step, Outcome) -> Unit): Verdict = withContext(Dispatchers.IO) {
        val results = mutableMapOf<Step, Outcome>()
        suspend fun done(step: Step, outcome: Outcome) {
            results[step] = outcome
            withContext(Dispatchers.Main) { onStep(step, outcome) }
        }

        val capabilities = context.getSystemService(ConnectivityManager::class.java)?.let { it.getNetworkCapabilities(it.activeNetwork) }
        val local = capabilities != null && listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_VPN)
            .any(capabilities::hasTransport)
        done(Step.Network, if (capabilities == null) Outcome.Failed else Outcome.Ok)
        if (capabilities == null) {
            Step.entries.drop(1).forEach { done(it, Outcome.Skipped) }
            return@withContext Verdict.NoNetwork
        }

        val settings = ConnectionSettings(context)
        val found = runCatching { LanDiscovery.discoverPcs(timeoutMs = 2_500) }.getOrDefault(emptyList())
        val pc = found.firstOrNull { settings.hostId.isNotBlank() && it.hostId == settings.hostId } ?: found.firstOrNull().takeIf { settings.hostId.isBlank() }
        done(Step.Discovery, if (pc != null) Outcome.Ok else Outcome.Failed)

        val address = pc?.ip ?: EndpointFormatter.hostOnly(settings.host)
        if (address.isBlank()) {
            done(Step.Session, Outcome.Skipped)
            done(Step.Streams, Outcome.Skipped)
        } else {
            done(Step.Session, reach(address, SESSION_PORT))
            done(Step.Streams, reach(address, STREAM_PORT))
        }
        verdict(local, results)
    }

    private fun reach(address: String, port: Int): Outcome = try {
        Socket().use { it.connect(InetSocketAddress(address, port), TIMEOUT_MS) }
        Outcome.Ok
    } catch (e: ConnectException) {
        if (e.message.orEmpty().contains("ECONNREFUSED")) Outcome.Refused else Outcome.Failed
    } catch (_: Exception) {
        Outcome.Failed
    }

    internal fun verdict(localNetwork: Boolean, results: Map<Step, Outcome>): Verdict {
        val found = results[Step.Discovery] == Outcome.Ok
        val session = results[Step.Session]
        return when {
            session == Outcome.Ok && results[Step.Streams] != Outcome.Ok -> Verdict.StreamsBlocked
            session == Outcome.Ok -> if (found) Verdict.AllGood else Verdict.DiscoveryBlocked
            !localNetwork -> Verdict.MobileData
            found -> Verdict.SessionBlocked
            session == Outcome.Refused -> Verdict.PairlyClosed
            else -> Verdict.PcNotFound
        }
    }
}
