@file:SuppressLint("NewApi", "RestrictedApi")
@file:OptIn(androidx.pdf.ExperimentalPdfApi::class)

package dev.pairly.android.continuity.documents

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.SparseArray
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.pdf.EditablePdfDocument
import androidx.pdf.EditsDraft
import androidx.pdf.MutableEditsDraft
import androidx.pdf.PdfDocument
import androidx.pdf.SandboxedPdfLoader
import androidx.pdf.annotation.content.InsertDraftEditOperation
import androidx.pdf.annotation.content.PathPdfObject
import androidx.pdf.annotation.content.StampAnnotation
import androidx.pdf.annotation.manager.PdfAnnotationsManager
import androidx.pdf.ink.EditableDocumentViewModel
import androidx.pdf.ink.EditablePdfViewerFragment
import androidx.pdf.view.PdfView
import androidx.pdf.view.annotation.draganddrop.AnnotationToolbarCoordinatorView
import androidx.pdf.view.annotation.tool.Eraser
import androidx.pdf.view.annotation.tool.Highlighter
import androidx.pdf.view.annotation.tool.Pen
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/** The pages themselves, without the library's toolbar: Pairly has its own. */
class PdfPageFragment : EditablePdfViewerFragment() {
    interface Host {
        fun pdfLoaded()
        fun pdfFailed(error: Throwable)
    }

    private val page get() = documentViewModel as EditableDocumentViewModel
    private val host get() = activity as? Host
    /** Null should a newer library keep the notes elsewhere. */
    private val notesField by lazy {
        EditableDocumentViewModel::class.java.declaredFields.firstOrNull { it.type == PdfAnnotationsManager::class.java }?.apply { isAccessible = true }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Made here before the library asks for it, as its own would open the document without the exact handwriting.
        val loader = PdfExactLoader(SandboxedPdfLoader(requireContext().applicationContext, Dispatchers.IO))
        ViewModelProvider(this, viewModelFactory { initializer { EditableDocumentViewModel(createSavedStateHandle(), loader) } })[EditableDocumentViewModel::class.java]
        super.onCreate(savedInstanceState)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        find(view) { it is AnnotationToolbarCoordinatorView }?.let { (it.parent as ViewGroup).removeView(it) }
        // The library's own pencil button comes back with every tap on a page that is only read.
        (toolboxView.parent as? ViewGroup)?.removeView(toolboxView)
        // While zooming the library draws the page again only when it also scrolls. Zoomed out at the
        // top left it stood still, while the writing, which lies in a view of its own, shrank.
        pdfView.addOnViewportChangedListener(object : PdfView.OnViewportChangedListener {
            override fun onViewportChanged(firstVisiblePage: Int, visiblePagesCount: Int, pageLocations: SparseArray<RectF>, zoomLevel: Float) = pdfView.postInvalidateOnAnimation()
        })
        paintGround()
        arguments?.getString("file")?.let { documentUri = Uri.fromFile(File(it)) }
    }

    override fun onLoadDocumentSuccess(document: PdfDocument) {
        super.onLoadDocumentSuccess(document)
        isToolboxVisible = false
        if (notesField == null) host?.pdfFailed(IllegalStateException("The notes can't be read.")) else host?.pdfLoaded()
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        host?.pdfFailed(error)
    }

    val canUndo: StateFlow<Boolean> get() = PdfInk.canUndo(page)
    val canRedo: StateFlow<Boolean> get() = PdfInk.canRedo(page)
    fun undo() = PdfInk.undo(page)
    fun redo() = PdfInk.redo(page)

    fun use(tools: PdfTools) = PdfInk.use(page, when (tools.tool) {
        PdfTool.Pen -> Pen(PdfTools.PEN_WIDTHS[tools.penWidth], tools.color)
        PdfTool.Highlighter -> Highlighter(PdfTools.HIGHLIGHTER_WIDTHS[tools.highlighterWidth], tools.color, null)
        PdfTool.Eraser -> Eraser
    })

    /** Everything written since the document was loaded; null while there is no document. */
    suspend fun notes(): EditsDraft? = (notesField?.get(page) as? PdfAnnotationsManager)?.getAnnotationModifications()

    var shownPage: Int
        get() = if (view == null) 0 else pdfView.firstVisiblePage
        set(value) { if (view != null) pdfView.scrollToPage(value) }

