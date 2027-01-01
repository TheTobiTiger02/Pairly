package dev.pairly.android.continuity.documents

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/**
 * Android's PDF library puts every point of a stroke on whole points of the page (1/72 inch), which
 * makes handwriting angular. This replaces the strokes it just wrote with the exact ones, as an
 * update at the end of the file, the way PDF provides for. Whatever does not look as expected stays
 * as the library wrote it.
 */
object PdfExactInk {
    /** [x] and [y] from the top left of the page as it is shown. */
    class Point(val x: Float, val y: Float, val starts: Boolean)

    class Stroke(val page: Int, val width: Float, val points: List<Point>)

    /** The line width a stroke is written with, to find it again. The strokes are filled outlines, so nothing shows it. */
    fun mark(index: Int) = FIRST_MARK + index

    /** Half a point from rounding, and as much from not knowing exactly where the stroke lies. */
    private const val NEAR = 1.05
    private const val FIRST_MARK = 50_000
    private const val MAX_UPDATES = 100
    private const val MAX_OBJECT = 16 * 1024 * 1024

    private class Found(val number: Int, val dictionary: String, val before: String, val after: String, val points: List<DoubleArray>, val stroke: Stroke)

    /** Returns how many of [strokes], listed by their mark, are exact now. */
    fun refine(file: File, strokes: List<Stroke>): Int {
        if (strokes.isEmpty()) return 0
        RandomAccessFile(file, "rw").use { pdf ->
            val table = Table.read(pdf) ?: return 0
            val found = ArrayList<Found>()
            // All of them: the library leaves earlier copies of a stroke behind, and only some page's list tells which one counts.
            for ((number, offset) in table.offsets) find(pdf, number, offset, strokes)?.let(found::add)
            val exact = found.groupBy { it.stroke.page }.values.flatMap { page ->
                val turn = Turn.entries.minBy { turn -> page.sumOf { turn.spread(it) } }
                page.filter { turn.spread(it) <= 1.5 }.map { it to turn }
            }
            if (exact.isEmpty()) return 0
            append(pdf, table, exact)
            return exact.map { it.first.stroke }.distinct().size
        }
    }

    /** A stroke as the file holds it, in the file's own coordinates. */
    class Drawn(val points: List<DoubleArray>, val starts: List<Boolean>) {
        val wide = points.maxOf { it[0] } - points.minOf { it[0] }
        val high = points.maxOf { it[1] } - points.minOf { it[1] }
    }

