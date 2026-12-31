package dev.pairly.android.continuity.transfer

import android.content.Context
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.FileFetchPayload
import dev.pairly.android.continuity.protocol.FolderEntry
import dev.pairly.android.continuity.protocol.FolderListPayload
import dev.pairly.android.continuity.protocol.FolderListingPayload
import dev.pairly.android.continuity.protocol.MessageTypes
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.continuity.ui.ContinuityTheme
import dev.pairly.android.features.files.IncomingFile
import dev.pairly.android.features.files.IncomingFiles
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.theme.Space
import dev.pairly.android.ui.transfers.Transfer
import dev.pairly.android.ui.transfers.TransferRow
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The folders the PC shares, read-only: listings over the session (`folder.list`), and a file
 * fetched (`file.fetch`) arrives as any file from the PC does, saved in Download/Pairly.
 */
object PcFiles {
    private val listingFlow = MutableStateFlow<FolderListingPayload?>(null)
    /** The answer to the latest [browse]; an older answer arriving late is dropped. */
    val listing: StateFlow<FolderListingPayload?> = listingFlow.asStateFlow()
    @Volatile private var asked: String? = null

    /** Asks for what is in [path], or for the shared folders when it is null. False when not connected. */
    fun clear() { asked = null; listingFlow.value = null }

    fun browse(path: String?): Boolean {
        val requestId = Wire.newId()
        asked = requestId
        listingFlow.value = null
        return Link.send(MessageTypes.FOLDER_LIST, FolderListPayload(requestId, path))
    }

    // Files asked for whose offer has not come yet, as (name, row in the transfer list).
    private val waiting = mutableListOf<Pair<String, String>>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun rowId(entry: FolderEntry) = "pc:" + entry.path

    /** Asks for a file. It is in the transfer list from now on, with its progress. False when not connected. */
    fun fetch(entry: FolderEntry): Boolean {
        val id = rowId(entry)
        if (IncomingFiles.find(id)?.running == true) return true
        if (!Link.send(MessageTypes.FILE_FETCH, FileFetchPayload(entry.path))) return false
        IncomingFiles.begin(IncomingFile(id, entry.name, entry.size), retry = { fetch(entry) })
        synchronized(waiting) { waiting.removeAll { it.second == id }; waiting += entry.name to id }
        main.postDelayed({ if (synchronized(waiting) { waiting.removeAll { it.second == id } }) IncomingFiles.failed(id) }, 20_000)
        return true
    }

    /** The PC offers [name]: the row that asked for it, or null when nothing did. */
    internal fun answered(name: String): String? = synchronized(waiting) {
        waiting.firstOrNull { it.first == name }?.also { waiting.remove(it) }?.second
    }

    fun onListing(listing: FolderListingPayload) {
        if (listing.requestId == asked) listingFlow.value = listing
    }
}

class PcFilesActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(LocaleText.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ContinuityTheme { Surface(color = MaterialTheme.colorScheme.background) { PcFilesScreen(onExit = ::finish) } } }
    }
}

@Composable
private fun PcFilesScreen(onExit: () -> Unit) {
    val status by Link.status.collectAsStateWithLifecycle()
    val listing by PcFiles.listing.collectAsStateWithLifecycle()
    val transfers by IncomingFiles.files.collectAsStateWithLifecycle()
    val title = stringResource(R.string.pc_files_title)
    // The folders walked into, as (path, name); the shared folders themselves at the bottom.
    val trail = remember { mutableStateListOf<Pair<String?, String>>(null to title) }
    val here = trail.last()

    LaunchedEffect(here.first, status.isReady) { if (status.isReady) PcFiles.browse(here.first) }
    fun up() {
        if (trail.size > 1) trail.removeAt(trail.lastIndex) else onExit()
    }
    BackHandler(onBack = ::up)

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        DetailTopBar(here.second, ::up)
        val shown = listing?.takeIf { it.path == here.first || here.first == null && it.path == null }
        when {
            !status.isReady -> Message(stringResource(R.string.ho_not_connected))
            shown == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            shown.error != null -> Message(shown.error)
            shown.entries.isEmpty() -> Message(stringResource(R.string.pc_files_empty))
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Space.l)) {
                items(shown.entries, key = { it.path }) { entry ->
                    val transfer = if (entry.folder) null else transfers.firstOrNull { it.id == PcFiles.rowId(entry) }
                    if (transfer != null) TransferRow(Transfer.of(transfer))
                    else EntryRow(entry) { if (entry.folder) trail.add(entry.path to entry.name) else PcFiles.fetch(entry) }
                }
                if (shown.truncated) item {
                    Text(
                        stringResource(R.string.pc_files_first, shown.entries.size), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = Space.m)
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: FolderEntry, onClick: () -> Unit) {
    val context = LocalContext.current
    val modified = remember(entry.modified) {
        runCatching { OffsetDateTime.parse(entry.modified).atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)) }.getOrNull()
    }
    val detail = listOfNotNull(if (entry.folder) null else Formatter.formatShortFileSize(context, entry.size), modified).joinToString(" · ")
    ListRow(
        entry.name, subtitle = detail, titleLines = 1, icon = if (entry.folder) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile, onClick = onClick,
        trailing = if (entry.folder) null else ({ Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.pc_files_download), tint = MaterialTheme.colorScheme.onSurfaceVariant) })
    )
}

@Composable
private fun Message(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(Space.l))
}
