package dev.pairly.android.continuity.remote

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Window
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.LinkPhase
import dev.pairly.android.continuity.link.PcHelper
import dev.pairly.android.continuity.link.UpSnap
import dev.pairly.android.continuity.mirror.PlaybackRoute
import dev.pairly.android.continuity.mirror.SoundService
import dev.pairly.android.continuity.protocol.PcControlActions
import dev.pairly.android.continuity.protocol.PcStatePayload
import dev.pairly.android.continuity.stream.ControlMessageCodec
import dev.pairly.android.continuity.ui.ThinSlider
import dev.pairly.android.continuity.ui.UnlockButton
import dev.pairly.android.continuity.ui.UnlockSetupRow
import dev.pairly.android.continuity.ui.UnlockWhenReady
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.components.SwitchRow
import dev.pairly.android.ui.components.imeVisible
import dev.pairly.android.ui.theme.Space
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** What the Remote tab shows, apart from the PC's own state. */
data class RemoteState(
    val connected: Boolean,
    val grants: Int,
    val title: String? = null,
    val app: String? = null,
    val playing: Boolean = false,
    val pc: PcStatePayload? = null,
    val pcName: String = "",
    val paired: Boolean = true,
    val power: PcPower.State = PcPower.State.Idle,
    val lastSeen: PcPower.LastSeen? = null,
    val canTurnOn: Boolean = false,
    val upSnap: Boolean = false,
    /** Whether this phone may unlock the PC, and what the helper there says about Windows while Pairly isn't connected. */
    val canUnlock: Boolean = false,
    val session: PcHelper.Session? = null,
    val screens: PcScreens.Page = PcScreens.Page(),
    /** The clock on the lock screen; the phone's own when null. */
    val now: Long? = null
) {
    fun may(access: Int) = grants and access != 0
    val locked: Boolean get() = (screens.locked ?: pc?.locked) == true
}

private enum class Mode { Overview, Pad, Typing }

/** The PC as it is: off, starting, locked or its live screen, with what can be done with it right now below. */
@Composable
fun RemoteScreen(pcName: String, paired: Boolean, onCheck: () -> Unit, onUpSnap: () -> Unit) {
    val context = LocalContext.current
    val status by Link.status.collectAsStateWithLifecycle()
    val peers by Link.peers.collectAsStateWithLifecycle()
    val pc by PcControl.state.collectAsStateWithLifecycle()
    val power by PcPower.state.collectAsStateWithLifecycle()
    val screens by PcScreens.page.collectAsStateWithLifecycle()
    val media = peers.firstOrNull { it.kind == "pc" }?.activities.orEmpty().filter { it.playback != null }.let { all -> all.firstOrNull { it.playback?.playing == true } ?: all.firstOrNull() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(status.isReady, ContinuitySession.grants) {
        val grants = ContinuitySession.grants
        if (!status.isReady || grants and (Access.REMOTE or Access.AUDIO) == 0) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            PcControl.send(PcControlActions.STATE)
            while (true) {
                // Only a PC that says whether it is locked knows how to answer for its screens.
                val pictures = grants and Access.REMOTE != 0 && grants and Access.DESKTOP != 0 && PcControl.state.value?.locked != null
                if (pictures) PcScreens.ask()
                delay(if (PcControl.state.value == null) 1_000 else if (pictures && !Link.isRemote) 2_000 else 4_000)
                if (!pictures) PcControl.send(PcControlActions.STATE)
            }
        }
    }
    val view = LocalView.current
    val activity = LocalActivity.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            if (activity?.isChangingConfigurations != true) WindowsSession.disconnect()
        }
    }
    val connected = status.isReady || status.phase == LinkPhase.NotAllowed
    val canTurnOn = remember(power, connected) { PcPower.canTurnOn(context) }
    val upSnap = remember(power, connected) { UpSnap.isSetUp(context) }
    val lastSeen = remember(power, connected) { PcPower.lastSeen(context) }
    val setups by PcHelper.changes.collectAsStateWithLifecycle()
    val canUnlock = remember(setups) { PcHelper.isSetUp(context) }
    // On but nobody signed in, or Pairly there not connected: the helper knows.
    val busy = power is PcPower.State.TurningOn || power is PcPower.State.TurningOff
    val session by produceState<PcHelper.Session?>(null, connected, busy, canUnlock) {
        value = null
        if (connected || busy || !canUnlock) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = try { PcHelper.look(context).session } catch (e: PcHelper.Failure) {
                    if (e.problem == PcHelper.Problem.Removed) { value = null; awaitCancellation() }
                    null
                }
                delay(4_000)
            }
        }
    }
    UnlockWhenReady()
    RemoteContent(
        RemoteState(connected, ContinuitySession.grants, media?.title, media?.app?.name, media?.playback?.playing == true, pc,
            pcName, paired, power, lastSeen, canTurnOn, upSnap, canUnlock, session, screens),
        onCheck, onUpSnap
    )
}

