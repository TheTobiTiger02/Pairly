package dev.pairly.android.continuity.documents

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A document of the PC on this phone. [base] is the content both sides last agreed on. */
@Serializable
data class LocalDocument(
    val id: String,
    val hostId: String,
    val name: String,
    val token: String,
    val editable: Boolean,
    val base: String = "",
    val state: State = State.Synced,
    val usedAt: Long = 0,
    /** When a change from here last reached the PC. */
    val savedAt: Long = 0
) {
    @Serializable
    enum class State {
        Synced,
        /** Changed here; goes to the PC once it can be reached. */
        Unsent,
        /** On the PC, which puts it into the file when the program there lets go of it. */
        Waiting,
        /** Changed on both sides: the user chooses. */
        Conflict,
        /** The PC no longer has the file where it was. */
        Gone,
        /** The PC does not take changes to it. */
        Refused
    }

    val extension: String get() = name.substringAfterLast('.', "").lowercase()
}

enum class Resolution { Mine, Pc, Both }

/** The PC's side of a document. Throws [IOException] when it can't be reached. */
interface DocumentRemote {
    sealed interface Fetched {
        val editable: Boolean
        val waiting: Boolean
        data class Same(override val editable: Boolean, override val waiting: Boolean) : Fetched
        data class New(val hash: String, override val editable: Boolean, override val waiting: Boolean) : Fetched
    }

    /** Writes the newest content to [into] unless the phone already has it ([have]); null when the PC no longer has it. */
    suspend fun fetch(document: LocalDocument, have: String, into: File): Fetched?

    /** Returns what the PC did with [content]. */
    suspend fun push(document: LocalDocument, content: File, hash: String, mode: String): LocalDocument.State
}

/**
 * The working copies of the PC's documents. An app opens the copy here; what it saves is compared
 * with [LocalDocument.base] and goes to the PC, now or as soon as the PC is there again.
 */
