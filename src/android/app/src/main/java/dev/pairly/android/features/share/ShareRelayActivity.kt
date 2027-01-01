package dev.pairly.android.features.share

import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.documents.others
import dev.pairly.android.continuity.documents.LocalDocument
import dev.pairly.android.continuity.documents.Documents
import dev.pairly.android.continuity.documents.DocumentShelf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Sync
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.sharing
import dev.pairly.android.continuity.ui.SharedLinks
import dev.pairly.android.features.clipboard.ClipboardImagePreparer
import dev.pairly.android.features.clipboard.ClipboardSyncController
import dev.pairly.android.network.ConnectionSettings
import dev.pairly.android.network.PairlyConnectionService
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.UiPreferences
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PrimaryButton
import dev.pairly.android.ui.theme.Pairly
import dev.pairly.android.ui.theme.PairlyTheme
import dev.pairly.android.ui.theme.Space
import dev.pairly.android.ui.transfers.Transfer
import dev.pairly.android.ui.transfers.TransferRow

/**
 * Pairly in Android's share sheet. Text and a single image go to the PC's clipboard (as before);
 * anything else, or several items, is saved to Downloads\Pairly on the PC with a progress sheet.
 */
class ShareRelayActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleText.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ConnectionSettings(this).trustKey.isBlank()) {
            finishWithToast(R.string.share_pair_first)
            return
        }

        if (savedInstanceState == null && (askAboutDocument() || !relay())) return
        showTransfers()
    }

    /** Hands the share over. False when this sheet has nothing more to show. */
    private fun relay(): Boolean {
        when (val route = ShareRouting.route(intent.action, intent.type, streams(intent), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())) {
            is ShareRouting.Route.Text -> {
                val link = SharedLinks.find(route.text)
                if (link != null && sharing(this)) askAboutLink(link, route.text)
                else finishWithToast(if (ClipboardSyncController.sendPhoneClipboard(this, route.text)) R.string.share_text_queued else R.string.share_not_relayed)
            }
            is ShareRouting.Route.ClipboardImage -> relayImage(route.uri)
            is ShareRouting.Route.Files -> {
                FileShareSender.send(this, route.uris)
                return true
            }
            ShareRouting.Route.Nothing -> finishWithToast(R.string.share_unsupported)
        }
        return false
    }

    /** A single document can update the one it came from, open elsewhere, or just be saved on the PC. */
    private fun askAboutDocument(): Boolean {
        val uri = streams(intent).singleOrNull() ?: return false
        if (!sharing(this) || !Documents.supported(this)) return false
        val name = Documents.nameOf(this, uri)?.takeIf(DocumentShelf::isDocument) ?: return false
        val known = DocumentShelf.matching(name, Documents.shelf(this).documents.value.filter { it.hostId == Link.hostId })
        // A picture goes to the PC's clipboard, as always, unless it belongs to a document.
        if (known.isEmpty() && (!Link.isReady || Documents.mime(name).startsWith("image/"))) return false
        lifecycleScope.launch {
            val certain = withContext(Dispatchers.IO) { runCatching { Documents.shelf(this@ShareRelayActivity).certain(name, Link.hostId) }.getOrNull() }
            if (certain != null) updateDocument(certain, uri) else chooseForDocument(name, known, uri)
        }
        return true
    }

    /** No question needed: it goes to the PC at once, with a way back. */
    private fun updateDocument(document: LocalDocument, uri: Uri) {
        val prefs = UiPreferences.get(this).current
        var after by mutableStateOf<LocalDocument?>(null)
        var failed by mutableStateOf(false)
        setContent {
            PairlyTheme(prefs.themeMode, prefs.accent) {
                UpdatedSheet(document.name, after, failed, onUndo = { Documents.undo(this, document.id); finish() }, onClose = ::finish)
            }
        }
        Documents.update(this, document, uri, done = {}) { if (it == null) failed = true else after = it }
    }

    private fun chooseForDocument(name: String, known: List<LocalDocument>, uri: Uri) {
        val prefs = UiPreferences.get(this).current
        setContent {
            PairlyTheme(prefs.themeMode, prefs.accent) {
                DocumentSheet(name, known.take(3),
                    onUpdate = { Documents.update(this, it, uri, ::finish) },
                    onOpen = { target -> Documents.send(this, name, uri, target, ::finish) },
                    onSave = { FileShareSender.send(this, listOf(uri)); showTransfers() },
                    onClose = ::finish)
            }
        }
    }

    private fun showTransfers() {
        val prefs = UiPreferences.get(this).current
        setContent {
            PairlyTheme(prefs.themeMode, prefs.accent) {
                ShareSheet(onClose = ::finish)
            }
        }
    }

    /** A web link can open on the PC or land on its clipboard: the user says which. */
    private fun askAboutLink(link: String, text: String) {
        val prefs = UiPreferences.get(this).current
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        setContent {
            PairlyTheme(prefs.themeMode, prefs.accent) {
                LinkSheet(
                    subject ?: link,
                    onOpen = {
                        if (sharing(this)) {
                            SharedLinks.openOnPc(this, link, subject)
                            finishWithToast(R.string.share_link_opened)
                        } else finishWithToast(R.string.share_not_connected)
                    },
                    onCopy = {
                        val queued = ClipboardSyncController.sendPhoneClipboard(this, text)
                        finishWithToast(if (queued) R.string.share_text_queued else R.string.share_not_relayed)
                    },
                    onClose = ::finish
                )
            }
        }
    }

    private fun streams(intent: Intent): List<Uri> = buildList {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            list?.let(::addAll)
        } else {
            val single = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            single?.let(::add)
        }
    }

    private fun relayImage(uri: Uri) {
        Thread({
            val prepared = ClipboardImagePreparer.prepare(this, uri)
            runOnUiThread {
                prepared.onSuccess {
                    PairlyConnectionService.sendClipboardImage(this, it.file.absolutePath, it.fileName)
                    finishWithToast(R.string.share_image_queued)
                }.onFailure {
                    Toast.makeText(this, it.message ?: getString(R.string.share_not_relayed), Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }, "ClipboardImagePrepare").start()
    }

    private fun finishWithToast(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}

/** Decides what a share becomes. Kept free of Android UI so it can be unit-tested. */
object ShareRouting {
    sealed interface Route {
        data class Text(val text: String) : Route
        data class ClipboardImage(val uri: Uri) : Route
        data class Files(val uris: List<Uri>) : Route
        data object Nothing : Route
    }

    fun route(action: String?, type: String?, streams: List<Uri>, text: String?): Route = when {
        streams.isEmpty() && !text.isNullOrBlank() -> Route.Text(text)
        streams.isEmpty() -> Route.Nothing
        action == Intent.ACTION_SEND && streams.size == 1 && type?.startsWith("image/") == true && type != "image/gif" -> Route.ClipboardImage(streams.single())
        else -> Route.Files(streams)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocumentSheet(name: String, known: List<LocalDocument>, onUpdate: (LocalDocument) -> Unit, onOpen: (String?) -> Unit, onSave: () -> Unit, onClose: () -> Unit) {
    val peers by Link.peers.collectAsStateWithLifecycle()
    val status by Link.status.collectAsStateWithLifecycle()
    // Dismissing the sheet while the file is being read must not take Pairly's right to read it.
    var busy by remember { mutableStateOf(false) }
    fun once(run: () -> Unit) { if (!busy) { busy = true; run() } }
    ModalBottomSheet(onDismissRequest = { if (!busy) onClose() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl).navigationBarsPadding().padding(bottom = Space.l)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = Space.s))
            known.forEach { document ->
                ListRow(stringResource(R.string.documents_update), subtitle = document.name, icon = Icons.Rounded.Sync, onClick = { once { onUpdate(document) } })
            }
            if (status.isReady) {
                ListRow(stringResource(R.string.share_link_open), icon = Icons.Rounded.Computer, onClick = { once { onOpen(null) } })
                others(peers).forEach { peer ->
                    ListRow(stringResource(R.string.documents_open_on, peer.name), icon = Icons.Rounded.TabletAndroid, onClick = { once { onOpen(peer.deviceId) } })
                }
            }
            ListRow(stringResource(R.string.documents_save_pc), icon = Icons.Rounded.SaveAlt, onClick = { once(onSave) })
        }
    }
}

/** Says that the document is up to date on the PC, and closes by itself when there is nothing to decide. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpdatedSheet(name: String, after: LocalDocument?, failed: Boolean, onUndo: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val arrived = after?.state == LocalDocument.State.Synced || after?.state == LocalDocument.State.Waiting
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        val manager = context.getSystemService(AccessibilityManager::class.java)
        delay(if (Build.VERSION.SDK_INT >= 29) manager.getRecommendedTimeoutMillis(5_000, AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT).toLong() else 5_000)
        onClose()
    }
    // Closing it while the file is being read must not take Pairly's right to read it.
    ModalBottomSheet(onDismissRequest = { if (after != null || failed) onClose() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl).navigationBarsPadding().padding(bottom = Space.l), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        failed -> stringResource(R.string.share_failed)
                        after == null -> stringResource(R.string.documents_updating)
                        after.state == LocalDocument.State.Synced -> stringResource(R.string.documents_updated)
                        else -> Documents.status(context, after)
                    },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (after != null) TextButton(onUndo) { Text(stringResource(R.string.pdf_undo)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkSheet(title: String, onOpen: () -> Unit, onCopy: () -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl).navigationBarsPadding().padding(bottom = Space.l)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = Space.s))
            ListRow(stringResource(R.string.share_link_open), icon = Icons.Rounded.Computer, onClick = onOpen)
            ListRow(stringResource(R.string.share_link_copy), icon = Icons.Rounded.ContentPaste, onClick = onCopy)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareSheet(onClose: () -> Unit) {
    val state by FileShareSender.state.collectAsStateWithLifecycle()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(state.done) {
        if (state.done && state.failed == 0) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl).navigationBarsPadding().padding(bottom = Space.l)) {
            val count = state.files.size
            AnimatedContent(
                targetState = when {
                    !state.done -> 0
                    state.failed == 0 -> 1
                    else -> 2
                },
                transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.96f)).togetherWith(fadeOut()) },
                label = "share-title"
            ) { phase ->
                Text(
                    when (phase) {
                        0 -> pluralStringResource(R.plurals.share_sending, count, count)
                        1 -> pluralStringResource(R.plurals.share_saved, count, count)
                        else -> pluralStringResource(R.plurals.share_some_failed, state.failed, state.failed)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            Spacer(Modifier.height(Space.xs))
            Text(
                stringResource(R.string.share_destination),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(Space.l))
            if (state.active) {
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
                Spacer(Modifier.height(Space.l))
            }
            LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                items(state.files, key = { it.id }) { file -> TransferRow(Transfer.of(file)) }
            }
            Spacer(Modifier.height(Space.xl))
            PrimaryButton(
                stringResource(if (state.active) R.string.share_hide else R.string.action_done),
                onClick = {
                    if (!state.active) FileShareSender.clearFinished()
                    onClose()
                }
            )
        }
    }
}

internal fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}
