package dev.pairly.android.continuity.remote

import android.content.Context
import android.os.SystemClock
import dev.pairly.android.R
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.LinkDiagnostics
import dev.pairly.android.continuity.link.LinkPhase
import dev.pairly.android.continuity.link.PcHelper
import dev.pairly.android.continuity.link.UpSnap
import dev.pairly.android.continuity.link.UpSnapClient
import dev.pairly.android.continuity.link.WakeOnLan
import dev.pairly.android.continuity.link.WakeRelay
import dev.pairly.android.continuity.protocol.PcControlActions
import dev.pairly.android.continuity.ui.ContinuityNotifications
import dev.pairly.android.network.ConnectionPhase
import dev.pairly.android.network.PairlyConnection
import dev.pairly.android.network.PairlyConnectionService
import dev.pairly.android.ui.tr
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Turning the PC on, off and round again, and watching that it does what was asked. Goes on when its screen closes. */
object PcPower {
    sealed interface State {
        data object Idle : State

        /**
         * Waiting for the PC since [since] (elapsed time). [usual] is how many seconds it took last time,
         * [isOn] that UpSnap or the helper there reaches it although Pairly doesn't answer yet, [note] what went wrong on the way,
         * [session] what the helper says about Windows.
         */
        data class TurningOn(val since: Long, val usual: Int? = null, val isOn: Boolean = false, val note: Int? = null, val restart: Boolean = false,
            val session: PcHelper.Session? = null) : State {
            val needsUnlock: Boolean get() = session == PcHelper.Session.SignIn || session == PcHelper.Session.Locked
        }
        data class TurningOff(val restart: Boolean) : State
        data class Failed(val reason: Int) : State

        /** Turned off from here at [offAt], and on again within minutes without this phone asking for it. */
        data class CameBack(val offAt: Long) : State
    }

    /** When the PC was last there, and whether it went because this phone turned it off. */
    data class LastSeen(val at: Long, val turnedOff: Boolean)

    private const val WAIT_S = 180
    /** At the sign-in screen it can take as long as it takes. */
    private const val WAIT_SIGN_IN_S = 900
    private const val WATCH_MS = 10 * 60_000L
    /** A connection this soon after is the PC still on its way down. */
    private const val GOING_DOWN_MS = 20_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateFlow = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = stateFlow.asStateFlow()
    private var job: Job? = null
    private var app: Context? = null

    /** Windows accepted the sign-in; Pairly there starts in a moment. */
    internal fun onUnlocked() = stateFlow.update { if (it is State.TurningOn) it.copy(session = PcHelper.Session.Unlocked) else it }

    fun canTurnOn(context: Context): Boolean = UpSnap.isSetUp(context) || WakeOnLan.canWake(context)

    fun lastSeen(context: Context): LastSeen? = prefs(context).let { prefs ->
        prefs.getLong("lastSeen", 0).takeIf { it > 0 }?.let { LastSeen(it, prefs.getBoolean("turnedOff", false)) }
    }

    fun dismiss() { stateFlow.value.let { if (it is State.Failed || it is State.CameBack) stateFlow.value = State.Idle } }

    fun cancel() {
        job?.cancel()
        app?.let(ContinuityNotifications::cancelUnlock)
        stateFlow.value = State.Idle
    }

    /** This PC is no longer paired. */
    fun forget(context: Context) {
        cancel()
        prefs(context).edit().clear().apply()
    }

    fun turnOn(context: Context) {
        val app = context.applicationContext
        prefs(app).edit().remove("offAt").apply()
        work(app) {
            val waiting = State.TurningOn(SystemClock.elapsedRealtime(), usual(app))
            stateFlow.value = waiting
            var upSnap: UpSnapClient? = null
            var problem: Int? = null
            val setup = UpSnap.setup(app)
            if (setup != null) try {
                upSnap = UpSnap.connect(setup).also { it.wake(setup.deviceId) }
                LinkDiagnostics.record("wake.upsnap", "sent")
            } catch (e: UpSnapClient.Failure) {
                problem = reason(e.problem)
                LinkDiagnostics.record("wake.upsnap", e.problem.name)
            }
            // At home this phone can do it, and away a device there that offered to.
            runCatching { WakeOnLan.wake(app) }
            if (upSnap == null) {
                val relays = WakeRelay.relays(app, Link.deviceId)
                if (runCatching { WakeRelay.ask(app, Link.deviceId) }.getOrNull() != null) problem = null
                else if (problem == null && relays.isNotEmpty()) problem = R.string.wake_no_relay
            }
            stateFlow.value = waiting.copy(note = problem)
            waitForPc(app, upSnap, setup?.deviceId, problem)
        }
    }

