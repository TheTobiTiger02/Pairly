@file:SuppressLint("NewApi", "RestrictedApi")
@file:OptIn(androidx.pdf.ExperimentalPdfApi::class)

package dev.pairly.android.continuity.documents

import android.annotation.SuppressLint
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.pdf.EditablePdfDocument
import androidx.pdf.PdfDocument
import androidx.pdf.PdfLoader
import androidx.pdf.RenderParams
import androidx.pdf.annotation.content.KeyedPdfAnnotation
import androidx.pdf.annotation.content.PathPdfObject
import androidx.pdf.annotation.content.StampAnnotation
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Opens documents so that earlier handwriting shows as exactly as the file holds it. */
class PdfExactLoader(private val loader: PdfLoader) : PdfLoader {
    override suspend fun openDocument(uri: Uri, password: String?) = exact(uri, loader.openDocument(uri, password))

    override suspend fun openDocument(uri: Uri, fileDescriptor: ParcelFileDescriptor, password: String?, renderParams: RenderParams) =
        exact(uri, loader.openDocument(uri, fileDescriptor, password, renderParams))

    private fun exact(uri: Uri, document: PdfDocument): PdfDocument {
        val path = uri.path?.takeIf { uri.scheme == "file" }
        return if (document is EditablePdfDocument && path != null) PdfExactDocument(document, File(path)) else document
    }
}

private val ASK_AGAIN = longArrayOf(0, 50, 200)

private class PdfExactDocument(private val document: EditablePdfDocument, file: File) : EditablePdfDocument by document {
    private val drawn by lazy { runCatching { PdfExactInk.read(file) }.getOrDefault(emptyList()) }

    override suspend fun getAnnotationsForPage(pageNum: Int): List<KeyedPdfAnnotation> {
        var notes = document.getAnnotationsForPage(pageNum)
        // Right after opening, Android sometimes says that a page has no notes although it has, and
        // the library would keep that answer: the notes, still in the file, would not be shown.
        for (wait in ASK_AGAIN) {
            if (notes.isNotEmpty()) break
            delay(wait)
            notes = document.getAnnotationsForPage(pageNum)
        }
        return if (notes.isEmpty()) notes else withContext(Dispatchers.IO) { notes.map { runCatching { exact(it) }.getOrDefault(it) } }
    }

    // Lint knows only PathOps, which the library keeps to itself; PathInput's are the same values.
    @android.annotation.SuppressLint("WrongConstant")
    private fun exact(note: KeyedPdfAnnotation): KeyedPdfAnnotation {
        val stamp = note.annotation as? StampAnnotation ?: return note
        val path = stamp.pdfObjects.singleOrNull() as? PathPdfObject ?: return note
        val rounded = path.inputs.map { PdfExactInk.Point(it.x, it.y, it.command == PathPdfObject.PathInput.MOVE_TO) }
        val points = PdfExactInk.exact(rounded, drawn)
        if (points == null) return note
        val inputs = points.map { PathPdfObject.PathInput(it.x, it.y, if (it.starts) PathPdfObject.PathInput.MOVE_TO else PathPdfObject.PathInput.LINE_TO) }
        return KeyedPdfAnnotation(note.key, StampAnnotation(stamp.pageNum, stamp.bounds, listOf(PathPdfObject(path.brushColor, path.brushWidth, inputs))))
    }
}
