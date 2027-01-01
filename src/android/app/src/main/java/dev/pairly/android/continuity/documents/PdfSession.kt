package dev.pairly.android.continuity.documents

import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One sitting on a PDF. The notes [D] always hold everything written since the sitting began, so each
 * save puts them onto [start], the file as it was then, and never onto what was saved before. A new
 * sitting starts from the saved file, without notes.
 */
class PdfSession<D>(private val shelf: DocumentShelf, val id: String, private val folder: File, private val none: D,
    private val write: suspend (start: File, notes: D, into: File) -> Unit) {
    val start = File(folder, "start.pdf")
    private val saving = Mutex()
    private var mine = ""
    private var saved = none

    suspend fun begin() = saving.withLock {
        folder.deleteRecursively()
        folder.mkdirs()
        val document = shelf.find(id) ?: throw java.io.IOException("No longer here.")
        shelf.file(document).copyTo(start, overwrite = true)
        mine = DocumentShelf.hash(start)
    }

    /** True when [notes] brought something new into the working copy. */
    suspend fun save(notes: D): Boolean = saving.withLock {
        if (notes == saved) return@withLock false
        val next = File(folder, "next.pdf")
        try {
            if (notes == none) start.copyTo(next, overwrite = true) else write(start, notes, next)
            if (!DocumentShelf.isWhole(next, "pdf")) throw java.io.IOException("Not saved completely.")
            shelf.put(id, next, mine) ?: throw java.io.IOException("No longer here.")
            mine = DocumentShelf.hash(next)
            saved = notes
            true
        } finally { next.delete() }
    }

    fun holds(notes: D) = notes == saved

    /** Something other than this page changed the working copy: the PC's newer version came in. */
    suspend fun outdated(): Boolean = saving.withLock {
        val file = shelf.find(id)?.let(shelf::file) ?: return@withLock false
        file.exists() && DocumentShelf.hash(file) != mine
    }

    suspend fun end() = saving.withLock { folder.deleteRecursively() }

    companion object {
        /** A signature covers the file as it was, so writing on it makes it invalid. */
        fun isSigned(file: File): Boolean {
            val mark = "/ByteRange".toByteArray()
            file.inputStream().buffered(128 * 1024).use { input ->
                var hit = 0
                while (true) {
                    val next = input.read()
                    if (next < 0) return false
                    hit = if (next == mark[hit].toInt()) hit + 1 else if (next == mark[0].toInt()) 1 else 0
                    if (hit == mark.size) return true
                }
            }
        }
    }
}
