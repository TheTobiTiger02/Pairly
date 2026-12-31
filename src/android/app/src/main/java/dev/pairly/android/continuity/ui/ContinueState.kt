package dev.pairly.android.continuity.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.enabled
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.optionChanges
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.PeerInfo

/** What the PC and this phone have open right now, and what this phone may do on the PC. */
data class ContinueState(
    /** What the PC allows this phone, as [Access] bits. */
    val grants: Int = 0,
    /** "Share what's open with my PC" is on here. */
    val on: Boolean = false,
    val linked: Boolean = false,
    val pc: PeerInfo? = null,
    val local: List<Activity> = emptyList(),
    val otherPhones: List<PeerInfo> = emptyList()
) {
    val allowed: Boolean get() = grants and Access.HANDOFF != 0
    val ready: Boolean get() = linked && allowed && on
    fun may(access: Int): Boolean = linked && grants and access != 0

    companion object {
        val supported: Boolean get() = Build.VERSION.SDK_INT >= 29
    }
}

@Composable
fun rememberContinueState(): ContinueState {
    val context = LocalContext.current
    val status by Link.status.collectAsStateWithLifecycle()
    val peers by Link.peers.collectAsStateWithLifecycle()
    val local by HandoffEngine.local.collectAsStateWithLifecycle()
    val on = remember(optionChanges) { enabled(context, "handoff") }
    LaunchedEffect(status.isReady, on) { if (status.isReady && on) HandoffEngine.refresh() }
    return ContinueState(
        grants = ContinuitySession.grants,
        on = on,
        linked = status.isReady,
        pc = peers.firstOrNull { it.kind == "pc" },
        local = local,
        otherPhones = peers.filter { it.kind != "pc" && it.online }
    )
}