    fun paintGround() { if (view != null) pdfView.setBackgroundColor(requireContext().getColor(dev.pairly.android.R.color.pdf_ground)) }

    fun scroller(): View? = if (view == null) null else pdfView

    companion object {
        val NONE: EditsDraft = MutableEditsDraft().toEditsDraft()

        fun of(file: File) = PdfPageFragment().apply { arguments = Bundle().apply { putString("file", file.path) } }

        /** Puts [notes] onto [start] in a second copy of the document, so that the page on screen keeps its undo. */
        suspend fun write(context: Context, start: File, notes: EditsDraft, into: File) {
            val strokes = ArrayList<PdfExactInk.Stroke>()
            val marked = MutableEditsDraft()
            notes.operations.forEach { edit ->
                val stamp = (edit as? InsertDraftEditOperation)?.annotation as? StampAnnotation
                val path = stamp?.pdfObjects?.singleOrNull() as? PathPdfObject ?: return@forEach marked.addOperation(edit)
                strokes += PdfExactInk.Stroke(stamp.pageNum, path.brushWidth, path.inputs.map { PdfExactInk.Point(it.x, it.y, it.command == PathPdfObject.PathInput.MOVE_TO) })
                // The library rounds the edges too, which would cut the outermost ink off.
                val room = RectF(stamp.bounds).apply { inset(-2f, -2f) }
                marked.insert(StampAnnotation(stamp.pageNum, room, listOf(PathPdfObject(path.brushColor, PdfExactInk.mark(strokes.size - 1).toFloat(), path.inputs))))
            }
            val document = SandboxedPdfLoader(context.applicationContext, Dispatchers.IO).openDocument(Uri.fromFile(start), null)
            document.use {
                (it as EditablePdfDocument).applyEdits(marked.toEditsDraft())
                it.createWriteHandle().use { handle ->
                    val mode = ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE
                    ParcelFileDescriptor.open(into, mode).use { target -> handle.writeTo(target) }
                }
            }
            PdfExactInk.refine(into, strokes)
        }

        fun find(view: View, match: (View) -> Boolean): View? {
            if (match(view)) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index), match)?.let { return it }
            return null
        }
    }
}

/** Sends the pen to the ink and, unless the finger writes, fingers straight to the pages, which scroll and zoom. */
@SuppressLint("ViewConstructor")
class PdfInkFrame(context: Context, private val scroller: () -> View?) : FrameLayout(context) {
    var fingerWrites = false
    private var scrolling = false
    private var pen = NO_DEVICE
    private var penAt = 0L
    private var down = false
    private var touchedAt = 0L

    /** Nobody is writing or scrolling. A touch that never ended counts for a while only. */
    val rests: Boolean get() = SystemClock.uptimeMillis() - touchedAt >= if (down) 5_000 else 1_000

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val isPen = event.isFromSource(InputDevice.SOURCE_STYLUS) || event.getToolType(0).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }
        val first = event.actionMasked == MotionEvent.ACTION_DOWN
        val last = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        down = !last
        touchedAt = event.eventTime
        // Android may take a pen away without a word.
        if (!isPen && first && event.eventTime - penAt > 1_500) pen = NO_DEVICE
        if (isPen) penAt = event.eventTime
        if (isPen && first) {
            // The hand often lands before the pen does.
            if (scrolling) { toScroller(event, MotionEvent.ACTION_CANCEL); scrolling = false }
            pen = event.deviceId
        } else if (!isPen && pen != NO_DEVICE) return true
        if (first) scrolling = !isPen && !fingerWrites
        if (isPen && last) pen = NO_DEVICE
        if (!scrolling) return super.dispatchTouchEvent(event)
        return toScroller(event, event.action).also { if (last) scrolling = false }
    }

    private fun toScroller(event: MotionEvent, action: Int): Boolean {
        val target = scroller() ?: return false
        val (here, there) = IntArray(2).also(::getLocationOnScreen) to IntArray(2).also(target::getLocationOnScreen)
        val moved = MotionEvent.obtain(event)
        moved.action = action
        moved.offsetLocation((here[0] - there[0]).toFloat(), (here[1] - there[1]).toFloat())
        return target.dispatchTouchEvent(moved).also { moved.recycle() }
    }

    private companion object { const val NO_DEVICE = Int.MIN_VALUE }
}