    fun turnOff(context: Context, restart: Boolean = false) {
        val app = context.applicationContext
        work(app) {
            val asked = System.currentTimeMillis()
            stateFlow.value = State.TurningOff(restart)
            val connected = Link.isReady
            if (connected) PcControl.send(if (restart) PcControlActions.RESTART else PcControlActions.SHUTDOWN)
            else try { PcHelper.power(app, restart) } catch (e: PcHelper.Failure) {
                stateFlow.value = State.Failed(if (e.problem == PcHelper.Problem.Removed) R.string.unlock_removed else R.string.unlock_unreachable)
                return@work
            }
            val edit = prefs(app).edit()
            if (restart) edit.remove("offAt") else edit.putLong("offAt", asked)
            edit.commit()
            val went = withTimeoutOrNull(90_000) {
                if (connected) Link.status.first { it.phase == LinkPhase.Offline }
                else while (isOn(app)) delay(2_000)
            }
            if (went == null) {
                prefs(app).edit().remove("offAt").apply()
                stateFlow.value = State.Failed(R.string.power_still_on)
                return@work
            }
            if (restart) {
                val waiting = State.TurningOn(SystemClock.elapsedRealtime(), usual(app), restart = true)
                stateFlow.value = waiting
                delay(GOING_DOWN_MS)
                val setup = UpSnap.setup(app)
                waitForPc(app, setup?.let { runCatching { UpSnap.connect(it) }.getOrNull() }, setup?.deviceId, null)
            } else {
                stateFlow.value = State.Idle
                watchStaysOff(app, asked)
            }
        }
    }

    /**
     * Pairly on the PC only answers once someone is signed in, so a PC that starts by itself would go
     * unnoticed. UpSnap sees it on the network.
     */
    private suspend fun watchStaysOff(app: Context, offAt: Long) {
        val setup = UpSnap.setup(app)
        if (setup == null && !PcHelper.isSetUp(app)) return
        var upSnap: UpSnapClient? = null
        var wasOff = false
        while (System.currentTimeMillis() - offAt < WATCH_MS) {
            delay(20_000)
            // Gone once the PC connected again, which has said so already, or was turned on from here.
            if (prefs(app).getLong("offAt", 0) != offAt) return
            try {
                val online = if (setup == null) isOn(app) else (upSnap ?: UpSnap.connect(setup).also { upSnap = it }).device(setup.deviceId).online
                if (!online) wasOff = true
                else if (wasOff) return cameBack(app, offAt)
            } catch (_: IOException) {
                upSnap = null
            }
        }
    }

    private suspend fun isOn(app: Context): Boolean = try { PcHelper.look(app); true } catch (e: PcHelper.Failure) { e.problem != PcHelper.Problem.Unreachable }

    /** Asks the helper how far Windows is. False when there is no point in asking again. */
    private suspend fun askHelper(app: Context, elapsed: Int): Boolean {
        val session = try { PcHelper.look(app).session } catch (e: PcHelper.Failure) { return e.problem != PcHelper.Problem.Removed }
        val before = stateFlow.value as? State.TurningOn ?: return false
        // Unlocked from here a moment ago: the answer may still be from before.
        if (before.session == PcHelper.Session.Unlocked && session != PcHelper.Session.Unlocked) return true
        val now = before.copy(isOn = true, session = session, note = null)
        if (!stateFlow.compareAndSet(before, now) || !now.needsUnlock || before.needsUnlock) return true
        if (elapsed in 5..WAIT_S) prefs(app).edit().putInt("usual", elapsed).apply()
        if (!dev.pairly.android.features.mirror.MirrorConsentGate.isAppVisible) ContinuityNotifications.unlock(app)
        return true
    }