@Composable
fun RemoteContent(state: RemoteState, onCheck: () -> Unit, onUpSnap: () -> Unit = {}) {
    var mode by rememberSaveable { mutableStateOf(Mode.Overview) }
    val mayControl = state.connected && state.may(Access.REMOTE) && !state.locked && state.power !is PcPower.State.TurningOff
    val keyboardUp = imeVisible()
    var wasUp by remember { mutableStateOf(false) }
    // Putting the keyboard away ends typing; so does losing the PC.
    LaunchedEffect(keyboardUp) { if (keyboardUp) wasUp = true else if (wasUp) { wasUp = false; if (mode == Mode.Typing) mode = Mode.Pad } }
    LaunchedEffect(mayControl) { if (!mayControl) mode = Mode.Overview }
    BackHandler(mode != Mode.Overview) { mode = Mode.Overview }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val low = maxHeight < 560.dp
        when {
            // The keyboard takes half the screen: the field sits right above it, the touchpad gets the rest.
            mode == Mode.Typing -> Column(Modifier.fillMaxSize().padding(horizontal = Space.l).padding(top = Space.l, bottom = Space.s)) {
                Touchpad(Modifier.weight(1f))
                Spacer(Modifier.height(Space.s))
                Keyboard { mode = Mode.Pad }
            }
            mode == Mode.Pad -> Column(Modifier.fillMaxSize().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                if (!low && state.screens.shown != null) LivePicture(state, onOpen = null)
                Touchpad(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton(stringResource(R.string.remote_type), Icons.Rounded.Keyboard, { mode = Mode.Typing }, Modifier.weight(1f))
                    OutlinedButton(onClick = { mode = Mode.Overview }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.action_done)) }
                }
            }
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Header(state, onUpSnap)
                (state.power as? PcPower.State.CameBack)?.let { CameBack(it, state) }
                when {
                    !state.connected -> Away(state, onCheck, onUpSnap)
                    !state.may(Access.REMOTE_PANEL) -> Text(stringResource(R.string.remote_not_allowed), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.power is PcPower.State.TurningOff -> PcPicture { Caption(stringResource(if (state.power.restart) R.string.power_restarting else R.string.power_turning_off)) }
                    state.locked -> Locked(state)
                    else -> Ready(state) { mode = it }
                }
            }
        }
    }
}

@Composable
private fun Header(state: RemoteState, onUpSnap: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val control = state.connected && state.may(Access.REMOTE)
    val micOff = state.pc?.micMuted == true
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(state.pcName.ifBlank { stringResource(R.string.remote_title) }, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (state.paired) Box {
            IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more)) }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                if (control) DropdownMenuItem(
                    text = { Text(stringResource(if (micOff) R.string.remote_mic_on else R.string.remote_mic_off)) },
                    onClick = { open = false; PcControl.send(PcControlActions.MIC_MUTE, if (micOff) 0.0 else 1.0) }
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.upsnap_title)) }, onClick = { open = false; onUpSnap() })
                if (WindowsSession.active) DropdownMenuItem(text = { Text(stringResource(R.string.remote_end_session)) }, onClick = { open = false; WindowsSession.disconnect() })
            }
        }
    }
}

// ---- The PC's screen ----

private val ScreenOff = Color(0xFF0B0C0E)
private val ScreenText = Color(0xFFC3C6CE)
private val ScreenLock = Color(0xFF23394E)
private val ScreenShape = RoundedCornerShape(7.dp)

