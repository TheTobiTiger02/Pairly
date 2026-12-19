package dev.pairly.android.continuity.player

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.os.Build
import android.util.Base64
import android.widget.ImageView
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

private data class Span(val start: Int, val end: Int, val key: String)

private fun spans(row: JSONObject): List<Span> = buildList {
    val body = row.getString("body")
    for (part in row.optString("native").split(',')) {
        val fields = part.split(':', limit = 3)
        if (fields.size != 3) continue
        val start = fields[0].toIntOrNull() ?: continue
        val length = fields[1].toIntOrNull() ?: continue
        if (start in body.indices && length in 1..body.length - start)
            add(Span(start, start + length, "t:" + fields[2]))
    }
    val keys = row.optJSONArray("icons") ?: return@buildList
    val byCode = (0 until keys.length()).map(keys::getString).associateBy { it.drop(2) }
    if (byCode.isNotEmpty()) Regex("""\S+""").findAll(body).forEach { match ->
        byCode[match.value]?.let { add(Span(match.range.first, match.range.last + 1, it)) }
    }
}.sortedBy { it.start }

private fun badges(row: JSONObject) = row.optString("badges").split(',').filter { it.startsWith("b:") }.take(4)

@Composable
internal fun rememberArt(lines: List<JSONObject>, mode: String, showBadges: Boolean,
    request: suspend (JSONObject) -> JSONObject): Map<String, ByteArray> {
    val icons = remember { mutableStateMapOf<String, ByteArray>() }
    LaunchedEffect(lines, mode, showBadges) {
        val keys = lines.flatMap { row ->
            (if (showBadges) badges(row) else emptyList()) +
                (if (mode != "Text") spans(row).map { it.key } else emptyList())
        }.distinct().take(100)
        icons.keys.toList().filterNot(keys::contains).forEach(icons::remove)
        for (batch in keys.filterNot(icons::containsKey).chunked(20)) {
            val art = runCatching { request(JSONObject().put("keys", JSONArray(batch))).getJSONObject("images") }.getOrNull() ?: break
            for (key in batch) if (art.has(key)) {
                icons[key] = withContext(Dispatchers.Default) { Base64.decode(art.getString(key), Base64.DEFAULT) }
            }
        }
    }
    return icons
}

@Composable
internal fun ChatBody(row: JSONObject, icons: Map<String, ByteArray>, mode: String, showBadges: Boolean, modifier: Modifier) {
    val body = row.getString("body")
    val inline = mutableMapOf<String, InlineTextContent>()
    fun available(key: String): Boolean {
        val bytes = icons[key] ?: return false
        inline[key] = InlineTextContent(Placeholder(23.sp, 21.sp, PlaceholderVerticalAlign.TextCenter)) {
            key(bytes, mode) {
                AndroidView(factory = { context ->
                    ImageView(context).apply {
                        contentDescription = key.drop(2)
                        if (Build.VERSION.SDK_INT >= 28) runCatching {
                            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                            val icon = ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                                require(info.size.width in 1..1024 && info.size.height in 1..1024)
                                decoder.setTargetSize(64, 64)
                            }
                            setImageDrawable(icon)
                            if (mode == "Animated") (icon as? Animatable)?.start()
                        } else setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    }
                }, onReset = null, onRelease = { (it.drawable as? Animatable)?.stop() })
            }
        }
        return true
    }
    val pieces = remember(row) { spans(row) }
    val value = buildAnnotatedString {
        if (showBadges) badges(row).forEach { if (available(it)) appendInlineContent(it, it) }
        var cursor = 0
        if (mode != "Text") for (span in pieces) {
            if (span.start < cursor || !available(span.key)) continue
            append(body.substring(cursor, span.start))
            appendInlineContent(span.key, body.substring(span.start, span.end))
            cursor = span.end
        }
        append(body.substring(cursor))
    }
    Text(value, modifier, style = MaterialTheme.typography.bodyMedium, inlineContent = inline)
}
