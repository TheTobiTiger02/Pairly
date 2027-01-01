package dev.pairly.android.continuity.ui

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import dev.pairly.android.R
import dev.pairly.android.continuity.link.RemoteLink
import dev.pairly.android.continuity.remote.PcPower
import dev.pairly.android.continuity.remote.PcUnlock
import dev.pairly.android.ui.LocalFeatureActions
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.theme.Space
import dev.pairly.android.ui.tr
import kotlinx.coroutines.launch

/** Asks for the fingerprint by itself once the PC that was turned on from here waits at its sign-in screen. */
@Composable
internal fun UnlockWhenReady() {
    val activity = LocalActivity.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val power by PcPower.state.collectAsStateWithLifecycle()
    val waiting = (power as? PcPower.State.TurningOn)?.takeIf { it.needsUnlock }
    LaunchedEffect(waiting?.since) { if (waiting != null) lifecycle.withResumed { PcUnlock.startOnce(activity, waiting.since) } }
}

@Composable
internal fun UnlockButton(modifier: Modifier = Modifier) {
    val activity = LocalActivity.current
    val state by PcUnlock.state.collectAsStateWithLifecycle()
    val working = state == PcUnlock.State.Working
    Column(modifier) {
        PillButton(stringResource(if (working) R.string.unlock_working else R.string.unlock_action), Icons.Rounded.Fingerprint, { activity?.let(PcUnlock::start) }, Modifier.fillMaxWidth(), enabled = !working)
        (state as? PcUnlock.State.Failed)?.let {
            Text(it.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = Space.xs, top = Space.s, end = Space.xs))
        }
    }
}

/** Not set up yet: where that starts, and the scanner for the code shown there. */
@Composable
internal fun UnlockSetupRow() {
    val context = LocalContext.current
    val actions = LocalFeatureActions.current
    ListRow(stringResource(R.string.unlock_setup), subtitle = stringResource(R.string.unlock_setup_detail), icon = Icons.Rounded.Fingerprint, onClick = {
        actions.scanQr({ }) { Toast.makeText(context, context.tr(R.string.unlock_not_code), Toast.LENGTH_LONG).show() }
    })
}

/** Any app or web page can open such a link, so nothing happens before the user says so. */
@Composable
internal fun UnlockSetupDialog(link: RemoteLink, onClose: () -> Unit) {
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!working) onClose() },
        title = { Text(stringResource(if (done) R.string.unlock_done_title else R.string.unlock_dialog_title, link.pcName)) },
        text = { Text(problem ?: stringResource(if (done) R.string.unlock_done else if (working) R.string.unlock_setting_up else R.string.unlock_dialog_body)) },
        confirmButton = {
            if (done || problem != null) TextButton(onClick = onClose) { Text(stringResource(if (done) R.string.action_done else android.R.string.ok)) }
            else TextButton(enabled = !working && activity != null, onClick = {
                working = true
                scope.launch {
                    val said = PcUnlock.enroll(activity!!, link)
                    problem = said
                    done = said == null
                    working = false
                }
            }) { Text(stringResource(R.string.unlock_allow)) }
        },
        dismissButton = { if (!done && problem == null) TextButton(enabled = !working, onClick = onClose) { Text(stringResource(R.string.action_cancel)) } }
    )
}
