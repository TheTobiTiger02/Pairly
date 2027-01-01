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
    val savedAt: Long = 0,
    /** The content an app with a copy of its own, such as Samsung Notes, last got or gave. */
    val lent: String? = null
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
    /** Held only while the working copy is exchanged, so that saving never waits for the network. */
    private val files = ConcurrentHashMap<String, Mutex>()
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
            fetch(document)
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
                try { fetch(document) } catch (_: IOException) { document } else document
            document.state == LocalDocument.State.Conflict || document.state == LocalDocument.State.Gone -> document
            else -> send(document)
        }
    }

    suspend fun resolve(id: String, how: Resolution): LocalDocument? = locked(id) {
        val document = find(id) ?: return@locked null
        when (how) {
            Resolution.Mine -> send(document, "replace")
            Resolution.Pc -> fetch(document, writing = Int.MAX_VALUE)
            Resolution.Both -> {
                val sent = send(document, "copy")
                // Saved beside the PC's file, so this one continues with what the PC has.
                if (sent.state == LocalDocument.State.Synced) fetch(sent, writing = Int.MAX_VALUE) else sent
            }
        }
    }

    /** A changed copy an app shared back takes the place of the working copy, which [undo] brings back. */
    suspend fun take(id: String, content: InputStream): LocalDocument? = locked(id) {
        find(id) ?: return@locked null
        val document = exchanging(id) {
            val document = find(id) ?: return@exchanging null
            val before = file(document)
            if (before.exists()) before.copyTo(previous(id), overwrite = true) else previous(id).delete()
            fill(document, content)
            store(document.copy(lent = hash(before), usedAt = now()))
        } ?: return@locked null
        if (hasChange(document)) send(document) else document
    }

    /** An app gets the document to work on a copy of its own. */
    suspend fun lend(id: String) = exchanging(id) {
        find(id)?.let { document -> file(document).takeIf { it.exists() }?.let { store(document.copy(lent = hash(it))) } }
    }

    /** What an app last shared is still what is here, and what was here before is kept. */
    fun canUndo(id: String): Boolean = previous(id).exists() && find(id)?.let { it.lent != null && file(it).exists() && hash(file(it)) == it.lent } == true

    /** Takes the last [take] back, here and on the PC. Null when something else has been saved since. */
    suspend fun undo(id: String): LocalDocument? = locked(id) {
        val document = exchanging(id) {
            if (!canUndo(id)) return@exchanging null
            val document = find(id) ?: return@exchanging null
            replace(document) { previous(id).copyTo(it, overwrite = true) }
            previous(id).delete()
            // The app still has its copy with the changes: sharing it again is worth a question.
            store(document.copy(lent = null))
        } ?: return@locked null
        if (hasChange(document)) send(document) else document
    }

    private fun previous(id: String) = File(folder, "before-$id")

    /**
     * The one document a shared file is certain to be the new state of: the same name, apart from
     * the date some apps add, used lately, and nothing else has changed it since the app got it.
     */
    fun certain(name: String, hostId: String): LocalDocument? {
        val kin = matching(name, documents.value.filter { it.hostId == hostId })
        val document = kin.filter { sameName(name, it.name) }.singleOrNull() ?: return null
        if (now() - document.usedAt > LATELY_MS || document.state == LocalDocument.State.Conflict || document.state == LocalDocument.State.Gone) return null
        return document.takeIf { it.lent != null && file(it).exists() && hash(file(it)) == it.lent }
    }

    /**
     * Pairly's own page saves: [content] takes the place of [mine], the state the page last read or
     * saved. Returns at once; [sync] sends it. If something else took the place of [mine] meanwhile,
     * the PC gets to see a change that started from [mine], so it asks instead of overwriting.
     */
    suspend fun put(id: String, content: File, mine: String): LocalDocument? {
        val quick = exchanging(id) {
            val document = find(id) ?: return@exchanging null
            if (file(document).exists() && hash(file(document)) != mine) return@exchanging null
            replace(document) { content.copyTo(it, overwrite = true) }
            if (document.state == LocalDocument.State.Synced || document.state == LocalDocument.State.Waiting) store(document.copy(state = LocalDocument.State.Unsent)) else document
        }
        return quick ?: locked(id) {
            exchanging(id) {
                val document = find(id) ?: return@exchanging null
                replace(document) { content.copyTo(it, overwrite = true) }
                store(document.copy(base = mine, state = LocalDocument.State.Unsent))
            }
        }
    }

    /** Pairly's own page shows it and holds no unsaved change: the newest content may come in. */
    suspend fun refresh(id: String): LocalDocument? = locked(id) {
        val document = find(id) ?: return@locked null
        if (hasChange(document)) document else try { fetch(document, writing = 1) } catch (_: IOException) { document }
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
    fun tidy() {
        folder.listFiles { file -> file.name.startsWith("before-") && now() - file.lastModified() > LATELY_MS }?.forEach { it.delete() }
        flow.value.filter { it.state == LocalDocument.State.Synced && now() - it.usedAt > KEEP_MS && !hasChange(it) }.forEach { drop(it.id) }
    }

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

    /** With more than [writing] apps writing into the old copy it stays: they would lose what they save next. */
    private suspend fun fetch(document: LocalDocument, writing: Int = 0): LocalDocument {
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
                if ((writers[document.id] ?: 0) > writing) return document
                return exchanging(document.id) {
                    // Saved here while the other one was on its way.
                    if (file(document).takeIf { it.exists() }?.let(::hash).orEmpty() != have) return@exchanging document
                    replace(document) { target -> incoming.copyTo(target, overwrite = true) }
                    store(document.copy(base = fetched.hash, state = state, editable = fetched.editable))
                }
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

    private suspend fun <T> exchanging(id: String, run: suspend () -> T): T = files.getOrPut(id) { Mutex() }.withLock { run() }
    private suspend fun <T> locked(id: String, run: suspend () -> T): T = locks.getOrPut(id) { Mutex() }.withLock { run() }

    @Synchronized private fun store(document: LocalDocument): LocalDocument {
        flow.value = (flow.value.filter { it.id != document.id } + document).sortedByDescending { it.usedAt }
        save()
        return document
    }

    @Synchronized private fun drop(id: String) {
        flow.value = flow.value.filter { it.id != id }
        save()
        if (ID.matches(id)) { File(folder, id).deleteRecursively(); previous(id).delete() }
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
        private const val LATELY_MS = 24L * 60 * 60 * 1000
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

        /** Samsung Notes shares "Sheet 4.pdf" as "Sheet 4_270101_143205.pdf". */
        fun sameName(shared: String, known: String): Boolean {
            fun bare(name: String) = name.substringBeforeLast('.').lowercase().replace('_', ' ').trim()
            return bare(shared) == bare(known) || bare(shared.replace(Regex("_\\d{6}_\\d{6}(?=\\.[^.]*$)"), "")) == bare(known)
        }

        private fun plain(name: String) = name.substringBeforeLast('.').lowercase().replace('_', ' ')
            .replace(Regex("\\s*(\\(\\d+\\)|- (copy|kopie))$"), "").trim()
    }
}
