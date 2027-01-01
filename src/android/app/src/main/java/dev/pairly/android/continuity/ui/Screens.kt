package dev.pairly.android.continuity.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.apps.AppCatalog
import dev.pairly.android.continuity.apps.Choices
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.handoff.HandoffRecord
import dev.pairly.android.continuity.link.HandoffNotice
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.player.LibraryActivity
import dev.pairly.android.continuity.player.PlayerCatalog
import dev.pairly.android.continuity.player.rememberPlayerCatalog
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.HandoffModes
import dev.pairly.android.continuity.protocol.HandoffStatus
import dev.pairly.android.continuity.protocol.TimelineEntry
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.ui.components.CardEndingInButton
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.components.SecondaryButton
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.theme.Space
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** The recordings library the PC offers, or null while it offers none. */
@Composable
internal fun rememberLibrary(state: ContinueState): PlayerCatalog? =
    if (state.may(Access.LIBRARY))
        rememberPlayerCatalog(Link.hostId, state.pc?.activities.orEmpty().filter { it.playback != null }.map { it.title }.sorted())
    else null

internal fun openLibrary(context: Context) =
    context.startActivity(Intent(context, LibraryActivity::class.java).putExtra("host", Link.hostId))

/** Something open on the PC. Media can be controlled from here; the filled button brings it to this phone. */
@Composable
internal fun PcActivityCard(activity: Activity, state: ContinueState, library: PlayerCatalog?, detailed: Boolean) {
    val context = LocalContext.current
    val preferences by Choices.preferences.collectAsStateWithLifecycle()
    val pc = state.pc ?: return
    val recording = library?.takeIf { it.matches(activity) && pc.deviceId == Link.hostId && state.grants and Access.REMOTE != 0 }
    val document = activity.document
    val streams = recording == null && document == null && (activity.kind == ActivityKind.WindowStream ||
        (activity.content?.provider == "unknown" && activity.window != null))
    val tablet = document?.let { dev.pairly.android.continuity.documents.others(state.otherPhones).firstOrNull() }
    ActivityCard(
        if (document == null) activity else activity.copy(title = document.name),
        where = when {
            activity.playback?.playing == true -> stringResource(R.string.now_playing_pc)
            activity.playback != null -> stringResource(R.string.now_paused_pc)
            else -> stringResource(R.string.now_open_pc)
        },
        actionLabel = stringResource(if (streams) R.string.watch_here else R.string.continue_here),
        actionIcon = if (streams) Icons.Rounded.Visibility else Icons.Rounded.Smartphone,
        onAction = {
            if (recording != null) context.startActivity(Intent(context, LibraryActivity::class.java)
                .putExtra("host", pc.deviceId).putExtra("recording", recording.current).putExtra("session", recording.session))
            else HandoffEngine.continueWith(activity, pc.deviceId, Link.deviceId)
        },
        enabled = state.ready,
        remote = RemoteControl { action, position, volume -> HandoffEngine.command(pc.deviceId, activity.id, action, position, volume) },
        showVolume = detailed,
        secondaryAction = if (tablet != null) CardAction(stringResource(R.string.documents_on, tablet.name)) {
            dev.pairly.android.continuity.documents.Documents.openFrom(activity, tablet.deviceId)
        } else if (detailed && !streams && activity.window != null && (recording == null || state.grants and Access.STREAM != 0)) {
            CardAction(stringResource(R.string.watch_here)) { HandoffEngine.pull(pc.deviceId, activity.id, activity.title, HandoffModes.STREAM) }
        } else null,
        choiceLabel = remember(preferences, activity) { rememberedLabel(activity, pc.deviceId, Link.deviceId) },
        tapHeader = recording != null,
        onChangeChoice = if (!detailed || recording != null) null else ({ HandoffEngine.continueWith(activity, pc.deviceId, Link.deviceId, ask = true) })
    )
}

