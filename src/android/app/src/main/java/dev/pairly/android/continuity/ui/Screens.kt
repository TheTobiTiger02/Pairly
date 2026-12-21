package dev.pairly.android.continuity.ui

import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.player.LibraryActivity
import dev.pairly.android.continuity.player.LibraryEntry
import dev.pairly.android.continuity.player.rememberPlayerCatalog
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.continuity.apps.Choices
import dev.pairly.android.continuity.apps.AppCatalog
import androidx.compose.material.icons.rounded.Apps
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.pairly.android.R
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.link.HandoffNotice
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.LinkPhase
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.HandoffModes
import dev.pairly.android.continuity.protocol.HostEndpoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ContinueScreen(onSettings: (() -> Unit)?) {
    val status by Link.status.collectAsStateWithLifecycle()
    val peers by Link.peers.collectAsStateWithLifecycle()
    val local by HandoffEngine.local.collectAsStateWithLifecycle()
    val pc = peers.firstOrNull { it.kind == "pc" }
    val library = if (status.isReady && ContinuitySession.grants and Access.LIBRARY != 0)
        rememberPlayerCatalog(Link.hostId, pc?.activities.orEmpty().filter { it.playback != null }.map { it.title }.sorted())
    else null
    val otherPhones = peers.filter { it.kind != "pc" && it.online }
    val ready = status.phase == LinkPhase.Ready && dev.pairly.android.continuity.sharing(LocalContext.current)
    var notice by remember { mutableStateOf<HandoffNotice?>(null) }
    var pickApp by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val preferences by Choices.preferences.collectAsStateWithLifecycle()
    val context = LocalContext.current
    if (pickApp) {
        AppPickerSheet(onDismiss = { pickApp = false }, onPick = { app ->
            pickApp = false
            HandoffEngine.continueWith(AppCatalog.activity(context, app), Link.deviceId, Link.hostId)
        })
    }

    LaunchedEffect(Unit) {
        HandoffEngine.refresh()
        Link.notices.collect { incoming ->
            notice = incoming.copy(title = incoming.title.ifBlank { notice?.title.orEmpty() })
        }
    }
    LaunchedEffect(notice) {
        if (notice?.done == true) {
            delay(4_000)
            notice = null
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(
                contentPadding = PaddingValues(start = Tokens.Space5, end = Tokens.Space5, top = Tokens.Space4, bottom = 120.dp),
                modifier = Modifier.fillMaxSize().widthIn(max = 720.dp).align(Alignment.TopCenter)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(context.getString(dev.pairly.android.R.string.continue_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                        if (status.isReady && dev.pairly.android.continuity.ContinuitySession.grants and Access.REMOTE_PANEL != 0) IconButton(onClick = {
                            context.startActivity(android.content.Intent(context, dev.pairly.android.continuity.remote.RemoteActivity::class.java))
                        }) { Icon(Icons.Rounded.Mouse, contentDescription = "Remote for your PC") }
                        if (status.isReady && dev.pairly.android.continuity.ContinuitySession.grants and Access.FOLDERS != 0) IconButton(onClick = {
                            context.startActivity(android.content.Intent(context, dev.pairly.android.continuity.transfer.PcFilesActivity::class.java))
                        }) { Icon(Icons.Rounded.Folder, contentDescription = "Files on your PC") }
                        if (onSettings != null) IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
                    }
                    Spacer(Modifier.height(Tokens.Space2))
                    StatusPill(status, pc?.name)
                    if (library != null) LibraryEntry(library.name)
                    // Asleep or off: a phone on the same network wakes it, and away from home a device there does.
                    if (status.phase == LinkPhase.Offline && remember { dev.pairly.android.continuity.link.WakeOnLan.canWake(context) }) {
                        var waking by remember { mutableStateOf(false) }
                        var outcome by remember { mutableStateOf<String?>(null) }
                        TextButton(enabled = !waking, onClick = {
                            waking = true
                            outcome = null
                            val expected = Link.hostId
                            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                              try {
                                dev.pairly.android.continuity.link.WakeOnLan.wake(context)
                                val relays = dev.pairly.android.continuity.link.WakeRelay.relays(context, Link.deviceId)
                                val relayed = dev.pairly.android.continuity.link.WakeRelay.ask(context, Link.deviceId)
                                outcome = when {
                                    relayed != null -> "$relayed sent the wake signal."
                                    relays.isNotEmpty() -> "No device at home answered. At home, this phone wakes it itself."
                                    else -> null
                                }
                                repeat(45) { second ->
                                    if (Link.hostId != expected || Link.isReady) return@launch
                                    if (second % 10 == 3 && Link.status.value.phase == LinkPhase.Offline)
                                        dev.pairly.android.network.PairlyConnectionService.startConnect(context, userRetry = true)
                                    delay(1000)
                                }
                                outcome = "PC didn’t connect. Check power and network, then retry."
                              } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                              } catch (_: Exception) {
                                outcome = "Couldn’t wake the PC. Check the home network and retry."
                              } finally {
                                waking = false
                              }
                            }
                        }) { Text(if (waking) "Waking and connecting…" else "Wake and Connect") }
                        outcome?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }


                // One "now": what the user most likely moves next. What this phone plays goes to the PC;
                // otherwise what the PC has comes here. Everything else waits under More.
                val pcActivities = pc?.activities.orEmpty()
                val localFirst = local.firstOrNull()?.playback?.playing == true || pcActivities.isEmpty()
                val pcNow = pcActivities.firstOrNull()
                val localNow = local.firstOrNull()

                @Composable
                fun PcCard(activity: dev.pairly.android.continuity.protocol.Activity, hero: Boolean) {
                    val recording = library?.takeIf { it.matches(activity) && pc?.deviceId == Link.hostId &&
                        ContinuitySession.grants and Access.REMOTE != 0 }
                    val streams = recording == null && (activity.kind == ActivityKind.WindowStream ||
                        (activity.content?.provider == "unknown" && activity.window != null))
                    ActivityCard(activity, if (streams) "Watch here" else "Continue here",
                        if (streams) Icons.Rounded.Cast else Icons.Rounded.Smartphone,
                        onAction = {
                            if (recording != null) {
                                context.startActivity(Intent(context, LibraryActivity::class.java)
                                    .putExtra("host", pc!!.deviceId).putExtra("recording", recording.current)
                                    .putExtra("session", recording.session))
                            } else HandoffEngine.continueWith(activity, pc!!.deviceId, Link.deviceId)
                        },
                        tapHeader = recording != null, hero = hero, enabled = ready,
                        choiceLabel = preferences.let { rememberedLabel(activity, pc!!.deviceId, Link.deviceId) },
                        onChangeChoice = if (recording != null) null else ({
                            HandoffEngine.continueWith(activity, pc!!.deviceId, Link.deviceId, ask = true)
                        }),
                        // Only the "now" card carries remote controls; the rest stay one line of buttons.
                        remote = if (hero) RemoteControl { action, position, volume -> HandoffEngine.command(pc!!.deviceId, activity.id, action, position, volume) } else null,
                        secondaryAction = if (!streams && activity.window != null &&
                            (recording == null || ContinuitySession.grants and Access.STREAM != 0)) {
                            CardAction("Stream", Icons.Rounded.Cast) { HandoffEngine.pull(pc!!.deviceId, activity.id, activity.title, HandoffModes.STREAM) }
                        } else null)
                }

                @Composable
                fun LocalCard(activity: dev.pairly.android.continuity.protocol.Activity, hero: Boolean) {
                    ActivityCard(activity, "Continue on PC",
                        Icons.Rounded.Computer,
                        onAction = { HandoffEngine.continueWith(activity, Link.deviceId, Link.hostId) }, hero = hero, enabled = ready,
                        secondaryAction = if (activity.kind != ActivityKind.WindowStream) {
                            CardAction("Mirror", Icons.Rounded.Cast) { HandoffEngine.sendTo(activityId = activity.id, mode = HandoffModes.STREAM) }
                        } else null,
                        choiceLabel = preferences.let { rememberedLabel(activity, Link.deviceId, Link.hostId) },
                        onChangeChoice = { HandoffEngine.continueWith(activity, Link.deviceId, Link.hostId, ask = true) })
                }

                val nowCards = buildList<Pair<String, @Composable (Boolean) -> Unit>> {
                    val pcEntry = pcNow?.let { activity -> "On ${pc?.name ?: "your PC"}" to @Composable { hero: Boolean -> PcCard(activity, hero) } }
                    val localEntry = localNow?.let { activity -> "On this phone" to @Composable { hero: Boolean -> LocalCard(activity, hero) } }
                    if (localFirst) { localEntry?.let(::add); pcEntry?.let(::add) } else { pcEntry?.let(::add); localEntry?.let(::add) }
                }
                if (nowCards.isEmpty()) {
                    item {
                        SectionTitle("Now")
                        EmptyCard(if (ready) "Play something or open a page here or on your PC, and it'll show up here, ready to move."
                            else context.getString(dev.pairly.android.R.string.continue_setup))
                    }
                }
                nowCards.forEachIndexed { index, (title, card) ->
                    item(key = "now-$title") {
                        SectionTitle(title)
                        Box(Modifier.padding(bottom = Tokens.Space3)) { card(index == 0) }
                    }
                }

                val morePc = pcActivities.drop(1)
                val moreLocal = local.drop(1)
                val phoneItems = otherPhones.sumOf { it.activities.take(2).size }
                item {
                    TextButton(onClick = { showMore = !showMore }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (showMore) "Less" else if (morePc.size + moreLocal.size + phoneItems > 0) "More (${morePc.size + moreLocal.size + phoneItems})" else "More")
                    }
                }
                item { RecentHandoffs() }
                if (showMore) {
                    if (morePc.isNotEmpty()) item { SectionTitle("Also on ${pc?.name ?: "your PC"}") }
                    morePc.forEach { activity ->
                        item(key = "pc-${activity.id}") { Box(Modifier.padding(bottom = Tokens.Space3)) { PcCard(activity, false) } }
                    }
                    otherPhones.forEach { phone ->
                        if (phone.activities.isNotEmpty()) item { SectionTitle("On ${phone.name}") }
                        phone.activities.take(2).forEach { activity ->
                            item(key = "${phone.deviceId}-${activity.id}") {
                                Box(Modifier.padding(bottom = Tokens.Space3)) {
                                    ActivityCard(activity, "Continue here", Icons.Rounded.Smartphone,
                                        onAction = { HandoffEngine.pull(phone.deviceId, activity.id, activity.title) }, enabled = ready)
                                }
                            }
                        }
                    }
                    if (moreLocal.isNotEmpty()) item { SectionTitle("Also on this phone") }
                    moreLocal.forEach { activity ->
                        item(key = "local-${activity.id}") { Box(Modifier.padding(bottom = Tokens.Space3)) { LocalCard(activity, false) } }
                    }
                    item {
                        OutlinedButton(onClick = { pickApp = true }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Tokens.Space2))
                            Text("Continue another app on ${pc?.name ?: "PC"}…")
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = notice != null,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter).padding(Tokens.Space4)
            ) {
                notice?.let { NoticeBanner(it) }
            }
        }
    }
}