/** A screen with the PC's own proportions; a tall one is kept from pushing everything else away. */
@Composable
private fun PcPicture(ratio: Float = 16f / 9f, color: Color = ScreenOff, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val height = (maxWidth / ratio).coerceAtMost(320.dp)
        Box(Modifier.size(height * ratio, height).clip(ScreenShape).background(color)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), ScreenShape).then(modifier), content = content)
    }
}

@Composable
private fun BoxScope.Caption(text: String, end: String? = null) {
    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ScreenText, modifier = Modifier.weight(1f))
        end?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = ScreenText) }
    }
}

@Composable
private fun LivePicture(state: RemoteState, onOpen: (() -> Unit)?) {
    val screen = state.screens.shown
    val label = stringResource(R.string.remote_open_desktop)
    PcPicture(
        if (screen != null && screen.width > 0 && screen.height > 0) screen.width.toFloat() / screen.height else 16f / 9f,
        modifier = if (onOpen != null && screen != null) Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onOpen) else Modifier
    ) {
        when {
            screen?.picture != null -> Image(screen.picture.asImageBitmap(), contentDescription = stringResource(R.string.remote_picture), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            !state.may(Access.DESKTOP) || !state.may(Access.REMOTE) -> Caption(stringResource(R.string.remote_no_desktop))
            state.pc != null && state.pc.locked == null -> Caption(stringResource(R.string.remote_old_pc))
        }
        if (onOpen != null && screen != null) Box(
            Modifier.align(Alignment.BottomEnd).padding(Space.s).size(36.dp).clip(CircleShape).background(Color(0xB3121316)), contentAlignment = Alignment.Center
        ) { Icon(Icons.Rounded.Fullscreen, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)) }
    }
}

// ---- Not connected ----

@Composable
private fun Away(state: RemoteState, onCheck: () -> Unit, onUpSnap: () -> Unit) {
    val context = LocalContext.current
    if (!state.paired) {
        Text(stringResource(R.string.remote_offline), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val starting = state.power as? PcPower.State.TurningOn
    if (starting != null) return Starting(starting, state.now)
    if (state.power is PcPower.State.TurningOff) return PcPicture { Caption(stringResource(if (state.power.restart) R.string.power_restarting else R.string.power_turning_off)) }
    if (state.session == PcHelper.Session.SignIn || state.session == PcHelper.Session.Locked) {
        LockScreen(state.now)
        UnlockButton()
        Note(stringResource(if (state.session == PcHelper.Session.Locked) R.string.remote_locked else R.string.power_is_on_short))
        (state.power as? PcPower.State.Failed)?.let { Note(stringResource(it.reason)) }
        return Power(state)
    }
    val back = state.power is PcPower.State.CameBack || state.session != null
    PcPicture {
        val seen = state.lastSeen
        Caption(
            if (state.session != null) stringResource(R.string.power_on_connecting)
            else if (back) stringResource(R.string.power_is_on_short)
            else if (seen == null) stringResource(R.string.power_not_connected)
            else stringResource(if (seen.turnedOff) R.string.power_off_since else R.string.power_last_seen, moment(seen.at, state.now))
        )
    }
    if (state.canTurnOn && !back) PillButton(stringResource(R.string.power_turn_on), Icons.Rounded.PowerSettingsNew, { PcPower.turnOn(context) }, Modifier.fillMaxWidth())
    (state.power as? PcPower.State.Failed)?.let { Note(stringResource(it.reason)) }
    Column {
        ListRow(stringResource(if (state.upSnap) R.string.power_through_upsnap else R.string.power_from_anywhere),
            subtitle = stringResource(if (state.upSnap) R.string.power_through_upsnap_detail else R.string.power_from_anywhere_detail),
            icon = Icons.Rounded.PowerSettingsNew, onClick = onUpSnap) { Chevron() }
        if (!state.canUnlock) UnlockSetupRow()
        ListRow(stringResource(R.string.check_title), subtitle = stringResource(R.string.power_check_detail), icon = Icons.Rounded.NetworkCheck, onClick = onCheck) { Chevron() }
    }
}

@Composable
private fun Starting(state: PcPower.State.TurningOn, now: Long?) {
    if (state.needsUnlock) {
        LockScreen(now)
        UnlockButton()
        OutlinedButton(onClick = PcPower::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.power_stop_waiting)) }
        return Note(stringResource(R.string.power_is_on_short))
    }
    val signedIn = state.session == PcHelper.Session.Unlocked
    val seconds by produceState(((SystemClock.elapsedRealtime() - state.since) / 1_000).toInt(), state.since) {
        while (true) { value = ((SystemClock.elapsedRealtime() - state.since) / 1_000).toInt(); delay(500) }
    }
    val usual = state.usual?.takeIf { it >= seconds }
    PcPicture {
        Caption(
            stringResource(if (signedIn) R.string.power_signing_in else if (state.isOn) R.string.power_is_on_short else if (state.restart) R.string.power_restarting else R.string.power_starting),
            if (state.isOn) null else if (usual != null) stringResource(R.string.power_seconds_of, seconds, usual) else stringResource(R.string.power_seconds, seconds)
        )
        if (!state.isOn || signedIn) Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).let { line ->
            val color = Color(0xFFB5C4EE)
            if (usual != null && !signedIn) LinearProgressIndicator({ seconds / usual.toFloat() }, line, color = color, trackColor = Color.Transparent, gapSize = 0.dp, drawStopIndicator = {})
            else LinearProgressIndicator(line, color = color, trackColor = Color.Transparent)
        }
    }
    OutlinedButton(onClick = PcPower::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.power_stop_waiting)) }
    if (signedIn) return
    if (state.isOn) Note(stringResource(R.string.power_is_on)) else state.note?.let { Note(stringResource(it)) }
}