/** Something open on this phone, ready to go on at the PC. */
@Composable
internal fun LocalActivityCard(activity: Activity, state: ContinueState, detailed: Boolean) {
    val preferences by Choices.preferences.collectAsStateWithLifecycle()
    ActivityCard(
        activity,
        where = stringResource(if (activity.playback?.playing == true) R.string.now_playing_phone else R.string.now_open_phone),
        actionLabel = stringResource(R.string.continue_on_pc),
        actionIcon = Icons.Rounded.Computer,
        onAction = { HandoffEngine.continueWith(activity, Link.deviceId, Link.hostId) },
        enabled = state.ready,
        secondaryAction = if (detailed && activity.kind != ActivityKind.WindowStream) {
            CardAction(stringResource(R.string.show_screen_on_pc)) { HandoffEngine.sendTo(activityId = activity.id, mode = HandoffModes.STREAM) }
        } else null,
        choiceLabel = remember(preferences, activity) { rememberedLabel(activity, Link.deviceId, Link.hostId) },
        onChangeChoice = if (detailed) ({ HandoffEngine.continueWith(activity, Link.deviceId, Link.hostId, ask = true) }) else null
    )
}

/** Everything that can move between the devices, and what moved lately. Home shows only the first of these. */
@Composable
fun ContinueScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val state = rememberContinueState()
    val library = rememberLibrary(state)
    val context = LocalContext.current
    var pickApp by remember { mutableStateOf(false) }
    if (pickApp) {
        AppPickerSheet(onDismiss = { pickApp = false }, onPick = { app ->
            pickApp = false
            HandoffEngine.continueWith(AppCatalog.activity(context, app), Link.deviceId, Link.hostId)
        })
    }
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.continue_title), onBack) {
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.continue_settings_title)) }
        }
        ScreenList {
            if (!state.ready) item { ContinueSetupHint(state, onSettings) }
            val onPc = state.pc?.activities.orEmpty()
            if (onPc.isNotEmpty()) item { SectionLabel(stringResource(R.string.now_open_pc)) }
            onPc.forEach { activity -> item(key = "pc-${activity.id}") { PcActivityCard(activity, state, library, detailed = true) } }
            if (state.local.isNotEmpty()) item { SectionLabel(stringResource(R.string.now_open_phone)) }
            state.local.forEach { activity -> item(key = "local-${activity.id}") { LocalActivityCard(activity, state, detailed = true) } }
            state.otherPhones.forEach { phone ->
                if (phone.activities.isNotEmpty()) item { SectionLabel(stringResource(R.string.now_open_on, phone.name)) }
                phone.activities.take(2).forEach { activity ->
                    item(key = "${phone.deviceId}-${activity.id}") {
                        ActivityCard(activity, null, stringResource(R.string.continue_here), Icons.Rounded.Smartphone,
                            onAction = { HandoffEngine.pull(phone.deviceId, activity.id, activity.title) }, enabled = state.ready)
                    }
                }
            }
            if (state.ready && onPc.isEmpty() && state.local.isEmpty()) item { EmptyCard(stringResource(R.string.continue_empty)) }
            if (state.ready) item {
                SecondaryButton(stringResource(R.string.continue_another_app), onClick = { pickApp = true }, icon = Icons.Rounded.Apps)
            }
            item { RecentHandoffs() }
        }
    }
}

/** Why nothing can be continued yet, and the one step that is missing. */
@Composable
fun ContinueSetupHint(state: ContinueState, onSettings: () -> Unit) {
    PairlyCard(Modifier.fillMaxWidth(), contentPadding = if (state.on) PaddingValues(Space.l) else CardEndingInButton) {
        Text(stringResource(R.string.continue_intro_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(if (state.allowed || state.grants == 0 && !state.on) R.string.continue_intro_body else R.string.continue_setup),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xs)
        )
        if (!state.on) TextButton(onClick = onSettings, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.action_set_up)) }
    }
}

/** What the running or last handoff is doing, at the bottom of whichever screen is open. */
@Composable
fun NoticeHost(modifier: Modifier = Modifier) {
    var notice by remember { mutableStateOf<HandoffNotice?>(null) }
    LaunchedEffect(Unit) {
        Link.notices.collect { incoming -> notice = incoming.copy(title = incoming.title.ifBlank { notice?.title.orEmpty() }) }
    }
    LaunchedEffect(notice) { if (notice?.done == true) { delay(4_000); notice = null } }
    AnimatedVisibility(notice != null, modifier.padding(Space.l), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        notice?.let { NoticeBanner(it) }
    }
}

