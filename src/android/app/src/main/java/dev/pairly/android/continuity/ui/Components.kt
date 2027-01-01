package dev.pairly.android.continuity.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.MediaActions
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.theme.Pairly
import kotlinx.coroutines.delay

/**
 * Ticks once a second while the screen is visible, so progress bars of playing media move. Stopped
 * (another app in front, the screen off) it rests: every tick recomposes the screen.
 */
@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }
    return now
}

@Composable
fun ActivityArt(activity: Activity, size: Dp) {
    val bitmap = remember(activity.artworkJpegBase64) { decode(activity.artworkJpegBase64) }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(Tokens.ArtRadius))
            .background(if (bitmap == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Icon(glyph(activity), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(size / 2.2f))
        }
    }
}

private fun glyph(activity: Activity): ImageVector = when {
    activity.kind == ActivityKind.WebPage -> Icons.Rounded.Language
    activity.kind == ActivityKind.WindowStream -> Icons.Rounded.DesktopWindows
    activity.content?.provider in setOf("spotify", "youtubemusic") -> Icons.Rounded.MusicNote
    else -> Icons.Rounded.Movie
}

private fun decode(base64: String?): ImageBitmap? = base64?.let {
    runCatching {
        val bytes = Base64.decode(it, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

private fun formatTime(ms: Long): String {
    val total = ms / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

/** Sends a remote command (a [dev.pairly.android.continuity.protocol.MediaActions] action) for a card's activity. */
fun interface RemoteControl {
    fun send(action: String, positionMs: Long?, volume: Double?)
}

/** A second, quieter action on a card. */
data class CardAction(val label: String, val onClick: () -> Unit)

/**
 * An activity as a card: where it runs, its title, how far it is, and one clear action. With
 * [remote], media on another device can be paused and skipped from here without moving it.
 * [where] is the line above the title, e.g. "Playing on your PC".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityCard(
    activity: Activity,
    where: String?,
    actionLabel: String,
    actionIcon: ImageVector,
    onAction: () -> Unit,
    enabled: Boolean = true,
    remote: RemoteControl? = null,
    showVolume: Boolean = false,
    secondaryAction: CardAction? = null,
    choiceLabel: String? = null,
    tapHeader: Boolean = false,
    onChangeChoice: (() -> Unit)? = null
) {
    val now = rememberNow()
    val playback = activity.playback
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    PairlyCard(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (tapHeader) Modifier.clickable(enabled = enabled, onClickLabel = actionLabel, onClick = onAction) else Modifier
        ) {
            Column(Modifier.weight(1f)) {
                where?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = secondary) }
                Text(activity.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val detail = listOfNotNull(activity.app.name.takeIf { it.isNotBlank() }, activity.subtitle?.takeIf { it.isNotBlank() && it != activity.app.name }?.let { HandoffTexts.show(LocalContext.current, it) })
                    .joinToString(" · ")
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (activity.artworkJpegBase64 != null) {
                Spacer(Modifier.width(Tokens.Space3))
                ActivityArt(activity, 56.dp)
            }
        }
        if (playback != null && playback.durationMs > 0) {
            val position = playback.positionAt(now)
            Spacer(Modifier.height(Tokens.Space3))
            if (remote != null && enabled) SeekBar(activity, playback, position, remote)
            else ThinProgress((position.toFloat() / playback.durationMs).coerceIn(0f, 1f))
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(position), style = MaterialTheme.typography.labelMedium, color = secondary)
                Text(formatTime(playback.durationMs), style = MaterialTheme.typography.labelMedium, color = secondary)
            }
        }
        if (showVolume && remote != null && enabled) activity.volume?.let { VolumeRow(activity.id, it, remote) }
        Spacer(Modifier.height(Tokens.Space2))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (playback != null && remote != null) Row {
                IconButton(enabled = enabled, onClick = { remote.send(MediaActions.SKIP, -10_000, null) }) {
                    Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.media_back_10))
                }
                IconButton(enabled = enabled, onClick = { remote.send(MediaActions.TOGGLE, null, null) }) {
                    Icon(if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(if (playback.playing) R.string.media_pause else R.string.media_play), modifier = Modifier.size(28.dp))
                }
                IconButton(enabled = enabled, onClick = { remote.send(MediaActions.SKIP, 10_000, null) }) {
                    Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.media_forward_10))
                }
            } else Spacer(Modifier.width(1.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                secondaryAction?.let { extra ->
                    TextButton(onClick = extra.onClick, enabled = enabled) { Text(extra.label) }
                    Spacer(Modifier.width(Tokens.Space1))
                }
                Button(
                    onClick = onAction, enabled = enabled,
                    colors = ButtonDefaults.buttonColors(containerColor = Pairly.style.buttonColor, contentColor = Pairly.style.onButton)
                ) {
                    Icon(actionIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Tokens.Space2))
                    Text(actionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (onChangeChoice != null) {
            val label = if (choiceLabel != null) stringResource(R.string.opens_in, choiceLabel) else stringResource(R.string.opens_best_way)
            Text(
                label + " · " + stringResource(if (choiceLabel != null) R.string.action_change else R.string.action_choose_app),
                style = MaterialTheme.typography.bodySmall, color = secondary,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onChangeChoice)
                    .heightIn(min = 40.dp).wrapContentHeight(Alignment.CenterVertically)
            )
        }
    }
}

@Composable
private fun ThinProgress(progress: Float) = LinearProgressIndicator(
    progress = { progress },
    strokeCap = StrokeCap.Round, drawStopIndicator = {}, gapSize = 0.dp,
    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    modifier = Modifier.fillMaxWidth().height(4.dp)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(activity: Activity, playback: dev.pairly.android.continuity.protocol.Playback, position: Long, remote: RemoteControl) {
    var seeking by remember(activity.id) { mutableStateOf<Float?>(null) }
    val label = stringResource(R.string.media_position)
    ThinSlider(
        value = seeking ?: (position.toFloat() / playback.durationMs).coerceIn(0f, 1f),
        onValueChange = { seeking = it },
        onValueChangeFinished = {
            seeking?.let { remote.send(MediaActions.SEEK, (it * playback.durationMs).toLong(), null) }
            seeking = null
        },
        label = label
    )
}

/** Material's slider with a thin line and a small round thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(value: Float, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val active = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val rest = MaterialTheme.colorScheme.surfaceContainerHighest
    Slider(
        value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished, enabled = enabled,
        thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(active)) },
        track = { state ->
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(rest)) {
                Box(Modifier.fillMaxWidth(state.value.coerceIn(0f, 1f)).height(4.dp).background(active))
            }
        },
        modifier = modifier.fillMaxWidth().height(32.dp).semantics { contentDescription = label }
    )
}

@Composable
private fun VolumeRow(id: String, volume: Double, remote: RemoteControl) {
    var dragging by remember(id) { mutableStateOf<Float?>(null) }
    val lastSent = remember { longArrayOf(0) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if ((dragging ?: volume.toFloat()) == 0f) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Tokens.Space2))
        ThinSlider(
            value = dragging ?: volume.toFloat(),
            onValueChange = {
                dragging = it
                // Follow the finger, but not with a message per pixel.
                if (System.currentTimeMillis() - lastSent[0] > 80) {
                    lastSent[0] = System.currentTimeMillis()
                    remote.send(MediaActions.VOLUME, null, it.toDouble())
                }
            },
            onValueChangeFinished = {
                dragging?.let { remote.send(MediaActions.VOLUME, null, it.toDouble()) }
                dragging = null
            },
            label = stringResource(R.string.media_volume), modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun EmptyCard(text: String) = PairlyCard(Modifier.fillMaxWidth()) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
