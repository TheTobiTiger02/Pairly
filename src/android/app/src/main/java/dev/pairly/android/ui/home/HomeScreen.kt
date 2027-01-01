package dev.pairly.android.ui.home

import dev.pairly.android.continuity.documents.LocalDocument
import dev.pairly.android.continuity.documents.DocumentsActivity
import dev.pairly.android.continuity.documents.Documents
import dev.pairly.android.continuity.documents.DocumentRow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.rounded.Description
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pairly.android.R
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.transfer.PcFilesActivity
import dev.pairly.android.continuity.ui.ContinueSetupHint
import dev.pairly.android.continuity.ui.ContinueState
import dev.pairly.android.continuity.ui.LocalActivityCard
import dev.pairly.android.continuity.ui.PcActivityCard
import dev.pairly.android.continuity.ui.openLibrary
import dev.pairly.android.continuity.ui.rememberContinueState
import dev.pairly.android.continuity.ui.rememberLibrary
import dev.pairly.android.network.ConnectionPhase
import dev.pairly.android.ui.AppState
import dev.pairly.android.ui.LocalFeatureActions
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.components.PrimaryButton
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.components.SecondaryButton
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.components.connectionLabel
import dev.pairly.android.ui.features.PowerState
import dev.pairly.android.ui.features.powerState
import dev.pairly.android.ui.onboarding.ConnectionNotice
import dev.pairly.android.ui.onboarding.PairingCallbacks
import dev.pairly.android.ui.theme.Pairly
import dev.pairly.android.ui.theme.Space
import dev.pairly.android.ui.transfers.Transfer
import dev.pairly.android.ui.transfers.TransferRow
import dev.pairly.android.ui.transfers.rememberRecent
import dev.pairly.android.ui.transfers.rememberTransfers
import kotlinx.coroutines.delay

class HomeCallbacks(
    val pairing: PairingCallbacks,
    /** Opens pairing; true goes straight to typing the code. */
    val openPairing: (typeCode: Boolean) -> Unit,
    val reconnect: () -> Unit,
    /** Sends what's on the phone's clipboard now; false when there was nothing to send. */
    val sendClipboard: () -> Boolean,
    val sendFiles: (List<Uri>) -> Unit,
    val openContinue: () -> Unit,
    val openContinueSettings: () -> Unit,
    val openTransfers: () -> Unit,
    val openCheck: () -> Unit,
    val openFeatures: () -> Unit,
    val openPower: () -> Unit,
    val dismissPower: () -> Unit
)

/**
 * Home: which PC, what it plays, what can be sent and what went over last. What still needs setting
 * up is one line at the end, never in the way.
 */
@Composable
fun HomeScreen(state: AppState, callbacks: HomeCallbacks, showPowerOffer: Boolean = true, open: ContinueState = rememberContinueState()) {
    if (!state.hasPairing) {
        NoPcHome(state, callbacks)
        return
    }
    val connected = state.connection.phase == ConnectionPhase.Ready
    val transfers = rememberTransfers()
    val unfinished = transfers.filter { it.state != Transfer.State.Done && it.state != Transfer.State.Cancelled }
    val recent = rememberRecent(transfers)
    val library = rememberLibrary(open)
    val documents = rememberDocuments()
    ScreenList(contentPadding = PaddingValues(start = Space.l, end = Space.l, top = Space.l, bottom = Space.xxxl)) {
        item { PcHeader(state) }
        if (!connected) item { OfflineCard(state, callbacks) }
        if (connected && ContinueState.supported) item { Now(open, library, callbacks) }
        if (documents.isNotEmpty()) item {
            Column {
                SectionLabel(stringResource(R.string.documents_title))
                documents.forEach { DocumentRow(it) }
            }
        }
        item { SendRow(state, callbacks) }
        if (unfinished.isNotEmpty()) item {
            PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) { unfinished.take(4).forEach { TransferRow(it) } }
        }
        if (open.ready || library != null) item { FromPc(open, library?.name) }
        if (recent.isNotEmpty()) item {
            Column {
                Row {
                    SectionLabel(stringResource(R.string.home_recent), Modifier.weight(1f).alignByBaseline())
                    if (transfers.isNotEmpty()) TextButton(onClick = callbacks.openTransfers, modifier = Modifier.alignByBaseline()) { Text(stringResource(R.string.action_show_all)) }
                }
                recent.forEach { entry ->
                    ListRow(entry.title, subtitle = entry.detail, icon = entry.icon, titleLines = 1) {
                        entry.open?.let { TextButton(onClick = it) { Text(stringResource(R.string.action_open)) } }
                    }
                }
            }
        }
        item { StillToSetUp(state, callbacks, showPowerOffer) }
    }
}

