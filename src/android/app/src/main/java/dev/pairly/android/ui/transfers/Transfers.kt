package dev.pairly.android.ui.transfers

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.features.clipboard.RecentClips
import dev.pairly.android.features.files.IncomingFile
import dev.pairly.android.features.files.IncomingFiles
import dev.pairly.android.features.share.FileShareSender
import dev.pairly.android.features.share.SharedFile
import dev.pairly.android.features.share.formatSize
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.theme.Space
import java.text.DateFormat
import java.util.Date

/** One file on its way in either direction, or one that is through. */
data class Transfer(
    val id: String,
    val name: String,
    val size: Long,
    val fromPc: Boolean,
    val state: State,
    val progress: Float,
    val at: Long,
    val error: String? = null,
    val uri: Uri? = null,
    val mime: String? = null,
    val canRetry: Boolean = false
) {
    enum class State { Waiting, Running, Done, Failed, Cancelled }

    val active: Boolean get() = state == State.Waiting || state == State.Running

    companion object {
        fun of(file: SharedFile) = Transfer(
            file.id, file.name, file.size, false,
            when (file.status) {
                SharedFile.Status.Waiting -> State.Waiting
                SharedFile.Status.Sending -> State.Running
                SharedFile.Status.Saved -> State.Done
                SharedFile.Status.Failed -> State.Failed
                SharedFile.Status.Cancelled -> State.Cancelled
            },
            file.progress, file.startedAt, file.error, file.source, canRetry = file.canRetry
        )

        fun of(file: IncomingFile) = Transfer(
            file.id, file.name, file.size, true,
            when (file.status) {
                IncomingFile.Status.Waiting -> State.Waiting
                IncomingFile.Status.Receiving -> State.Running
                IncomingFile.Status.Saved -> State.Done
                IncomingFile.Status.Failed -> State.Failed
                IncomingFile.Status.Cancelled -> State.Cancelled
            },
            file.progress, file.startedAt, uri = file.uri, mime = file.mime, canRetry = file.canRetry && !file.running && file.status != IncomingFile.Status.Saved
        )
    }
}

/** Both directions, newest first. */
@Composable
fun rememberTransfers(): List<Transfer> {
    val sent by FileShareSender.state.collectAsStateWithLifecycle()
    val received by IncomingFiles.files.collectAsStateWithLifecycle()
    return remember(sent, received) { (sent.files.map(Transfer::of) + received.map(Transfer::of)).sortedByDescending { it.at } }
}

@Composable
fun TransfersScreen(back: () -> Unit) {
    val transfers = rememberTransfers()
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.transfers_title), back) {
            if (transfers.any { !it.active }) TextButton(onClick = { FileShareSender.clearFinished(); IncomingFiles.clearFinished() }) { Text(stringResource(R.string.action_clear)) }
        }
        ScreenList {
            if (transfers.isEmpty()) item {
                Text(stringResource(R.string.transfers_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else item { PairlyCard(Modifier.fillMaxWidth()) { transfers.forEach { TransferRow(it) } } }
        }
    }
}

/** A transfer with its progress and the one thing to do about it: stop, try again or open. */
@Composable
fun TransferRow(transfer: Transfer) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (transfer.fromPc) Icons.Rounded.Download else Icons.Rounded.Upload,
            contentDescription = stringResource(if (transfer.fromPc) R.string.transfer_from_pc else R.string.transfer_to_pc),
            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(Space.l))
        Column(Modifier.weight(1f)) {
            Text(transfer.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                transferDetail(transfer), style = MaterialTheme.typography.bodySmall,
                color = if (transfer.state == Transfer.State.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (transfer.state == Transfer.State.Running) LinearProgressIndicator(
                progress = { transfer.progress }, strokeCap = StrokeCap.Round, drawStopIndicator = {}, gapSize = 0.dp,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().padding(top = Space.xs).height(4.dp)
            )
        }
        Spacer(Modifier.width(Space.s))
        when {
            transfer.active -> IconButton(onClick = {
                if (transfer.fromPc) IncomingFiles.cancel(transfer.id) else FileShareSender.cancel(context, transfer.id)
            }) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.transfer_stop, transfer.name)) }
            transfer.canRetry -> TextButton(onClick = {
                if (transfer.fromPc) IncomingFiles.retry(transfer.id) else FileShareSender.retry(context, transfer.id)
            }) { Text(stringResource(R.string.action_try_again)) }
            transfer.fromPc && transfer.uri != null -> TextButton(onClick = { openFile(context, transfer.uri, transfer.mime) }) { Text(stringResource(R.string.action_open)) }
        }
    }
}

@Composable
private fun transferDetail(transfer: Transfer): String {
    val size = if (transfer.size >= 0) formatSize(transfer.size) else null
    return when (transfer.state) {
        Transfer.State.Waiting -> stringResource(R.string.transfer_waiting)
        Transfer.State.Running -> listOfNotNull("${(transfer.progress * 100).toInt()} %", size).joinToString(" · ")
        Transfer.State.Done -> listOfNotNull(sentOrReceived(transfer.fromPc, transfer.at), size).joinToString(" · ")
        Transfer.State.Failed -> transfer.error?.takeIf { it.isNotBlank() } ?: stringResource(R.string.share_status_failed)
        Transfer.State.Cancelled -> stringResource(R.string.transfer_stopped)
    }
}

@Composable
private fun sentOrReceived(fromPc: Boolean, at: Long): String =
    stringResource(if (fromPc) R.string.recent_from_pc else R.string.recent_sent, shortTime(at))

private fun shortTime(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

fun openFile(context: Context, uri: Uri, mime: String?) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: context.contentResolver.getType(uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { android.widget.Toast.makeText(context, R.string.open_no_app, android.widget.Toast.LENGTH_SHORT).show() }
}

/** A line of Home's Recent list. */
class RecentItem(val key: String, val icon: ImageVector, val title: String, val detail: String, val at: Long, val open: (() -> Unit)?)

/** What went over last, whatever it was: files both ways and copies from the PC. */
@Composable
fun rememberRecent(transfers: List<Transfer>, limit: Int = 4): List<RecentItem> {
    val context = LocalContext.current
    val clips by RecentClips.clips.collectAsStateWithLifecycle()
    val text = stringResource(R.string.recent_text)
    val image = stringResource(R.string.recent_image)
    val files = transfers.filter { it.state == Transfer.State.Done }.take(limit).map { file ->
        val picture = file.mime?.startsWith("image/") == true || file.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "gif")
        RecentItem(file.id, if (picture) Icons.Rounded.Image else Icons.AutoMirrored.Rounded.InsertDriveFile, file.name, sentOrReceived(file.fromPc, file.at), file.at,
            if (file.fromPc && file.uri != null) ({ openFile(context, file.uri, file.mime) }) else null)
    }
    val copies = clips.map { clip ->
        RecentItem("clip-${clip.at}", if (clip.image) Icons.Rounded.Image else Icons.Rounded.ContentPaste,
            clip.link?.removePrefix("https://")?.removePrefix("http://") ?: if (clip.image) image else text,
            stringResource(R.string.recent_copied, shortTime(clip.at)), clip.at,
            clip.link?.let { link -> { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } } })
    }
    return (files + copies).sortedByDescending { it.at }.take(limit)
}