@Composable
private fun NoticeBanner(notice: HandoffNotice) {
    val context = LocalContext.current
    val content = if (notice.failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inverseOnSurface
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (notice.failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.inverseSurface,
        contentColor = content,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            if (!notice.done) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = content)
                Spacer(Modifier.width(Space.m))
            }
            Column {
                if (notice.title.isNotBlank()) Text(notice.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(HandoffTexts.show(context, notice.text), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun RecentHandoffs() {
    val records by HandoffEngine.history.recent.collectAsStateWithLifecycle()
    val timeline by HandoffEngine.timeline.collectAsStateWithLifecycle()
    // This phone's own handoffs come with live state and retry; the rest of the shared timeline follows.
    val earlier = remember(records, timeline) { timeline.filter { entry -> records.none { it.requestId == entry.requestId } } }
    val peers by Link.peers.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val thisPhone = stringResource(R.string.this_phone)
    val gone = stringResource(R.string.device_unavailable)
    fun name(id: String) = if (id == Link.deviceId) thisPhone else peers.firstOrNull { it.deviceId == id }?.name ?: gone
    if (records.isEmpty() && earlier.isEmpty()) return
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.handoffs_recent), Modifier.weight(1f))
            TextButton(onClick = { HandoffEngine.clearTimeline() }) { Text(stringResource(R.string.handoffs_clear)) }
        }
        PairlyCard(Modifier.fillMaxWidth()) {
            records.forEach { record -> RecordRow(record, ::name) { stream -> if (record.unconfirmed) confirm = record.requestId to stream else HandoffEngine.recover(record.requestId, stream) } }
            earlier.forEach { entry -> TimelineRow(entry, ::name) }
        }
    }
    confirm?.let { request ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(stringResource(R.string.handoff_retry_title)) },
            text = { Text(stringResource(R.string.handoff_retry_body)) },
            confirmButton = { TextButton(onClick = { confirm = null; HandoffEngine.recover(request.first, request.second) }) { Text(stringResource(R.string.action_try_again)) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
}

@Composable
private fun RecordRow(record: HandoffRecord, name: (String) -> String, recover: (stream: Boolean) -> Unit) {
    val context = LocalContext.current
    val peers by Link.peers.collectAsStateWithLifecycle()
    val local by HandoffEngine.local.collectAsStateWithLifecycle()
    val status by Link.status.collectAsStateWithLifecycle()
    val availability = remember(record, peers, local, status) { HandoffEngine.recovery(record) }
    val couldStream = record.intent.source == Link.deviceId || record.intent.activity?.window != null ||
        peers.any { it.deviceId == record.intent.source && it.kind == "phone" }
    val outcome = stringResource(outcome(record.status, record.unconfirmed))
    val detail = record.detail.takeIf { record.status == HandoffStatus.Failed || record.status == HandoffStatus.Fallback }?.let { HandoffTexts.show(context, it) }
    ListRow(
        record.title,
        subtitle = listOfNotNull(
            "${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(record.startedAt))} · ${name(record.intent.target)} · $outcome",
            detail?.takeIf { it != outcome }
        ).joinToString("\n")
    )
    if (record.recoverable || record.status == HandoffStatus.Fallback) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (record.recoverable) TextButton(enabled = availability.first, onClick = { recover(false) }) { Text(stringResource(R.string.action_try_again)) }
            if (couldStream) TextButton(enabled = availability.second, onClick = { recover(true) }) { Text(stringResource(R.string.handoff_stream_instead)) }
        }
    }
}

/** A handoff from the shared timeline: when, where to, how it ended, and "Open" when it can be opened here. */
@Composable
private fun TimelineRow(entry: TimelineEntry, name: (String) -> String) {
    val started = remember(entry.startedAt) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(Wire.parseTime(entry.startedAt)))
    }
    ListRow(entry.title, subtitle = "$started · ${name(entry.targetDeviceId)} · ${stringResource(outcome(entry.status, entry.unconfirmed))}") {
        if (HandoffEngine.canReopen(entry)) TextButton(onClick = { HandoffEngine.reopen(entry) }) { Text(stringResource(R.string.action_open)) }
    }
}

private fun outcome(status: HandoffStatus?, unconfirmed: Boolean): Int = when {
    unconfirmed -> R.string.handoff_unconfirmed
    status == HandoffStatus.Opened -> R.string.handoff_opened
    status == HandoffStatus.Fallback -> R.string.handoff_fallback
    status == HandoffStatus.Failed -> R.string.handoff_failed
    else -> R.string.handoff_running
}
