package dev.pairly.android.continuity.documents

import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.PeerInfo
import dev.pairly.android.continuity.ui.ContinuityTheme
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.theme.Space
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Every document that came to this phone, and what was opened lately on the PC. */
class DocumentsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(LocaleText.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ContinuityTheme { Surface(color = MaterialTheme.colorScheme.background) { DocumentsScreen(onExit = ::finish) } } }
    }
}

@Composable
private fun DocumentsScreen(onExit: () -> Unit) {
    val context = LocalContext.current
    val status by Link.status.collectAsStateWithLifecycle()
    val here by Documents.shelf(context).documents.collectAsStateWithLifecycle()
    val recent by Documents.recent.collectAsStateWithLifecycle()
    val mayAsk = status.isReady && Documents.supported(context) && ContinuitySession.grants and (Access.REMOTE or Access.DESKTOP) != 0
    // Each time the screen comes to the front: something else may be open on the PC by now.
    LifecycleResumeEffect(mayAsk) { if (mayAsk) Documents.askRecent(); onPauseOrDispose { } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        DetailTopBar(stringResource(R.string.documents_title), onExit)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.l)) {
            if (here.isNotEmpty()) item { SectionLabel(stringResource(R.string.documents_here)) }
            items(here, key = { it.id }) { DocumentRow(it) }
            if (mayAsk) {
                item { SectionLabel(stringResource(R.string.documents_recent)) }
                val shown = recent
                if (shown != null && shown.isEmpty()) item { Hint(stringResource(R.string.documents_recent_empty)) }
                items(shown.orEmpty(), key = { it.key }) { item ->
                    ListRow(item.name, subtitle = listOfNotNull(item.folder, day(item.opened)).joinToString(" · "), icon = icon(item.name), titleLines = 1,
                        onClick = { Documents.openRecent(item) })
                }
            } else if (here.isEmpty()) item { Hint(stringResource(if (status.isReady) R.string.documents_empty else R.string.ho_not_connected)) }
        }
    }
}

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.m))

private fun day(time: String?) = runCatching {
    OffsetDateTime.parse(time).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
}.getOrNull()

internal fun icon(name: String): ImageVector = when (name.substringAfterLast('.').lowercase()) {
    "pdf" -> Icons.Rounded.PictureAsPdf
    "xls", "xlsx", "ods", "csv" -> Icons.Rounded.TableChart
    "ppt", "pptx", "odp" -> Icons.Rounded.Slideshow
    "png", "jpg", "jpeg", "webp", "heic", "tif", "tiff" -> Icons.Rounded.Image
    else -> Icons.Rounded.Description
}

/** A document on this phone: tap to go on with it, or send it back. */
@Composable
fun DocumentRow(document: LocalDocument) {
    val context = LocalContext.current
    val peers by Link.peers.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var versions by remember { mutableStateOf(false) }
    val undecided = document.state == LocalDocument.State.Conflict || document.state == LocalDocument.State.Gone
    ListRow(document.name, subtitle = Documents.status(context, document), icon = icon(document.name), titleLines = 1,
        onClick = { if (undecided) choosing = true else Documents.reopen(context, document) }) {
        TextButton(onClick = { if (undecided) choosing = true else Documents.sendOn(context, document) }) {
            Text(stringResource(if (undecided) R.string.documents_choose else R.string.documents_send_back))
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.documents_more, document.name)) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                @Composable fun entry(text: String, run: () -> Unit) = DropdownMenuItem(text = { Text(text) }, onClick = { menu = false; run() })
                others(peers).forEach { peer -> entry(stringResource(R.string.documents_open_on, peer.name)) { Documents.sendOn(context, document, peer.deviceId) } }
                entry(stringResource(R.string.documents_other_app)) { Documents.reopen(context, document, pickApp = true) }
                if (document.editable) entry(stringResource(R.string.documents_versions)) { versions = true }
                if (document.state == LocalDocument.State.Synced) entry(stringResource(R.string.documents_remove)) {
                    DocumentNotice.cancel(context, document)
                    Documents.shelf(context).forget(document.id)
                }
            }
        }
    }
    if (choosing) ChooseVersion(document) { choosing = false }
    if (versions) Versions(document) { versions = false }
}

/** Devices other than the PC that take documents. */
fun others(peers: List<PeerInfo>) = peers.filter { it.kind != "pc" && it.online && it.documents }

@Composable
internal fun ChooseVersion(document: LocalDocument, onClose: () -> Unit) {
    val context = LocalContext.current
    val gone = document.state == LocalDocument.State.Gone
    fun pick(how: Resolution) { onClose(); Documents.resolve(context, document, how) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(document.name) },
        text = {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { Column {
                Text(stringResource(if (gone) R.string.documents_gone_detail else R.string.documents_conflict_detail))
                if (!gone) ListRow(stringResource(R.string.documents_keep_both), onClick = { pick(Resolution.Both) })
                ListRow(stringResource(if (gone) R.string.documents_save_again else R.string.documents_keep_mine), onClick = { pick(Resolution.Mine) })
                if (!gone) ListRow(stringResource(R.string.documents_keep_pc), onClick = { pick(Resolution.Pc) })
            } }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
internal fun Versions(document: LocalDocument, onClose: () -> Unit) {
    val context = LocalContext.current
    var found by remember { mutableStateOf<List<DocumentVersion>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { found = Documents.versions(document); failed = found == null }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.documents_versions)) },
        text = {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { Column {
                when {
                    failed -> Text(stringResource(R.string.share_not_connected))
                    found?.isEmpty() == true -> Text(stringResource(R.string.documents_versions_none))
                    else -> Text(stringResource(R.string.documents_versions_detail))
                }
                LazyColumn {
                    items(found.orEmpty(), key = { it.key }) { version ->
                        ListRow(day(version.at).orEmpty(), subtitle = android.text.format.Formatter.formatShortFileSize(context, version.size),
                            onClick = { onClose(); Documents.restore(context, document, version) })
                    }
                }
            } }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } }
    )
}
