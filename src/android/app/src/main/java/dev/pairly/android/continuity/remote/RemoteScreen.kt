package dev.pairly.android.continuity.remote

import android.app.Activity
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material.icons.rounded.Window
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.LinkPhase
import dev.pairly.android.continuity.mirror.PlaybackRoute
import dev.pairly.android.continuity.mirror.SoundService
import dev.pairly.android.continuity.protocol.PcControlActions
import dev.pairly.android.continuity.protocol.PcStatePayload
import dev.pairly.android.continuity.stream.ControlMessageCodec
import dev.pairly.android.continuity.ui.ThinSlider
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.components.SwitchRow
import dev.pairly.android.ui.components.imeVisible
import dev.pairly.android.ui.theme.Space
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the Remote tab shows, apart from the PC's own state. */
data class RemoteState(
    val connected: Boolean,
    val grants: Int,
    val title: String? = null,
    val app: String? = null,
    val playing: Boolean = false,
    val pc: PcStatePayload? = null
) {
    fun may(access: Int) = grants and access != 0
}

/**
 * This phone as the PC's remote: a touchpad and keyboard for the whole desktop, its windows, volume
 * and media, sound between the devices, and lock and shut down.
 */
@Composable
fun RemoteScreen(onCheck: () -> Unit) {
    val status by Link.status.collectAsStateWithLifecycle()
    val peers by Link.peers.collectAsStateWithLifecycle()
    val pc by PcControl.state.collectAsStateWithLifecycle()
    val media = peers.firstOrNull { it.kind == "pc" }?.activities.orEmpty().filter { it.playback != null }.let { all -> all.firstOrNull { it.playback?.playing == true } ?: all.firstOrNull() }
    LaunchedEffect(status.isReady) { if (status.isReady && ContinuitySession.grants and Access.REMOTE != 0) PcControl.send(PcControlActions.STATE) }
    val view = LocalView.current
    val activity = LocalContext.current as? Activity
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            if (activity?.isChangingConfigurations != true) WindowsSession.disconnect()
        }
    }
    RemoteContent(
        RemoteState(status.isReady || status.phase == LinkPhase.NotAllowed, ContinuitySession.grants, media?.title, media?.app?.name, media?.playback?.playing == true, pc),
        onCheck
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteContent(state: RemoteState, onCheck: () -> Unit) {
    var typing by rememberSaveable { mutableStateOf(false) }
    val mayControl = state.connected && state.may(Access.REMOTE)
    val keyboardUp = imeVisible()
    var wasUp by remember { mutableStateOf(false) }
    // Putting the keyboard away ends typing; so does losing the PC.
    LaunchedEffect(keyboardUp) { if (keyboardUp) wasUp = true else if (wasUp) { wasUp = false; typing = false } }
    LaunchedEffect(mayControl) { if (!mayControl) typing = false }
    BackHandler(typing) { typing = false }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val padHeight = (maxHeight * 0.42f).coerceAtLeast(220.dp)
        val wide = maxWidth >= 560.dp && maxHeight < 560.dp
        when {
            !state.connected || !state.may(Access.REMOTE_PANEL) -> Column(Modifier.fillMaxSize().padding(Space.l)) {
                Header(state)
                Spacer(Modifier.height(Space.l))
                Text(
                    stringResource(if (state.connected) R.string.remote_not_allowed else R.string.remote_offline),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!state.connected) TextButton(onClick = onCheck, modifier = Modifier.offset(x = -Space.m)) { Text(stringResource(R.string.check_title)) }
            }
            // The keyboard takes half the screen: the field sits right above it, the touchpad gets the rest.
            typing -> Column(Modifier.fillMaxSize().padding(horizontal = Space.l).padding(top = Space.l, bottom = Space.s)) {
                Touchpad(Modifier.weight(1f))
                Spacer(Modifier.height(Space.s))
                Keyboard { typing = false }
            }
            wide -> Row(Modifier.fillMaxSize().padding(Space.l), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                Touchpad(Modifier.weight(1.2f).fillMaxHeight())
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Header(state)
                    Controls(state) { typing = true }
                }
            }
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Header(state)
                if (mayControl) Touchpad(Modifier.height(padHeight))
                Controls(state) { typing = true }
            }
        }
    }
}

@Composable
private fun Header(state: RemoteState) {
    var open by remember { mutableStateOf(false) }
    val power = state.connected && state.may(Access.POWER)
    val control = state.connected && state.may(Access.REMOTE)
    val micOff = state.pc?.micMuted == true
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f).semantics { heading() })
        if (power || control || WindowsSession.active) Box {
            IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more)) }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                if (control) DropdownMenuItem(
                    text = { Text(stringResource(if (micOff) R.string.remote_mic_on else R.string.remote_mic_off)) },
                    onClick = { open = false; PcControl.send(PcControlActions.MIC_MUTE, if (micOff) 0.0 else 1.0) }
                )
                if (power) DropdownMenuItem(text = { Text(stringResource(R.string.remote_sleep)) }, onClick = { open = false; PcControl.send(PcControlActions.SLEEP) })
                if (WindowsSession.active) DropdownMenuItem(text = { Text(stringResource(R.string.remote_end_session)) }, onClick = { open = false; WindowsSession.disconnect() })
            }
        }
    }
}

@Composable
private fun Controls(state: RemoteState, onType: () -> Unit) {
    val activity = LocalContext.current as? Activity
    var confirmShutdown by remember { mutableStateOf(false) }
    if (state.may(Access.REMOTE)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton(stringResource(R.string.remote_type), Icons.Rounded.Keyboard, onType, Modifier.weight(1f))
            if (state.may(Access.STREAM or Access.DESKTOP)) PillButton(stringResource(R.string.remote_windows), Icons.Rounded.Window,
                { activity?.let(RemoteViews::choose) }, Modifier.weight(1f))
        }
        Shortcuts()
        MediaCard(state)
    }
    if (state.may(Access.AUDIO)) SoundCard(state)
    if (state.may(Access.POWER)) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        OutlinedButton(onClick = { PcControl.send(PcControlActions.LOCK) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.s))
            Text(stringResource(R.string.remote_lock), maxLines = 1)
        }
        OutlinedButton(onClick = { confirmShutdown = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.s))
            Text(stringResource(R.string.remote_turn_off), maxLines = 1)
        }
    }
    if (confirmShutdown) AlertDialog(
        onDismissRequest = { confirmShutdown = false },
        title = { Text(stringResource(R.string.remote_off_title)) },
        text = { Text(stringResource(R.string.remote_off_body)) },
        confirmButton = {
            TextButton(onClick = { confirmShutdown = false; PcControl.send(PcControlActions.SHUTDOWN) }) {
                Text(stringResource(R.string.remote_turn_off), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirmShutdown = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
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
