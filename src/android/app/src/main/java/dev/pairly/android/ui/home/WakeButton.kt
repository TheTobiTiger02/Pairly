package dev.pairly.android.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.pairly.android.R
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.LinkPhase
import dev.pairly.android.continuity.link.WakeOnLan
import dev.pairly.android.continuity.link.WakeRelay
import dev.pairly.android.network.PairlyConnectionService
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.theme.Space
import dev.pairly.android.ui.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Asleep or off: a phone on the same network wakes the PC, and away from home a device there does. */
@Composable
internal fun WakeButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var waking by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<String?>(null) }
    if (!remember { WakeOnLan.canWake(context) }) return
    Column(Modifier.padding(bottom = Space.s)) {
        PillButton(stringResource(if (waking) R.string.wake_running else R.string.wake_pc), Icons.Rounded.PowerSettingsNew, enabled = !waking, onClick = {
            waking = true
            outcome = null
            val expected = Link.hostId
            scope.launch(Dispatchers.IO) {
                try {
                    WakeOnLan.wake(context)
                    val relays = WakeRelay.relays(context, Link.deviceId)
                    val relayed = WakeRelay.ask(context, Link.deviceId)
                    outcome = when {
                        relayed != null -> context.tr(R.string.wake_relayed, relayed)
                        relays.isNotEmpty() -> context.tr(R.string.wake_no_relay)
                        else -> null
                    }
                    repeat(45) { second ->
                        if (Link.hostId != expected || Link.isReady) return@launch
                        if (second % 10 == 3 && Link.status.value.phase == LinkPhase.Offline) PairlyConnectionService.startConnect(context, userRetry = true)
                        delay(1_000)
                    }
                    outcome = context.tr(R.string.wake_failed)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    outcome = context.tr(R.string.wake_failed)
                } finally {
                    waking = false
                }
            }
        })
        outcome?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs)) }
    }
}