class DocumentShelf(private val folder: File, private val remote: DocumentRemote, private val now: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val index = File(folder, "index.json")
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val writers = ConcurrentHashMap<String, Int>()
    private val flow = MutableStateFlow(load())
    val documents: StateFlow<List<LocalDocument>> = flow.asStateFlow()

    fun find(id: String): LocalDocument? = flow.value.firstOrNull { it.id == id }
    fun file(document: LocalDocument) = File(File(folder, document.id), document.name)

    /** Gets the newest content. Offline, or with unsent changes here, the copy on this phone is the one to open. */
    suspend fun bring(offered: LocalDocument): LocalDocument = locked(offered.id) {
        require(valid(offered)) { "Not a document." }
        val known = find(offered.id)
        var document = (known ?: offered).copy(token = offered.token, editable = offered.editable, usedAt = now())
        store(document)
        if (known != null && hasChange(document)) {
            document = send(document)
            if (hasChange(document)) return@locked document
        }
        try {
            fetch(document, keepWhileOpen = true)
        } catch (error: IOException) {
            if (known == null || !file(known).exists()) {
                if (known == null) drop(document.id)
                throw error
            }
            document
        }
    }

    /** Looks whether the app saved something, and sends it. */
    suspend fun sync(id: String): LocalDocument? = locked(id) {
        val document = find(id) ?: return@locked null
        when {
            !hasChange(document) -> if (document.state == LocalDocument.State.Waiting || document.state == LocalDocument.State.Unsent)
                try { fetch(document, keepWhileOpen = true) } catch (_: IOException) { document } else document
            document.state == LocalDocument.State.Conflict || document.state == LocalDocument.State.Gone -> document
            else -> send(document)
        }
    }

    suspend fun resolve(id: String, how: Resolution): LocalDocument? = locked(id) {
        val document = find(id) ?: return@locked null
        when (how) {
            Resolution.Mine -> send(document, "replace")
            Resolution.Pc -> fetch(document, keepWhileOpen = false)
            Resolution.Both -> {
                val sent = send(document, "copy")
                // Saved beside the PC's file, so this one continues with what the PC has.
                if (sent.state == LocalDocument.State.Synced) fetch(sent, keepWhileOpen = false) else sent
            }
        }
    }

    /** A changed copy an app shared back takes the place of the working copy. */
    suspend fun take(id: String, content: InputStream): LocalDocument? = locked(id) {
        val document = find(id) ?: return@locked null
        fill(document, content)
        if (hasChange(document)) send(document) else document
    }

    /** A document that starts on this phone. */
    suspend fun create(offered: LocalDocument, content: InputStream): LocalDocument = locked(offered.id) {
        require(valid(offered)) { "Not a document." }
        val document = offered.copy(state = LocalDocument.State.Unsent, usedAt = now())
        fill(document, content)
        store(document)
        send(document)
    }

    fun settled(id: String) {
        find(id)?.takeIf { it.state == LocalDocument.State.Waiting }?.let { store(it.copy(state = LocalDocument.State.Synced, savedAt = now())) }
    }

    fun forget(id: String) = drop(id)
    fun forgetIfSent(document: LocalDocument): Boolean = !hasChange(document).also { if (!it) drop(document.id) }

    fun opened(id: String) { writers.merge(id, 1, Int::plus) }
    fun closed(id: String) { writers.computeIfPresent(id) { _, count -> (count - 1).takeIf { it > 0 } } }

    /** Copies nobody opened for a while and that hold nothing the PC lacks. */
    fun tidy() = flow.value.filter { it.state == LocalDocument.State.Synced && now() - it.usedAt > KEEP_MS && !hasChange(it) }.forEach { drop(it.id) }

    private suspend fun send(document: LocalDocument, mode: String = "ask"): LocalDocument {
        val copy = File(folder, "send-${document.id}")
        try {
            // The app may save again while this is under way.
            file(document).copyTo(copy, overwrite = true)
            if (!isWhole(copy, document.extension)) return document
            val hash = hash(copy)
            val state = try {
                if (!document.editable) LocalDocument.State.Refused else remote.push(document, copy, hash, mode)
            } catch (_: IOException) { LocalDocument.State.Unsent }
            val arrived = state == LocalDocument.State.Synced || state == LocalDocument.State.Waiting
            return store((find(document.id) ?: document).copy(state = state,
                base = if (arrived && mode != "copy") hash else document.base, savedAt = if (arrived) now() else document.savedAt))
        } finally { copy.delete() }
    }

    private suspend fun fetch(document: LocalDocument, keepWhileOpen: Boolean): LocalDocument {
        val incoming = File(folder, "get-${document.id}")
        try {
            val have = file(document).takeIf { it.exists() }?.let(::hash).orEmpty()
            val fetched = remote.fetch(document, have, incoming)
            if (fetched == null) {
                if (have.isEmpty()) throw IOException("The file is no longer on the PC.")
                return store(document.copy(state = LocalDocument.State.Gone))
            }
            val state = if (fetched.waiting) LocalDocument.State.Waiting else LocalDocument.State.Synced
            if (fetched is DocumentRemote.Fetched.New) {
                if (hash(incoming) != fetched.hash) throw IOException("The file didn't arrive completely.")
                // An app that still writes into the old copy would lose what it saves next.
                if (keepWhileOpen && writers.containsKey(document.id)) return document
                replace(document) { target -> incoming.copyTo(target, overwrite = true) }
                return store(document.copy(base = fetched.hash, state = state, editable = fetched.editable))
            }
            return store(document.copy(base = have, state = state, editable = fetched.editable))
        } finally { incoming.delete() }
    }

    private fun hasChange(document: LocalDocument): Boolean = file(document).let { it.exists() && hash(it) != document.base }

    private fun fill(document: LocalDocument, content: InputStream) =
        replace(document) { target -> content.use { input -> target.outputStream().use { input.copyTo(it) } } }

    private fun replace(document: LocalDocument, write: (File) -> Unit) {
        val target = file(document)
        target.parentFile!!.mkdirs()
        val beside = File(folder, "new-${document.id}")
        try {
            write(beside)
            if (!beside.renameTo(target)) beside.copyTo(target, overwrite = true)
        } finally { beside.delete() }
    }

    private suspend fun <T> locked(id: String, run: suspend () -> T): T = locks.getOrPut(id) { Mutex() }.withLock { run() }

    @Synchronized private fun store(document: LocalDocument): LocalDocument {
        flow.value = (flow.value.filter { it.id != document.id } + document).sortedByDescending { it.usedAt }
        save()
        return document
    }

    @Synchronized private fun drop(id: String) {
        flow.value = flow.value.filter { it.id != id }
        save()
        if (ID.matches(id)) File(folder, id).deleteRecursively()
    }

    private fun save() {
        folder.mkdirs()
        val next = File(folder, "index.new")
        next.writeText(json.encodeToString(flow.value))
        if (!next.renameTo(index)) { index.writeText(next.readText()); next.delete() }
    }

    private fun load(): List<LocalDocument> = runCatching { json.decodeFromString<List<LocalDocument>>(index.readText()) }.getOrDefault(emptyList())

    companion object {
        private val ID = Regex("[0-9a-f]{32}")
        private const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
        private val EXTENSIONS = setOf("pdf", "doc", "docx", "rtf", "odt", "xls", "xlsx", "ods", "csv", "ppt", "pptx", "odp", "txt", "md",
            "png", "jpg", "jpeg", "webp", "heic", "tif", "tiff")

        private fun valid(document: LocalDocument) = ID.matches(document.id) && document.name.isNotBlank() &&
            document.name !in setOf(".", "..") && document.name.none { it == '/' || it.code < 32 }

        fun isDocument(name: String) = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

        fun hash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** An app that is killed while saving leaves half a file. That must not replace the PC's. */
        fun isWhole(file: File, extension: String): Boolean {
            if (file.length() == 0L) return extension in setOf("txt", "md", "csv")
            val (end, within) = when (extension) {
                "pdf" -> "%%EOF" to 4096L
                "docx", "xlsx", "pptx", "odt", "ods", "odp" -> ("PK" + 5.toChar() + 6.toChar()) to 66_000L
                else -> return true
            }
            val tail = RandomAccessFile(file, "r").use { input ->
                val size = minOf(input.length(), within).toInt()
                input.seek(input.length() - size)
                ByteArray(size).also(input::readFully)
            }
            return tail.toString(Charsets.ISO_8859_1).contains(end)
        }

        /** Documents a shared file may be a new state of: the same kind, and the same name apart from what apps add to a copy. */
        fun matching(name: String, documents: List<LocalDocument>): List<LocalDocument> {
            val extension = name.substringAfterLast('.', "").lowercase()
            val stem = plain(name)
            return documents.filter { it.extension == extension && it.editable }.mapNotNull { document ->
                val known = plain(document.name)
                when {
                    stem == known -> 0 to document
                    known.length >= 4 && stem.startsWith(known) && !stem[known.length].isLetterOrDigit() -> 1 to document
                    else -> null
                }
            }.sortedWith(compareBy({ it.first }, { -it.second.name.length })).map { it.second }
        }

        private fun plain(name: String) = name.substringBeforeLast('.').lowercase().replace('_', ' ')
            .replace(Regex("\\s*(\\(\\d+\\)|- (copy|kopie))$"), "").trim()
    }
}