@Composable
private fun CameBack(back: PcPower.State.CameBack, state: RemoteState) {
    PairlyCard(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.power_back_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.power_back_detail, moment(back.offAt, state.now)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = PcPower::dismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.action_done)) }
    }
}

// ---- Locked and ready ----

@Composable
private fun Locked(state: RemoteState) {
    LockScreen(state.now)
    if (state.canUnlock) UnlockButton()
    Note(stringResource(R.string.remote_locked))
    if (!state.canUnlock) UnlockSetupRow()
    Power(state)
}

@Composable
private fun LockScreen(at: Long?) {
    val now by produceState(at ?: System.currentTimeMillis(), at) { while (at == null) { value = System.currentTimeMillis(); delay(5_000) } }
    val locale = LocalConfiguration.current.locales[0]
    PcPicture(color = ScreenLock) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(clock(LocalContext.current, now), fontSize = 46.sp, lineHeight = 50.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale)),
                style = MaterialTheme.typography.bodyMedium, color = Color.White)
        }
    }
}

@Composable
private fun Ready(state: RemoteState, go: (Mode) -> Unit) {
    val activity = LocalActivity.current
    val views by RemoteViews.page.collectAsStateWithLifecycle()
    var opened by remember { mutableStateOf(false) }
    LivePicture(state) { activity?.let { opened = true; RemoteViews.open(it, state.screens.shown?.key ?: RemoteViews.DESKTOP) } }
    if (opened) views.error?.let { Note(it) }
    if (state.screens.screens.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        state.screens.screens.forEachIndexed { index, screen -> Thumbnail(screen, index, screen.key == state.screens.shown?.key) }
    }
    if (state.may(Access.REMOTE)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton(stringResource(R.string.remote_pad), Icons.Rounded.TouchApp, { go(Mode.Pad) }, Modifier.weight(1f))
            PillButton(stringResource(R.string.remote_type), Icons.Rounded.Keyboard, { go(Mode.Typing) }, Modifier.weight(1f))
        }
        if (state.may(Access.STREAM or Access.DESKTOP)) ListRow(stringResource(R.string.remote_windows),
            subtitle = state.screens.windows.takeIf { it.isNotEmpty() }?.joinToString(", "),
            icon = Icons.Rounded.Window, onClick = { activity?.let(RemoteViews::choose) }) { Chevron() }
        MediaCard(state)
    }
    Power(state)
    if (state.may(Access.AUDIO)) SoundCard(state)
    if (state.may(Access.REMOTE)) Shortcuts()
}

