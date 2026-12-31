package dev.pairly.android.features.files

import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A file on its way from the PC to this phone, or one that arrived. */
data class IncomingFile(
    val id: String,
    val name: String,
    val size: Long,
    val received: Long = 0,
    val status: Status = Status.Waiting,
    val uri: Uri? = null,
    val mime: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val canRetry: Boolean = false
) {
    enum class Status { Waiting, Receiving, Saved, Failed, Cancelled }

    val running: Boolean get() = status == Status.Waiting || status == Status.Receiving
    val progress: Float get() = if (size <= 0) 0f else (received.toFloat() / size).coerceIn(0f, 1f)
}

/**
 * Everything the PC sends to this phone, whichever way it travels, for the transfer list. Whoever
 * does the transfer reports here and says how it can be stopped or asked for again.
 */
object IncomingFiles {
    private const val KEEP = 40
    private val flow = MutableStateFlow<List<IncomingFile>>(emptyList())
    val files: StateFlow<List<IncomingFile>> = flow.asStateFlow()
    private val cancels = ConcurrentHashMap<String, () -> Unit>()
    private val retries = ConcurrentHashMap<String, () -> Unit>()

    fun find(id: String): IncomingFile? = flow.value.firstOrNull { it.id == id }

    fun isCancelled(id: String): Boolean = find(id)?.status == IncomingFile.Status.Cancelled

    /** Adds the file, or starts it over when it is already listed. */
    fun begin(file: IncomingFile, retry: (() -> Unit)? = null) {
        cancels.remove(file.id)
        if (retry != null) retries[file.id] = retry else retries.remove(file.id)
        val added = file.copy(canRetry = retry != null)
        flow.update { list ->
            if (list.any { it.id == file.id }) list.map { if (it.id == file.id) added else it }
            else (listOf(added) + list).take(KEEP)
        }
    }

    /** The bytes are coming now; [cancel] breaks off the connection they come over. */
    fun receiving(id: String, cancel: () -> Unit) {
        cancels[id] = cancel
        change(id) { if (it.running) it.copy(status = IncomingFile.Status.Receiving, received = 0) else it }
    }

    /** Called for every block read; the list only changes with each percent. */
    fun progress(id: String, received: Long) {
        val file = find(id) ?: return
        if (file.size > 0 && received < file.size && received - file.received < file.size / 100) return
        change(id) { if (it.running) it.copy(received = received) else it }
    }

    fun saved(id: String, name: String, uri: Uri?, mime: String?) {
        cancels.remove(id)
        change(id) { it.copy(status = IncomingFile.Status.Saved, name = name, received = it.size, uri = uri, mime = mime) }
    }

    fun failed(id: String) {
        cancels.remove(id)
        change(id) { if (it.status == IncomingFile.Status.Cancelled) it else it.copy(status = IncomingFile.Status.Failed) }
    }

    fun cancel(id: String) {
        if (find(id)?.running != true) return
        change(id) { it.copy(status = IncomingFile.Status.Cancelled) }
        cancels.remove(id)?.invoke()
    }

    fun retry(id: String) {
        retries[id]?.invoke()
    }

    fun clearFinished() = flow.update { list -> list.filter { it.running } }

    private fun change(id: String, change: (IncomingFile) -> IncomingFile) =
        flow.update { list -> list.map { if (it.id == id) change(it) else it } }
}
