package dev.pairly.android.ui.help

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.link.LinkDiagnostics
import dev.pairly.android.continuity.link.LinkEvent
import dev.pairly.android.network.ConnectionCheck
import dev.pairly.android.network.ConnectionCheck.Outcome
import dev.pairly.android.network.ConnectionCheck.Step
import dev.pairly.android.network.ConnectionCheck.Verdict
import dev.pairly.android.network.ConnectionPhase
import dev.pairly.android.ui.AppState
import dev.pairly.android.ui.components.CardEndingInButton
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.theme.Pairly
import dev.pairly.android.ui.theme.Space

/** Walks the connection step by step, says in plain words what blocks it, and keeps the technical details below. */
@Composable
fun ConnectionCheckScreen(state: AppState, back: () -> Unit) {
    val context = LocalContext.current
    val results = remember { androidx.compose.runtime.mutableStateMapOf<Step, Outcome>() }
    var verdict by remember { mutableStateOf<Verdict?>(null) }
    var run by remember { mutableIntStateOf(0) }
    LaunchedEffect(run) {
        results.clear()
        verdict = null
        verdict = ConnectionCheck.run(context) { step, outcome -> results[step] = outcome }
    }
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.check_title), back)
        ScreenList {
            item { CheckResult(results, verdict, state.connection.phase == ConnectionPhase.Ready) { run++ } }
            item { TechnicalDetails(state) }
        }
    }
}

@Composable
fun CheckResult(results: Map<Step, Outcome>, verdict: Verdict?, connected: Boolean, again: () -> Unit) {
    PairlyCard(Modifier.fillMaxWidth(), contentPadding = CardEndingInButton) {
        if (verdict == null) Text(stringResource(R.string.check_running), style = MaterialTheme.typography.titleMedium)
        else {
            val (title, body) = explain(verdict, connected)
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs))
        }
        Spacer(Modifier.height(Space.m))
        Step.entries.forEach { step -> StepRow(step, results[step], running = verdict == null) }
        TextButton(onClick = again, enabled = verdict != null, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.check_again)) }
    }
}

@Composable
private fun StepRow(step: Step, outcome: Outcome?, running: Boolean) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (outcome) {
                null -> if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Outcome.Ok -> Icon(Icons.Rounded.Check, contentDescription = stringResource(R.string.check_ok), tint = Pairly.style.success)
                Outcome.Skipped -> Icon(Icons.Rounded.Remove, contentDescription = stringResource(R.string.check_skipped), tint = quiet)
                else -> Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.check_failed), tint = MaterialTheme.colorScheme.error)
            }
        }
        Spacer(Modifier.width(Space.l))
        Text(
            stringResource(when (step) {
                Step.Network -> R.string.check_step_network
                Step.Discovery -> R.string.check_step_find
                Step.Session -> R.string.check_step_connect
                Step.Streams -> R.string.check_step_streams
            }),
            style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f)
        )
        step.port?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
    }
}

private fun explain(verdict: Verdict, connected: Boolean): Pair<Int, Int> = when (verdict) {
    Verdict.AllGood -> if (connected) R.string.check_good to R.string.check_good_body else R.string.check_good to R.string.check_good_offline_body
    Verdict.NoNetwork -> R.string.check_no_network to R.string.check_no_network_body
    Verdict.MobileData -> R.string.check_mobile to R.string.check_mobile_body
    Verdict.PcNotFound -> R.string.check_not_found to R.string.check_not_found_body
    Verdict.PairlyClosed -> R.string.check_closed to R.string.check_closed_body
    Verdict.SessionBlocked -> R.string.check_blocked to R.string.check_blocked_body
    Verdict.StreamsBlocked -> R.string.check_streams to R.string.check_streams_body
    Verdict.DiscoveryBlocked -> R.string.check_discovery to R.string.check_discovery_body
}

/** For a bug report: addresses, versions and the log of drops. Closed until asked for. */
@Composable
private fun TechnicalDetails(state: AppState) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) {
            Text(stringResource(R.string.settings_troubleshooting))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
        }
        if (!open) return@Column
        if (state.hasPairing) PairlyCard(Modifier.fillMaxWidth()) {
            ListRow(stringResource(R.string.settings_pc_address), subtitle = state.details.endpoint.ifBlank { stringResource(R.string.settings_not_available) })
            ListRow(stringResource(R.string.settings_security), subtitle = stringResource(if (state.details.secure) R.string.settings_pinned_wss else R.string.settings_legacy_ws))
            ListRow(stringResource(R.string.settings_protocol), subtitle = stringResource(R.string.settings_protocol_value, state.details.protocolVersion))
            ListRow(stringResource(R.string.settings_host_id), subtitle = state.details.hostId.ifBlank { stringResource(R.string.settings_legacy_pairing) })
            if (state.connection.phase == ConnectionPhase.Rejected && state.details.rejectedReason.isNotBlank()) {
                Text(state.details.rejectedReason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.height(Space.m))
        ConnectionLog()
    }
}

/** Why the connection dropped, with a report to copy or share. Its lines are for developers and stay English. */
@Composable
private fun ConnectionLog() {
    val context = LocalContext.current
    LaunchedEffect(context) { LinkDiagnostics.init(context) }
    val events by LinkDiagnostics.events.collectAsStateWithLifecycle()
    var copied by remember { mutableStateOf(false) }
    val causes = remember(events) { LinkEvent.causes(events, System.currentTimeMillis() - 24L * 60 * 60 * 1000) }
    val share = stringResource(R.string.log_share)
    PairlyCard(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.log_title), style = MaterialTheme.typography.titleMedium)
        Text(
            if (causes.isEmpty()) stringResource(R.string.log_no_drops)
            else stringResource(R.string.log_drops, causes.joinToString(", ") { "${it.first} ×${it.second}" }),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Space.xs)
        )
        Text(stringResource(R.string.log_detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs))
        Row(Modifier.padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            TextButton(onClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Pairly link report", LinkDiagnostics.report(context)))
                copied = true
            }) { Text(stringResource(if (copied) R.string.log_copied else R.string.log_copy)) }
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Pairly link report").putExtra(Intent.EXTRA_TEXT, LinkDiagnostics.report(context))
                context.startActivity(Intent.createChooser(send, share))
            }) { Text(share) }
            TextButton(onClick = { LinkDiagnostics.clear() }) { Text(stringResource(R.string.action_clear)) }
        }
        events.sortedByDescending { it.lastAt }.take(40).forEach {
            Text(
                LinkDiagnostics.line(it), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                color = if (it.event.startsWith("drop.") || LinkEvent.isUnexpectedExit(it)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 2.dp)
            )
        }
    }
}