@Composable
private fun Thumbnail(screen: PcScreens.Screen, index: Int, selected: Boolean) {
    val ratio = if (screen.width > 0 && screen.height > 0) screen.width.toFloat() / screen.height else 16f / 9f
    Column(Modifier.selectable(selected, role = Role.RadioButton) { PcScreens.select(screen.key) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(Modifier.size(54.dp * ratio, 54.dp).clip(RoundedCornerShape(5.dp)).background(ScreenOff)
            .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(5.dp))) {
            screen.picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        }
        Text(stringResource(R.string.remote_monitor, index + 1), style = MaterialTheme.typography.labelMedium, color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Lock, sleep, restart, turn off. Restarting and turning off close what is open there, so they ask first. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Power(state: RemoteState) {
    // Without Pairly the helper does it; it can't lock or sleep.
    val helper = !state.connected
    if (!helper && !state.may(Access.POWER)) return
    val context = LocalContext.current
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (!helper && !state.locked) TextButton(onClick = { PcControl.send(PcControlActions.LOCK) }) { Text(stringResource(R.string.remote_lock)) }
        if (!helper) TextButton(onClick = { PcControl.send(PcControlActions.SLEEP) }) { Text(stringResource(R.string.remote_sleep)) }
        // A PC that doesn't say whether it is locked doesn't know how to restart either.
        if (helper || state.pc?.locked != null) TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.remote_restart)) }
        TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.remote_turn_off)) }
    }
    confirm?.let { restart ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (restart) R.string.remote_restart_title else R.string.remote_off_title)) },
            text = { Text(stringResource(R.string.remote_off_body)) },
            confirmButton = {
                TextButton(onClick = { confirm = null; PcPower.turnOff(context, restart) }) {
                    Text(stringResource(if (restart) R.string.remote_restart else R.string.remote_turn_off), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.xs))

@Composable
private fun Chevron() = Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

private fun clock(context: Context, at: Long): String = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(at))

/** "23:41", "yesterday, 23:41" or "28 December, 23:41". */
@Composable
private fun moment(at: Long, now: Long?): String {
    val time = clock(LocalContext.current, at)
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now ?: System.currentTimeMillis()).atZone(zone).toLocalDate()
    val locale = LocalConfiguration.current.locales[0]
    return when (day) {
        today -> time
        today.minusDays(1) -> stringResource(R.string.moment_yesterday, time)
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMM"), locale)) + ", " + time
    }
}

@Composable
private fun MediaCard(state: RemoteState) {
    var volume by remember { mutableFloatStateOf(state.pc?.volume?.toFloat() ?: 0.5f) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state.pc) { if (!dragging) state.pc?.volume?.let { volume = it.toFloat() } }
    val muted = state.pc?.muted == true
    PairlyCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(state.title ?: stringResource(R.string.remote_media), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                state.app?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            IconButton(onClick = { PcControl.send(PcControlActions.PREVIOUS) }) { Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.media_previous)) }
            IconButton(onClick = { PcControl.send(PcControlActions.PLAY_PAUSE) }) {
                Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = stringResource(if (state.playing) R.string.media_pause else R.string.media_play), modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = { PcControl.send(PcControlActions.NEXT) }) { Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.media_next)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { PcControl.send(PcControlActions.MUTE, if (muted) 0.0 else 1.0) }) {
                Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = stringResource(if (muted) R.string.remote_unmute else R.string.remote_mute))
            }
            ThinSlider(
                volume, onValueChange = { dragging = true; volume = it; PcControl.sendVolume(it.toDouble()) },
                onValueChangeFinished = { dragging = false; PcControl.send(PcControlActions.VOLUME, volume.toDouble()) },
                label = stringResource(R.string.remote_volume), modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(Space.m))
            Text("${(volume * 100).roundToInt()} %", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** For headphones: the PC goes quiet and its sound plays here. And the other way round. */
@Composable
private fun SoundCard(state: RemoteState) {
    val context = LocalContext.current
    var both by remember { mutableStateOf(PlaybackRoute.both(context)) }
    val here = state.pc?.soundHere == true
    val sending by SoundService.active.collectAsStateWithLifecycle()
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) SoundService.start(context) }
    PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) {
        SwitchRow(stringResource(R.string.remote_sound_here), null, here, { PcSound.set(it, both) }, Icons.Rounded.Headphones)
        SwitchRow(stringResource(R.string.remote_sound_there), null, sending, { on ->
            if (!on) SoundService.stop(context)
            else if (ContinuitySession.grants and Access.AUDIO != 0) microphone.launch(android.Manifest.permission.RECORD_AUDIO)
        }, Icons.Rounded.Speaker)
        SwitchRow(stringResource(R.string.remote_sound_both), stringResource(R.string.remote_sound_both_detail), both, { both = it; PlaybackRoute.setBoth(context, it) }, Icons.Rounded.SpeakerGroup, enabled = !here)
    }
}