    /** The exact strokes of a file [refine] has been through; empty when another program has rewritten it in its own way. */
    fun read(file: File): List<Drawn> = RandomAccessFile(file, "r").use { pdf ->
        val table = Table.read(pdf, updates = true) ?: return emptyList()
        table.offsets.mapNotNull { (number, offset) ->
            val path = PATH.findAll(form(pdf, number, offset)?.second ?: return@mapNotNull null).toList()
            if (path.none { '.' in it.groupValues[1] || '.' in it.groupValues[2] }) return@mapNotNull null
            Drawn(path.map { doubleArrayOf(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }, path.map { it.groupValues[3] == "m" })
        }
    }

    /**
     * Android rounds the points when reading as well, and leaves out those that fall on the one before.
     * Finds the stroke among [drawn] that [rounded] comes from, and returns its exact points on the page.
     */
    fun exact(rounded: List<Point>, drawn: List<Drawn>): List<Point>? {
        if (rounded.isEmpty()) return null
        val wide = rounded.maxOf { it.x } - rounded.minOf { it.x }
        val high = rounded.maxOf { it.y } - rounded.minOf { it.y }
        fun fits(one: Double, other: Double) = abs(one - wide) <= 1.05 && abs(other - high) <= 1.05
        for (stroke in drawn) {
            if (!fits(stroke.wide, stroke.high) && !fits(stroke.high, stroke.wide)) continue
            if (stroke.points.size < rounded.size || stroke.starts.count { it } != rounded.count { it.starts }) continue
            for (turn in Turn.entries) turn.fit(rounded, stroke)?.let { return it }
        }
        return null
    }

    private class Table(val offsets: Map<Int, Long>, val trailer: String, val start: Long) {
        companion object {
            /** Only the plain kind, which the library writes; anything else, such as an encrypted file, is left alone. */
            fun read(pdf: RandomAccessFile, updates: Boolean = false): Table? {
                val tail = text(pdf, maxOf(0, pdf.length() - 2048), 2048)
                val start = Regex("startxref\\s+(\\d+)\\s+%%EOF").findAll(tail).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: return null
                val offsets = HashMap<Int, Long>()
                var at = start
                var newest: String? = null
                repeat(MAX_UPDATES) {
                    val trailer = section(pdf, at, offsets) ?: return null
                    if (newest == null) newest = trailer
                    val previous = Regex("/Prev\\s+(\\d+)").find(trailer) ?: return Table(offsets, newest!!, start)
                    if (!updates) return null
                    at = previous.groupValues[1].toLongOrNull() ?: return null
                }
                return null
            }

            /** Adds what is not in [offsets] yet, as the newest entry counts, and returns the trailer. */
            private fun section(pdf: RandomAccessFile, start: Long, offsets: HashMap<Int, Long>): String? {
                if (start >= pdf.length()) return null
                val table = text(pdf, start, minOf(pdf.length() - start, MAX_OBJECT.toLong()).toInt())
                val trailerAt = table.indexOf("trailer").takeIf { it > 0 && table.startsWith("xref") } ?: return null
                val trailer = table.substring(trailerAt + 7, table.indexOf("startxref", trailerAt).takeIf { it > 0 } ?: return null).trim()
                if ("/Encrypt" in trailer || "/XRefStm" in trailer || !trailer.startsWith("<<") || !trailer.endsWith(">>")) return null
                val parts = table.substring(4, trailerAt).split(Regex("\\s+")).filter { it.isNotEmpty() }
                var at = 0
                while (at + 1 < parts.size) {
                    val first = parts[at].toIntOrNull() ?: return null
                    val count = parts[at + 1].toIntOrNull() ?: return null
                    at += 2
                    if (count < 0 || count > (parts.size - at) / 3) return null
                    for (index in 0 until count) {
                        if (parts[at + 2] == "n") { val offset = parts[at].toLongOrNull() ?: return null; offsets.putIfAbsent(first + index, offset) }
                        at += 3
                    }
                }
                return trailer
            }
        }
    }

    /** The dictionary and the drawing commands of a form, the kind of object a note is drawn with. */
    private fun form(pdf: RandomAccessFile, number: Int, offset: Long): Pair<String, String>? {
        if (offset >= pdf.length()) return null
        val head = text(pdf, offset, 2048)
        val opening = Regex("^(\\d+) 0 obj\\s*(<<.*?>>)\\s*stream(\r\n|\n)", RegexOption.DOT_MATCHES_ALL).find(head) ?: return null
        val dictionary = opening.groupValues[2]
        if (opening.groupValues[1].toIntOrNull() != number || !Regex("/Subtype\\s*/Form").containsMatchIn(dictionary)) return null
        val length = Regex("/Length (\\d+)(?! \\d+ R)").find(dictionary)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..MAX_OBJECT } ?: return null
        val from = offset + opening.range.last + 1
        if (from + length > pdf.length()) return null
        val raw = ByteArray(length)
        pdf.seek(from)
        pdf.readFully(raw)
        val content = when {
            Regex("/Filter\\s*/FlateDecode").containsMatchIn(dictionary) -> runCatching { InflaterInputStream(ByteArrayInputStream(raw)).readBytes() }.getOrNull() ?: return null
            "/Filter" in dictionary -> return null
            else -> raw
        }
        return dictionary to content.toString(Charsets.ISO_8859_1)
    }

