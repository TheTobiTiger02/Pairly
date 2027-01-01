package dev.pairly.android.continuity.documents

import dev.pairly.android.continuity.documents.LocalDocument.State
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfSessionTest {
    @get:Rule val folder = TemporaryFolder()

    private class FakePc(var content: String) : DocumentRemote {
        var online = true
        override suspend fun fetch(document: LocalDocument, have: String, into: File): DocumentRemote.Fetched {
            if (!online) throw IOException()
            into.writeText(content)
            val hash = DocumentShelf.hash(into)
            return if (hash == have) DocumentRemote.Fetched.Same(true, false) else DocumentRemote.Fetched.New(hash, true, false)
        }
        override suspend fun push(document: LocalDocument, content: File, hash: String, mode: String): State {
            if (!online) throw IOException()
            val current = File(content.path + ".pc").let { it.writeText(this.content); DocumentShelf.hash(it).also { _ -> it.delete() } }
            if (mode == "ask" && current != document.base && current != hash) return State.Conflict
            this.content = content.readText()
            return State.Synced
        }
    }

    private val id = "0123456789abcdef0123456789abcdef"
    private val end = "%%EOF"
    private val pc = FakePc("page$end")
    private val shelf by lazy { DocumentShelf(File(folder.root, "shelf"), pc) { 1_000 } }
    private fun session() = PdfSession(shelf, id, File(folder.root, "page"), emptyList<String>()) { start, notes, into ->
        into.writeText(start.readText().removeSuffix(end) + notes.joinToString("") + end)
    }
    private suspend fun open() = shelf.bring(LocalDocument(id, "pc", "Sheet.pdf", "token", editable = true)).also { shelf.opened(id) }

    @Test fun everySaveStartsFromTheFirstStateAndUndoTakesAStrokeOut() = runBlocking {
        open()
        val session = session().apply { begin() }
        assertTrue(session.save(listOf("A")))
        assertTrue(session.save(listOf("A", "B")))
        shelf.sync(id)
        assertEquals("pageAB$end", pc.content)
        session.save(listOf("A"))
        shelf.sync(id)
        assertEquals("pageA$end", pc.content)
        session.save(emptyList())
        shelf.sync(id)
        assertEquals("page$end", pc.content)
        assertFalse(session.save(emptyList()))
    }

    @Test fun theNextSittingKeepsWhatTheLastOneWrote() = runBlocking {
        open()
        session().apply { begin(); save(listOf("A")) }
        // The app ended without closing the page: the strokes are in the file, the list of strokes is gone.
        session().apply { begin(); save(listOf("B")) }
        shelf.sync(id)
        assertEquals("pageAB$end", pc.content)
    }

    @Test fun savingOfflineWaitsAndIsNoConflictLater() = runBlocking {
        open()
        val session = session().apply { begin() }
        pc.online = false
        session.save(listOf("A"))
        assertEquals(State.Unsent, shelf.sync(id)?.state)
        pc.online = true
        assertEquals(State.Synced, shelf.sync(id)?.state)
        session.save(listOf("A", "B"))
        assertEquals(State.Synced, shelf.sync(id)?.state)
        assertEquals("pageAB$end", pc.content)
        assertFalse(session.outdated())
    }

    @Test fun aNewerVersionComesInOnlyWithoutUnsentChanges() = runBlocking {
        open()
        val session = session().apply { begin() }
        pc.content = "newer$end"
        // Sent again from the PC: the page is open, so its file stays until the page asks.
        shelf.bring(shelf.find(id)!!)
        assertFalse(session.outdated())
        shelf.refresh(id)
        assertTrue(session.outdated())
        session.begin()
        session.save(listOf("A"))
        pc.content = "newest$end"
        shelf.refresh(id)
        assertFalse(session.outdated())
        assertEquals(State.Conflict, shelf.sync(id)?.state)
        assertEquals("newest$end", pc.content)
    }

    @Test fun aStrokeWrittenWhileTheNewerVersionArrivedOverwritesNothing() = runBlocking {
        open()
        val session = session().apply { begin() }
        pc.content = "newer$end"
        shelf.refresh(id)
        session.save(listOf("A"))
        assertEquals(State.Conflict, shelf.sync(id)?.state)
        assertEquals("newer$end", pc.content)
        assertEquals("pageA$end", shelf.file(shelf.find(id)!!).readText())
        shelf.resolve(id, Resolution.Pc)
        assertTrue(session.outdated())
    }

    @Test fun halfAFileIsNotTaken() = runBlocking {
        open()
        val broken = PdfSession(shelf, id, File(folder.root, "page"), "") { _, _, into -> into.writeText("half") }
        broken.begin()
        assertTrue(runCatching { broken.save("A") }.isFailure)
        assertEquals("page$end", shelf.file(shelf.find(id)!!).readText())
        assertFalse(broken.holds("A"))
    }

    @Test fun toolsSurviveAndNonsenseDoesNot() {
        assertEquals(PdfTools(PdfTool.Highlighter, 2, 0, 3, 2), PdfTools.parse("1,2,0,3,2"))
        assertEquals(PdfTool.Pen, PdfTools.parse("2,0,1,0,1").tool)
        assertEquals(PdfTools(), PdfTools.parse("9,9,9,9,9"))
        assertEquals(PdfTools(), PdfTools.parse("x"))
    }

    @Test fun aSignatureIsFound() {
        val file = folder.newFile()
        file.writeText("%PDF //ByteRange [0 1 2 3]")
        assertTrue(PdfSession.isSigned(file))
        file.writeText("%PDF /Byte /Range")
        assertFalse(PdfSession.isSigned(file))
    }
}
