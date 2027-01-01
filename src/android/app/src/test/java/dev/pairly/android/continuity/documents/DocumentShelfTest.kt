package dev.pairly.android.continuity.documents

import dev.pairly.android.continuity.documents.LocalDocument.State
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocumentShelfTest {
    @get:Rule val folder = TemporaryFolder()

    /** A PC that behaves as Pairly's DocumentStore does. */
    private class FakePc(var content: String?) : DocumentRemote {
        var online = true
        var editable = true
        val copies = mutableListOf<String>()

        override suspend fun fetch(document: LocalDocument, have: String, into: File): DocumentRemote.Fetched? {
            if (!online) throw IOException()
            into.writeText(content ?: return null)
            val hash = DocumentShelf.hash(into)
            return if (hash == have) DocumentRemote.Fetched.Same(editable, false) else DocumentRemote.Fetched.New(hash, editable, false)
        }

        override suspend fun push(document: LocalDocument, content: File, hash: String, mode: String): State {
            if (!online) throw IOException()
            if (!editable) return State.Refused
            if (mode == "copy") { copies += content.readText(); return State.Synced }
            if (mode == "ask") {
                val now = this.content ?: if (document.base.isEmpty()) "" else return State.Gone
                val current = if (now.isEmpty()) "" else File(content.path + ".pc").let { it.writeText(now); DocumentShelf.hash(it).also { _ -> it.delete() } }
                if (current != document.base && current != hash) return State.Conflict
            }
            this.content = content.readText()
            return State.Synced
        }
    }

    private val id = "0123456789abcdef0123456789abcdef"
    private val offer = LocalDocument(id, "pc", "Notes.txt", "token", editable = true)
    private val pc = FakePc("one")
    private fun shelf() = DocumentShelf(folder.root, pc) { 1_000 }

    @Test fun whatTheAppSavesGoesBack() = runBlocking {
        val shelf = shelf()
        val file = shelf.file(shelf.bring(offer))
        assertEquals("one", file.readText())
        file.writeText("two")
        assertEquals(State.Synced, shelf.sync(id)?.state)
        assertEquals("two", pc.content)
        // And what changes on the PC comes along the next time.
        pc.content = "three"
        assertEquals("three", shelf.file(shelf.bring(offer)).readText())
    }

    @Test fun offlineChangesWaitAndSurviveARestart() = runBlocking {
        val shelf = shelf()
        val file = shelf.file(shelf.bring(offer))
        pc.online = false
        file.writeText("on the train")
        assertEquals(State.Unsent, shelf.sync(id)?.state)
        assertEquals("on the train", shelf.file(shelf.bring(offer)).readText())
        pc.online = true
        assertEquals(State.Synced, shelf().sync(id)?.state)
        assertEquals("on the train", pc.content)
    }

    @Test fun changesOnBothSidesAreKeptUntilOneIsChosen() = runBlocking {
        val shelf = shelf()
        val file = shelf.file(shelf.bring(offer))
        file.writeText("phone")
        pc.content = "pc"
        assertEquals(State.Conflict, shelf.sync(id)?.state)
        // Opening it again must not take the phone's changes away.
        assertEquals("phone", shelf.file(shelf.bring(offer)).readText())
        assertEquals("pc", pc.content)
        assertEquals(State.Synced, shelf.resolve(id, Resolution.Both)?.state)
        assertEquals(listOf("phone"), pc.copies)
        assertEquals("pc", file.readText())

        file.writeText("phone again")
        pc.content = "pc again"
        shelf.sync(id)
        shelf.resolve(id, Resolution.Mine)
        assertEquals("phone again", pc.content)
        assertEquals(State.Synced, shelf.sync(id)?.state)
    }

    @Test fun aSavedCopyReplacesNothingWhileAnAppStillWrites() = runBlocking {
        val shelf = shelf()
        val file = shelf.file(shelf.bring(offer))
        shelf.opened(id)
        pc.content = "newer"
        shelf.bring(offer)
        assertEquals("one", file.readText())
        shelf.closed(id)
        shelf.bring(offer)
        assertEquals("newer", file.readText())
    }

    @Test fun halfASavedFileStaysHere() {
        val file = folder.newFile()
        file.writeText("%PDF-1.7 half")
        assertFalse(DocumentShelf.isWhole(file, "pdf"))
        file.writeText("%PDF-1.7 whole %%EOF\n")
        assertTrue(DocumentShelf.isWhole(file, "pdf"))
        file.writeText("")
        assertFalse(DocumentShelf.isWhole(file, "pdf"))
        file.writeBytes(byteArrayOf(80, 75, 3, 4))
        assertFalse(DocumentShelf.isWhole(file, "docx"))
    }

    @Test fun nothingIsKeptOfADocumentThatNeverArrived() = runBlocking {
        pc.online = false
        val shelf = shelf()
        assertThrows(IOException::class.java) { runBlocking { shelf.bring(offer) } }
        assertNull(shelf.find(id))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { shelf.bring(offer.copy(name = "../x.txt")) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { shelf.bring(offer.copy(id = "..")) } }
        Unit
    }

    @Test fun aFileTheUserSharesIsRecognisedByItsName() {
        fun doc(name: String) = offer.copy(id = name, name = name)
        val lease = doc("Mietvertrag 2027.pdf")
        val other = doc("Mietvertrag.pdf")
        fun found(name: String) = DocumentShelf.matching(name, listOf(other, lease)).map { it.name }
        assertEquals(listOf(lease.name, other.name), found("Mietvertrag 2027.pdf"))
        assertEquals(listOf(lease.name, other.name), found("Mietvertrag_2027_270101_120000.pdf"))
        assertEquals(listOf(other.name), found("Mietvertrag (1).pdf"))
        assertEquals(emptyList<String>(), found("Mietvertraege.pdf"))
        assertEquals(emptyList<String>(), found("Mietvertrag 2027.docx"))
    }
}
