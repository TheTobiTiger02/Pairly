package dev.pairly.android.continuity.documents

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.view.InputDevice

/** Pairly's own page for PDFs, for phones that have what it is built on. */
object PdfPage {
    fun supported(name: String): Boolean = name.endsWith(".pdf", ignoreCase = true) && capable

    private val capable: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 18
    }

    fun intent(context: Context, document: LocalDocument): Intent = Intent(context, PdfEditorActivity::class.java)
        .setData(Uri.fromParts("pairly-document", document.id, null))

    private fun options(context: Context) = context.getSharedPreferences("documents", Context.MODE_PRIVATE)

    /** Without a pen the finger writes, unless switched off; with one it scrolls, unless switched on. */
    fun fingerWrites(context: Context): Boolean = options(context).getBoolean("finger", !hasPen(context))
    fun setFingerWrites(context: Context, on: Boolean) = options(context).edit().putBoolean("finger", on).apply()

    fun hasPen(context: Context): Boolean = context.getSystemService(InputManager::class.java).run {
        inputDeviceIds.any { getInputDevice(it)?.supportsSource(InputDevice.SOURCE_STYLUS) == true }
    }
}

enum class PdfTool { Pen, Highlighter, Eraser }

/** What the page writes with. Kept for the next document. */
data class PdfTools(val tool: PdfTool = PdfTool.Pen, val pen: Int = 0, val penWidth: Int = 1, val highlighter: Int = 0, val highlighterWidth: Int = 1) {
    val color: Int get() = if (tool == PdfTool.Highlighter) HIGHLIGHTERS[highlighter] else PENS[pen]

    fun withColor(index: Int) = if (tool == PdfTool.Highlighter) copy(highlighter = index) else copy(tool = PdfTool.Pen, pen = index)
    fun withWidth(index: Int) = if (tool == PdfTool.Highlighter) copy(highlighterWidth = index) else copy(tool = PdfTool.Pen, penWidth = index)

    fun store(context: Context) = context.getSharedPreferences("documents", Context.MODE_PRIVATE).edit()
        .putString("tools", listOf(tool.ordinal, pen, penWidth, highlighter, highlighterWidth).joinToString(",")).apply()

    companion object {
        val PENS = listOf(0xFF1D3FBB, 0xFF1B1C1F, 0xFFC8321E, 0xFF1E7A3C, 0xFF8A4BB0).map { it.toInt() }
        val HIGHLIGHTERS = listOf(0xFFFFD21F, 0xFF6FD97E, 0xFF5CB8F2, 0xFFF587B5, 0xFFFFA04D).map { it.toInt() }
        /** In points of the page. */
        val PEN_WIDTHS = listOf(1.2f, 2f, 3.5f)
        val HIGHLIGHTER_WIDTHS = listOf(9f, 14f, 22f)

        fun load(context: Context): PdfTools = parse(context.getSharedPreferences("documents", Context.MODE_PRIVATE).getString("tools", null))

        fun parse(text: String?): PdfTools {
            val parts = text?.split(',')?.map { it.toIntOrNull() ?: return PdfTools() } ?: return PdfTools()
            if (parts.size != 5 || parts[0] !in PdfTool.entries.indices || parts[1] !in PENS.indices || parts[2] !in PEN_WIDTHS.indices ||
                parts[3] !in HIGHLIGHTERS.indices || parts[4] !in HIGHLIGHTER_WIDTHS.indices) return PdfTools()
            // An eraser left in hand would surprise in the next document.
            return PdfTools(PdfTool.entries[parts[0]].takeIf { it != PdfTool.Eraser } ?: PdfTool.Pen, parts[1], parts[2], parts[3], parts[4])
        }
    }
}
