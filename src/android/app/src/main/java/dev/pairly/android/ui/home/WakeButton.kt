package dev.pairly.android.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.remote.PcPower
import dev.pairly.android.continuity.ui.UnlockButton
import dev.pairly.android.continuity.ui.UnlockWhenReady
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.theme.Space

/** Asleep or off: turns the PC on, through UpSnap, a device at home or this phone itself. */
@Composable
internal fun WakeButton() {
    val context = LocalContext.current
    val state by PcPower.state.collectAsStateWithLifecycle()
    if (!remember(state) { PcPower.canTurnOn(context) }) return
    val waiting = state as? PcPower.State.TurningOn
    UnlockWhenReady()
    if (waiting?.needsUnlock == true) return UnlockButton(Modifier.padding(bottom = Space.s))
    Column(Modifier.padding(bottom = Space.s)) {
        PillButton(stringResource(if (waiting != null) R.string.wake_running else R.string.power_turn_on), Icons.Rounded.PowerSettingsNew,
            enabled = waiting == null, onClick = { PcPower.turnOn(context) })
        val outcome = when {
            waiting?.session != null -> R.string.power_signing_in
            waiting?.isOn == true -> R.string.power_is_on
            waiting != null -> waiting.note
            else -> (state as? PcPower.State.Failed)?.reason
        }
        outcome?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs)) }
    }
}
