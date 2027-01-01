package dev.pairly.android.continuity.documents

import dev.pairly.android.continuity.documents.PdfExactInk.Point
import dev.pairly.android.continuity.documents.PdfExactInk.Stroke
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfExactInkTest {
    @get:Rule val folder = TemporaryFolder()

    private fun loop(page: Int, x: Double, y: Double, count: Int = 40) =
        Stroke(page, 2f, List(count) { Point((x + it * 1.3 + 9 * cos(it * .5)).toFloat(), (y + 9 * sin(it * .5)).toFloat(), it == 0) })

    /** From the page as shown to the file, for a page of 595 x 842 that is turned and cropped. */
    private val pages = listOf<(Double, Double) -> Pair<Double, Double>>(
        { x, y -> x to 842 - y }, { x, y -> y + 50 to x + 60 }, { x, y -> 595 - x to y }, { x, y -> 520.5 - y to 780.25 - x },
    )

    /** What the library leaves: whole points, and the mark as line width. */
    private fun saved(strokes: List<Stroke>, packed: Boolean = true, trailer: String = ""): File {
        val out = ByteArrayOutputStream()
        fun put(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        put("%PDF-1.7\r\n")
        val offsets = strokes.mapIndexed { index, stroke ->
            out.size().also {
                val path = stroke.points.joinToString(" ") { point ->
                    val (x, y) = pages[stroke.page](point.x.toInt().toDouble(), point.y.toInt().toDouble())
                    "${plain(x)} ${plain(y)} " + if (point.starts) "m" else "l"
                }
                val text = "q 0 0 1 rg 0 0 0 RG ${PdfExactInk.mark(index)} w /FXE1 gs $path f Q\n".toByteArray()
                val content = if (packed) ByteArrayOutputStream().also { raw -> DeflaterOutputStream(raw).use { it.write(text) } }.toByteArray() else text
                put("${index + 1} 0 obj\r\n<</BBox[ 0 0 600 850]${if (packed) "/Filter/FlateDecode" else ""}/Length ${content.size}/Subtype/Form>>stream\r\n")
                out.write(content)
                put("\r\nendstream\r\nendobj\r\n")
            }
        }
        val start = out.size()
        put("xref\r\n0 ${strokes.size + 1}\r\n0000000000 65535 f\r\n")
        offsets.forEach { put("%010d 00000 n\r\n".format(it)) }
        put("trailer\r\n<</Size ${strokes.size + 1}$trailer>>\r\nstartxref\r\n$start\r\n%%EOF\r\n")
        return folder.newFile().apply { writeBytes(out.toByteArray()) }
    }

    private fun plain(value: Double) = if (value == value.toInt().toDouble()) value.toInt().toString() else value.toString()

    private fun assertExact(stroke: Stroke, file: File) {
        val wanted = stroke.points.map { pages[stroke.page](it.x.toDouble(), it.y.toDouble()) }
        assertTrue(PdfExactInk.read(file).any { drawn ->
            drawn.points.size == wanted.size && drawn.points.zip(wanted).all { (has, want) -> abs(has[0] - want.first) < .01 && abs(has[1] - want.second) < .01 }
        })
    }

    @Test fun strokesAreExactOnTurnedAndCroppedPages() {
        val strokes = pages.indices.flatMap { listOf(loop(it, 100.37, 200.81), loop(it, 300.5, 90.25, 25)) }
        for (packed in listOf(true, false)) {
            val file = saved(strokes, packed)
            val before = file.readBytes()
            assertEquals(strokes.size, PdfExactInk.refine(file, strokes))
            strokes.forEach { assertExact(it, file) }
            // An update at the end: what the library wrote stays.
            assertArrayEquals(before, file.readBytes().copyOf(before.size))
        }
    }

    @Test fun aFileThatIsNotUnderstoodStaysAsItIs() {
        val strokes = listOf(loop(0, 100.37, 200.81))
        val files = listOf(saved(strokes, trailer = "/Encrypt 9 0 R"), saved(strokes, trailer = "/XRefStm 12"),
            folder.newFile().apply { writeText("not a PDF") }, folder.newFile(),
            folder.newFile().apply { writeText("startxref\r\n99999999999999999999\r\n%%EOF") })
        for (file in files) {
            val before = file.readBytes()
            assertEquals(0, PdfExactInk.refine(file, strokes))
            assertArrayEquals(before, file.readBytes())
            assertTrue(PdfExactInk.read(file).isEmpty())
        }
    }

    @Test fun aStrokeThatDoesNotMatchStaysRounded() {
        val (one, other) = loop(0, 100.37, 200.81) to loop(0, 300.5, 90.25)
        val file = saved(listOf(one, other))
        assertEquals(1, PdfExactInk.refine(file, listOf(one, Stroke(0, 2f, other.points.drop(1)))))
        assertExact(one, file)
        assertEquals(1, PdfExactInk.read(file).size)
    }

    @Test fun earlierStrokesAreFoundAgainFromRoundedPoints() {
        val strokes = pages.indices.flatMap { page -> List(30) { loop(page, 40.3 + it * 11.7, 60.9 + it * 17.3, 30 + it % 5) } }
        val file = saved(strokes)
        PdfExactInk.refine(file, strokes)
        val drawn = PdfExactInk.read(file)
        for (stroke in strokes) {
            // As Android reads it: the nearest whole points, without repeating one.
            val rounded = stroke.points.map { Point(it.x.roundToInt().toFloat(), it.y.roundToInt().toFloat(), it.starts) }
                .fold(emptyList<Point>()) { sofar, point -> if (sofar.lastOrNull()?.let { it.x == point.x && it.y == point.y } == true) sofar else sofar + point }
            val exact = PdfExactInk.exact(rounded, drawn)
            assertNotNull(exact)
            assertEquals(stroke.points.size, exact!!.size)
            exact.zip(stroke.points).forEach { (has, want) -> assertTrue(abs(has.x - want.x) <= .55 && abs(has.y - want.y) <= .55) }
        }
        assertNull(PdfExactInk.exact(List(40) { Point(it * 9f, 10f * (it % 2), it == 0) }, drawn))
        assertNull(PdfExactInk.exact(emptyList(), drawn))
    }
}