@Composable
private fun PcHeader(state: AppState) {
    val phase = state.connection.phase
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(
            state.pcName.ifBlank { stringResource(R.string.paired_pc_fallback) },
            style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        Spacer(Modifier.width(Space.m))
        Text(
            connectionLabel(phase), style = MaterialTheme.typography.bodyMedium,
            color = if (phase == ConnectionPhase.Rejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

/** The documents in use on this phone: the last few days' and whatever still needs a decision. */
@Composable
private fun rememberDocuments(): List<LocalDocument> {
    val context = LocalContext.current
    val all by remember { Documents.shelf(context).documents }.collectAsStateWithLifecycle()
    return all.filter { it.state != LocalDocument.State.Synced || System.currentTimeMillis() - it.usedAt < 3L * 24 * 60 * 60 * 1000 }.take(2)
}

/** Not connected: what is going on, and the things that help. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineCard(state: AppState, callbacks: HomeCallbacks) {
    val phase = state.connection.phase
    val rejected = phase == ConnectionPhase.Rejected
    val trying = phase == ConnectionPhase.Connecting || phase == ConnectionPhase.Authenticating || phase == ConnectionPhase.Discovering
    PairlyCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (trying) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(Space.m))
            }
            Text(state.connection.detail.ifBlank { stringResource(R.string.home_offline_detail) }, style = MaterialTheme.typography.bodyLarge)
        }
        Spacer(Modifier.height(Space.m))
        WakeButton()
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End)) {
            TextButton(onClick = callbacks.openCheck) { Text(stringResource(R.string.check_title)) }
            Button(
                onClick = { if (rejected) callbacks.openPairing(false) else callbacks.reconnect() },
                colors = ButtonDefaults.buttonColors(containerColor = Pairly.style.buttonColor, contentColor = Pairly.style.onButton)
            ) {
                Text(stringResource(if (rejected) R.string.action_pair_with_pc else R.string.action_reconnect))
            }
        }
    }
}

/** What is open on the PC, or on this phone, that can go over right now. */
@Composable
private fun Now(open: ContinueState, library: dev.pairly.android.continuity.player.PlayerCatalog?, callbacks: HomeCallbacks) {
    val onPc = open.pc?.activities.orEmpty()
    val here = open.local.firstOrNull()?.takeIf { it.playback?.playing == true || onPc.isEmpty() }
    val shown = (if (onPc.isNotEmpty()) 1 else 0) + if (here != null) 1 else 0
    val more = onPc.size + open.local.size + open.otherPhones.sumOf { it.activities.size } - shown
    Column {
        when {
            !open.on -> ContinueSetupHint(open, callbacks.openContinueSettings)
            open.ready -> {
                Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    onPc.firstOrNull()?.let { PcActivityCard(it, open, library, detailed = false) }
                    here?.let { LocalActivityCard(it, open, detailed = false) }
                }
                if (more > 0) TextButton(onClick = callbacks.openContinue, modifier = Modifier.align(Alignment.End)) {
                    Text(pluralStringResource(R.plurals.home_more_open, more, more))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SendRow(state: AppState, callbacks: HomeCallbacks) {
    val haptics = LocalHapticFeedback.current
    val ready = state.connection.isReady
    var clipboardResult by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(clipboardResult) { if (clipboardResult != null) { delay(2_500); clipboardResult = null } }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris -> if (uris.isNotEmpty()) callbacks.sendFiles(uris) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) callbacks.sendFiles(uris) }
    Column {
        SectionLabel(stringResource(R.string.home_send_to_pc))
        Spacer(Modifier.height(Space.s))
        val large = LocalDensity.current.fontScale > 1.3f
        val buttons: @Composable (Modifier) -> Unit = { size ->
            PillButton(stringResource(R.string.home_send_photos), Icons.Rounded.PhotoLibrary, { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }, size, ready)
            PillButton(stringResource(R.string.home_send_files), Icons.Rounded.Folder, { files.launch(arrayOf("*/*")) }, size, ready)
            PillButton(stringResource(R.string.home_send_clipboard), Icons.Rounded.ContentPaste, {
                val sent = callbacks.sendClipboard()
                clipboardResult = sent
                if (sent) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }, size, ready)
        }
        if (large) Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) { buttons(Modifier.fillMaxWidth()) }
        else Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) { buttons(Modifier.weight(1f)) }
        AnimatedVisibility(clipboardResult != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(
                stringResource(if (clipboardResult == true) R.string.home_clipboard_sent else R.string.home_clipboard_empty),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.s, start = Space.xs).semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun FromPc(open: ContinueState, library: String?) {
    val context = LocalContext.current
    Column {
        SectionLabel(stringResource(R.string.home_from_pc))
        if (open.ready) ListRow(stringResource(R.string.documents_title), icon = Icons.Rounded.Description,
            onClick = { context.startActivity(android.content.Intent(context, DocumentsActivity::class.java)) })
        if (open.may(Access.FOLDERS)) ListRow(
            stringResource(R.string.pc_files_title), icon = Icons.Rounded.Folder,
            onClick = { context.startActivity(android.content.Intent(context, PcFilesActivity::class.java)) }
        )
        if (!library.isNullOrBlank()) ListRow(library, icon = Icons.Rounded.VideoLibrary, onClick = { openLibrary(context) })
    }
}

/** At most two quiet lines: features waiting for a permission, and Power mode (which can be put away for good). */
@Composable
private fun StillToSetUp(state: AppState, callbacks: HomeCallbacks, showPowerOffer: Boolean) {
    val missing = state.permissions.missing.size
    val power = state.shizuku.powerState()
    var hidden by rememberSaveable(power) { mutableStateOf(false) }
    val offer = when (power) {
        PowerState.Off -> showPowerOffer && missing == 0
        PowerState.On -> false
        else -> !hidden
    }
    Column {
        if (missing > 0) ListRow(
            pluralStringResource(R.plurals.home_missing, missing, missing),
            subtitle = stringResource(R.string.home_missing_detail), icon = Icons.Rounded.Tune, onClick = callbacks.openFeatures
        )
        if (offer) ListRow(
            stringResource(when (power) {
                PowerState.Problem -> R.string.power_problem
                PowerState.Paused -> R.string.power_paused
                PowerState.NotAllowed -> R.string.power_allow
                else -> R.string.power_title
            }),
            subtitle = stringResource(if (power == PowerState.Off) R.string.home_power_offer else R.string.home_power_check),
            icon = Icons.Rounded.Bolt, onClick = callbacks.openPower
        ) {
            IconButton(onClick = { if (power == PowerState.Off) callbacks.dismissPower() else hidden = true }) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_hide))
            }
        }
    }
}

// --- No PC yet -------------------------------------------------------------------------------------

@Composable
private fun NoPcHome(state: AppState, callbacks: HomeCallbacks) {
    val actions = LocalFeatureActions.current
    var wrongCode by remember { mutableStateOf(false) }
    val busy = state.connection.phase == ConnectionPhase.Connecting || state.connection.phase == ConnectionPhase.Authenticating
    LaunchedEffect(Unit) { if (state.discoveredPcs.isEmpty()) callbacks.pairing.discover() }
    ScreenList(contentPadding = PaddingValues(start = Space.xl, end = Space.xl, top = Space.l, bottom = Space.xxxl)) {
        item { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge) }
        item {
            Column(Modifier.padding(top = Space.xxxl)) {
                Text(stringResource(R.string.onboarding_connect_title), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(Space.s))
                Text(stringResource(R.string.home_connect_body), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(Space.xl))
                if (actions.canScanQr) {
                    PrimaryButton(stringResource(R.string.action_scan_qr), enabled = !busy, icon = Icons.Rounded.QrCodeScanner, onClick = {
                        wrongCode = false
                        actions.scanQr(onLink = callbacks.pairing.pairWithLink, onInvalid = { wrongCode = true })
                    })
                    Spacer(Modifier.height(Space.s))
                }
                SecondaryButton(stringResource(R.string.action_enter_code_instead), enabled = !busy, onClick = { callbacks.openPairing(true) })
                if (wrongCode) Text(
                    stringResource(R.string.scan_not_pairing_code), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = Space.m)
                )
            }
        }
        if (busy || state.connection.phase == ConnectionPhase.Rejected && state.connection.detail.isNotBlank()) item { ConnectionNotice(state.connection) }
        if (state.discoveredPcs.isNotEmpty()) item {
            Column {
                SectionLabel(stringResource(R.string.home_found))
                Spacer(Modifier.height(Space.s))
                PairlyCard(Modifier.fillMaxWidth()) {
                    state.discoveredPcs.forEach { pc ->
                        ListRow(pc.name, subtitle = if (pc.isSecurePairingCompatible) null else stringResource(R.string.discovery_incompatible), icon = Icons.Rounded.Computer) {
                            if (pc.isSecurePairingCompatible) TextButton(onClick = { callbacks.openPairing(true) }, enabled = !busy) { Text(stringResource(R.string.action_pair)) }
                        }
                    }
                }
            }
        }
        item { TextButton(onClick = callbacks.openCheck, modifier = Modifier.offset(x = -Space.m)) { Text(stringResource(R.string.home_trouble)) } }
    }
}