@Composable
private fun NoticeBanner(notice: HandoffNotice) {
    Surface(
        shape = RoundedCornerShape(Tokens.CardRadius),
        color = if (notice.failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.inverseSurface,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(Tokens.Space4), verticalAlignment = Alignment.CenterVertically) {
            if (!notice.done) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.inverseOnSurface)
                Spacer(Modifier.width(Tokens.Space3))
            }
            Column {
                if (notice.title.isNotBlank()) {
                    Text(notice.title, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        color = if (notice.failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inverseOnSurface)
                }
                Text(notice.text, style = MaterialTheme.typography.bodyMedium,
                    color = if (notice.failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inverseOnSurface)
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
    val local by HandoffEngine.local.collectAsStateWithLifecycle()
    val status by Link.status.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    fun name(id: String) = if (id == Link.deviceId) "This phone" else peers.firstOrNull { it.deviceId == id }?.name ?: "Unavailable device"
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space2)) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text("Recent handoffs (${records.size + earlier.size}) · ${if (expanded) "Hide" else "Show"}")
        }
        if (expanded) {
            TextButton(onClick = { HandoffEngine.clearTimeline() }, modifier = Modifier.align(Alignment.End)) { Text("Clear on all devices") }
            if (records.isEmpty() && earlier.isEmpty()) Text("No handoffs yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            records.forEach { record ->
                val availability = remember(record, peers, local, status) { HandoffEngine.recovery(record) }
                val couldStream = record.intent.source == Link.deviceId || record.intent.activity?.window != null ||
                    peers.any { it.deviceId == record.intent.source && it.kind == "phone" }
                Card(shape = RoundedCornerShape(Tokens.CardRadius), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Tokens.Space4), verticalArrangement = Arrangement.spacedBy(Tokens.Space2)) {
                        Text(record.title, style = MaterialTheme.typography.titleMedium)
                        Text("${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(record.startedAt))} · ${name(record.intent.source)} → ${name(record.intent.target)}",
                            style = MaterialTheme.typography.bodySmall)
                        Text(record.outcome)
                        Text(record.detail, style = MaterialTheme.typography.bodySmall)
                        if (record.recoverable || record.status == dev.pairly.android.continuity.protocol.HandoffStatus.Fallback) {
                            availability.third?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space2)) {
                                if (record.recoverable) OutlinedButton(enabled = availability.first, onClick = {
                                    if (record.unconfirmed) confirm = record.requestId to false else HandoffEngine.recover(record.requestId)
                                }) { Text("Retry") }
                                if (couldStream) OutlinedButton(enabled = availability.second, onClick = {
                                    if (record.unconfirmed) confirm = record.requestId to true else HandoffEngine.recover(record.requestId, true)
                                }) { Text("Stream instead") }
                            }
                        }
                    }
                }
            }
            earlier.forEach { entry -> TimelineCard(entry, ::name) }
        }
    }
    confirm?.let { request ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Retry handoff?") },
            text = { Text("The destination hasn't confirmed this transfer. The activity may already have opened. Try again?") },
            confirmButton = { TextButton(onClick = { confirm = null; HandoffEngine.recover(request.first, request.second) }) { Text("Try again") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

/** A handoff from the shared timeline: when, from where to where, how it ended, and "Open here" when it can. */
@Composable
private fun TimelineCard(entry: dev.pairly.android.continuity.protocol.TimelineEntry, name: (String) -> String) {
    val started = remember(entry.startedAt) {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(dev.pairly.android.continuity.protocol.Wire.parseTime(entry.startedAt)))
    }
    val outcome = when {
        entry.unconfirmed -> "No confirmation received"
        entry.status == dev.pairly.android.continuity.protocol.HandoffStatus.Opened -> "Opened on destination"
        entry.status == dev.pairly.android.continuity.protocol.HandoffStatus.Fallback -> "Fallback used"
        entry.status == dev.pairly.android.continuity.protocol.HandoffStatus.Failed -> "Couldn't continue"
        else -> "In progress"
    }
    Card(shape = RoundedCornerShape(Tokens.CardRadius), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Tokens.Space4), verticalArrangement = Arrangement.spacedBy(Tokens.Space2)) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium)
            Text("$started · ${name(entry.sourceDeviceId)} → ${name(entry.targetDeviceId)}", style = MaterialTheme.typography.bodySmall)
            Text(outcome)
            entry.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (HandoffEngine.canReopen(entry)) OutlinedButton(onClick = { HandoffEngine.reopen(entry) }) { Text("Open here") }
        }
    }
}