    private suspend fun waitForPc(app: Context, client: UpSnapClient?, deviceId: String?, problem: Int?) {
        val started = (stateFlow.value as? State.TurningOn ?: return).since
        val host = Link.hostId
        var second = 0
        var helper = PcHelper.isSetUp(app)
        while (true) {
            val waiting = stateFlow.value as? State.TurningOn ?: return
            val elapsed = ((SystemClock.elapsedRealtime() - started) / 1_000).toInt()
            if (host.isNotEmpty() && Link.hostId != host) { stateFlow.value = State.Idle; return }
            if (Link.status.value.phase.let { it == LinkPhase.Ready || it == LinkPhase.NotAllowed }) {
                // Someone signing in at their leisure says nothing about how long it takes.
                ContinuityNotifications.cancelUnlock(app)
                if (!waiting.isOn && elapsed in 5..WAIT_S) prefs(app).edit().putInt("usual", elapsed).apply()
                stateFlow.value = State.Idle
                return
            }
            if (elapsed > if (waiting.isOn) WAIT_SIGN_IN_S else WAIT_S) {
                stateFlow.value = if (waiting.isOn) State.Idle else State.Failed(problem ?: R.string.wake_failed)
                return
            }
            // Not into an attempt that is under way. Android may refuse this while the app is closed; the service keeps trying by itself.
            if (second % 10 == 3 && PairlyConnection.connectionState.phase.let { it == ConnectionPhase.Disconnected || it == ConnectionPhase.Reconnecting })
                runCatching { PairlyConnectionService.startConnect(app, userRetry = true) }
            if (!waiting.isOn && client != null && deviceId != null && second % 5 == 4) {
                val online = runCatching { client.device(deviceId).online }.getOrDefault(false)
                if (online) (stateFlow.value as? State.TurningOn)?.let { stateFlow.value = it.copy(isOn = true) }
            }
            if (helper && second % 3 == 2) helper = askHelper(app, elapsed)
            second++
            delay(1_000)
        }
    }

    // ---- What the connection tells ----

    internal fun onConnected(context: Context) {
        val prefs = prefs(context)
        val offAt = prefs.getLong("offAt", 0)
        prefs.edit().remove("offAt").putBoolean("turnedOff", false).apply()
        when (stateFlow.value) {
            is State.TurningOn, is State.TurningOff -> if (offAt > 0) prefs.edit().putLong("offAt", offAt).apply()
            else -> if (returnedByItself(offAt, System.currentTimeMillis())) cameBack(context, offAt) else if (stateFlow.value is State.Failed) stateFlow.value = State.Idle
        }
    }

    internal fun onLost(context: Context) {
        prefs(context).edit().putLong("lastSeen", System.currentTimeMillis())
            .putBoolean("turnedOff", (stateFlow.value as? State.TurningOff)?.restart == false).apply()
    }

    internal fun returnedByItself(offAt: Long, now: Long): Boolean = offAt > 0 && now - offAt in GOING_DOWN_MS..WATCH_MS

    private fun cameBack(context: Context, offAt: Long) {
        prefs(context).edit().remove("offAt").apply()
        stateFlow.value = State.CameBack(offAt)
        LinkDiagnostics.record("power.came_back", "${(System.currentTimeMillis() - offAt) / 1000} s after turning off")
        ContinuityNotifications.result(context, context.tr(R.string.power_back_title), context.tr(R.string.power_back_body), lastsMs = null)
    }

    fun reason(problem: UpSnapClient.Problem): Int = when (problem) {
        UpSnapClient.Problem.Address -> R.string.upsnap_bad_address
        UpSnapClient.Problem.NeedsHttps -> R.string.upsnap_needs_https
        UpSnapClient.Problem.Unreachable -> R.string.upsnap_unreachable
        UpSnapClient.Problem.Login -> R.string.upsnap_bad_login
        UpSnapClient.Problem.NotAllowed -> R.string.upsnap_not_allowed
        UpSnapClient.Problem.Answer -> R.string.upsnap_bad_answer
    }

    private fun work(context: Context, action: suspend () -> Unit) {
        job?.cancel()
        app = context
        job = scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LinkDiagnostics.record("power.failed", e.javaClass.simpleName)
                stateFlow.value = State.Failed(R.string.wake_failed)
            }
        }
    }

    private fun usual(context: Context): Int? = prefs(context).getInt("usual", 0).takeIf { it > 0 }
    private fun prefs(context: Context) = context.getSharedPreferences("continuity_power", Context.MODE_PRIVATE)
}
