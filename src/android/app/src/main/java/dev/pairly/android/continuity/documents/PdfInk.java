package dev.pairly.android.continuity.documents;

import android.annotation.SuppressLint;
import androidx.pdf.ink.EditableDocumentViewModel;
import androidx.pdf.view.annotation.tool.AnnotationToolInfo;
import kotlinx.coroutines.flow.StateFlow;

/**
 * The tools of the PDF page for Pairly's own bar. The library only offers them through its own
 * toolbar; calling them from Java makes the build fail should a newer version change them.
 */
@SuppressLint("RestrictedApi")
final class PdfInk {
    private PdfInk() { }

    static void use(EditableDocumentViewModel page, AnnotationToolInfo tool) { page.setCurrentToolInfo$pdf_ink(tool); }
    static void undo(EditableDocumentViewModel page) { page.undo$pdf_ink(); }
    static void redo(EditableDocumentViewModel page) { page.redo$pdf_ink(); }
    static StateFlow<Boolean> canUndo(EditableDocumentViewModel page) { return page.getCanUndo$pdf_ink(); }
    static StateFlow<Boolean> canRedo(EditableDocumentViewModel page) { return page.getCanRedo$pdf_ink(); }
}