/**
 * One finger moves the pointer (faster the faster it moves) and taps to click; two fingers scroll
 * and tap to right-click.
 */
@Composable
private fun Touchpad(modifier: Modifier) {
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).pointerInput(Unit) {
            awaitEachGesture {
                val first = awaitFirstDown()
                first.consume()
                val startedAt = first.uptimeMillis
                var fingers = 1
                var travel = 0f
                var carry = Offset.Zero
                var scroll = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    fingers = maxOf(fingers, pressed.size)
                    if (pressed.size == 1) {
                        val change = pressed[0]
                        val delta = change.position - change.previousPosition
                        travel += delta.getDistance()
                        // Acceleration: slow moves are precise, quick ones cross the screen.
                        val speed = 1.4f + minOf(delta.getDistance() / 12f, 2.6f)
                        carry += delta * speed
                        val dx = carry.x.toInt()
                        val dy = carry.y.toInt()
                        if (dx != 0 || dy != 0) {
                            PcControl.input(ControlMessageCodec.mouseMove(dx, dy))
                            carry -= Offset(dx.toFloat(), dy.toFloat())
                        }
                    } else if (pressed.size >= 2) {
                        val dy = pressed.map { (it.position - it.previousPosition).y }.average().toFloat()
                        travel += abs(dy)
                        scroll += dy
                        val notches = (scroll / SCROLL_STEP).toInt()
                        if (notches != 0) {
                            PcControl.input(ControlMessageCodec.scroll(0, 0, 0, 0, 0, notches))
                            scroll -= notches * SCROLL_STEP
                        }
                    }
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                }
                val lasted = (currentEvent.changes.firstOrNull()?.uptimeMillis ?: startedAt) - startedAt
                if (travel < TAP_SLOP && lasted < TAP_MS) {
                    val button = if (fingers >= 2) ControlMessageCodec.BUTTON_RIGHT else ControlMessageCodec.BUTTON_LEFT
                    PcControl.input(ControlMessageCodec.mouseButton(button, ControlMessageCodec.KEY_DOWN))
                    PcControl.input(ControlMessageCodec.mouseButton(button, ControlMessageCodec.KEY_UP))
                }
            }
        },
        contentAlignment = Alignment.BottomStart
    ) {
        Text(stringResource(R.string.remote_touchpad), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(Space.l))
    }
}

/** What is typed here goes to the PC as it is typed; ⌫ deletes there, Enter presses Enter. */
@Composable
private fun Keyboard(onDone: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            when {
                next.startsWith(text) && next.length > text.length -> PcControl.input(ControlMessageCodec.text(next.substring(text.length)))
                text.startsWith(next) -> repeat(text.length - next.length) { PcControl.key(KeyEvent.KEYCODE_DEL) }
                else -> {
                    repeat(text.length) { PcControl.key(KeyEvent.KEYCODE_DEL) }
                    PcControl.input(ControlMessageCodec.text(next))
                }
            }
            // Short, so the phone's keyboard never has much to correct.
            text = next.takeLast(40)
        },
        placeholder = { Text(stringResource(R.string.remote_type_hint)) },
        trailingIcon = { IconButton(onClick = onDone) { Icon(Icons.Rounded.KeyboardHide, contentDescription = stringResource(R.string.remote_type_done)) } },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSend = {
            PcControl.key(KeyEvent.KEYCODE_ENTER)
            text = ""
        }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus)
    )
}

private const val SCROLL_STEP = 40f
private const val TAP_SLOP = 18f
private const val TAP_MS = 250L