    private fun find(pdf: RandomAccessFile, number: Int, offset: Long, strokes: List<Stroke>): Found? {
        val (dictionary, content) = form(pdf, number, offset) ?: return null
        val mark = Regex("(?<= )(\\d+) w ").find(content) ?: return null
        val stroke = strokes.getOrNull((mark.groupValues[1].toIntOrNull() ?: return null) - FIRST_MARK) ?: return null
        val path = PATH.findAll(content, mark.range.last).toList()
        val points = path.map { doubleArrayOf(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
        if (points.size != stroke.points.size || path.indices.any { (path[it].groupValues[3] == "m") != stroke.points[it].starts }) return null
        val before = content.substring(0, mark.range.first) + number(stroke.width.toDouble()) + " w " + content.substring(mark.range.last + 1, path.first().range.first)
        return Found(number, dictionary, before, content.substring(path.last().range.last + 1), points, stroke)
    }

    private val PATH = Regex("(-?[\\d.]+) (-?[\\d.]+) ([ml])(?=\\s)")

    /** How the page lies in the file. Cropped pages only move it, which the points themselves show. */
    private enum class Turn(val x: (Double, Double) -> Double, val y: (Double, Double) -> Double) {
        None({ x, _ -> x }, { _, y -> -y }), Right({ _, y -> y }, { x, _ -> x }), Over({ x, _ -> -x }, { _, y -> y }), Left({ _, y -> -y }, { x, _ -> -x });

        private inline fun shifts(found: Found, run: (Double, Double) -> Unit) = found.points.forEachIndexed { index, written ->
            val (x, y) = found.stroke.points[index].let { it.x.toInt().toDouble() to it.y.toInt().toDouble() }
            run(written[0] - x(x, y), written[1] - y(x, y))
        }

        /** How far the written points are from the exact ones after the best move; next to nothing for the right turn. */
        fun spread(found: Found): Double {
            var (left, right, low, high) = listOf(Double.MAX_VALUE, -Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE)
            shifts(found) { x, y -> left = minOf(left, x); right = maxOf(right, x); low = minOf(low, y); high = maxOf(high, y) }
            return right - left + high - low
        }

        /** [drawn] on the page, if it runs along [rounded]; the outermost points show where it lies. Each turn is its own way back. */
        fun fit(rounded: List<Point>, drawn: Drawn): List<Point>? {
            val turned = drawn.points.map { (a, b) -> x(a, b) to y(a, b) }
            val right = (rounded.minOf { it.x } + rounded.maxOf { it.x } - turned.minOf { it.first } - turned.maxOf { it.first }) / 2
            val down = (rounded.minOf { it.y } + rounded.maxOf { it.y } - turned.minOf { it.second } - turned.maxOf { it.second }) / 2
            val points = turned.mapIndexed { index, (x, y) -> Point((x + right).toFloat(), (y + down).toFloat(), drawn.starts[index]) }
            // Which of the rounded points the exact ones can have reached so far.
            var reached = setOf(-1)
            for (point in points) {
                reached = reached.flatMapTo(HashSet()) { listOf(it, it + 1) }.filterTo(HashSet()) { at ->
                    rounded.getOrNull(at)?.let { abs(it.x - point.x) <= NEAR && abs(it.y - point.y) <= NEAR } == true
                }
                if (reached.isEmpty()) return null
            }
            return points.takeIf { rounded.lastIndex in reached }
        }

        fun exact(found: Found): List<DoubleArray> {
            var (right, up) = 0.0 to 0.0
            shifts(found) { x, y -> right += x; up += y }
            val count = found.points.size
            return found.stroke.points.map { doubleArrayOf(x(it.x.toDouble(), it.y.toDouble()) + right / count, y(it.x.toDouble(), it.y.toDouble()) + up / count) }
        }
    }

    private fun append(pdf: RandomAccessFile, table: Table, exact: List<Pair<Found, Turn>>) {
        val out = ByteArrayOutputStream()
        val end = pdf.length()
        val offsets = sortedMapOf<Int, Long>()
        fun put(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        put("\r\n")
        for ((found, turn) in exact) {
            val path = StringBuilder(found.before)
            turn.exact(found).forEachIndexed { index, point ->
                if (index > 0) path.append(' ')
                path.append(number(point[0])).append(' ').append(number(point[1])).append(if (found.stroke.points[index].starts) " m" else " l")
            }
            path.append(found.after)
            val packed = ByteArrayOutputStream().also { raw -> DeflaterOutputStream(raw).use { it.write(path.toString().toByteArray(Charsets.ISO_8859_1)) } }.toByteArray()
            offsets[found.number] = end + out.size()
            var dictionary = found.dictionary.replace(Regex("/Length \\d+"), "/Length " + packed.size)
            if ("/Filter" !in dictionary) dictionary = dictionary.replaceFirst("<<", "<</Filter/FlateDecode")
            put("${found.number} 0 obj\r\n$dictionary\r\nstream\r\n")
            out.write(packed)
            put("\r\nendstream\r\nendobj\r\n")
        }
        val start = end + out.size()
        put("xref\r\n")
        offsets.forEach { (number, offset) -> put("$number 1\r\n" + String.format(Locale.ROOT, "%010d 00000 n\r\n", offset)) }
        put("trailer\r\n" + table.trailer.dropLast(2) + "/Prev " + table.start + ">>\r\nstartxref\r\n$start\r\n%%EOF\r\n")
        pdf.seek(end)
        pdf.write(out.toByteArray())
    }

    private fun number(value: Double): String {
        val thousandths = Math.round(value * 1000)
        val digits = abs(thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
        return (if (thousandths < 0) "-" else "") + abs(thousandths / 1000) + if (digits.isEmpty()) "" else ".$digits"
    }

    private fun text(pdf: RandomAccessFile, at: Long, most: Int): String {
        pdf.seek(at)
        val bytes = ByteArray(minOf(most.toLong(), pdf.length() - at).toInt())
        pdf.readFully(bytes)
        return String(bytes, Charsets.ISO_8859_1)
    }
}
