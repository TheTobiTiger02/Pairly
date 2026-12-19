package dev.pairly.android.continuity.player

import android.content.Intent
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.Wire
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.json.JSONObject

internal object LibraryLink {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()

    fun clear() {
        pending.values.forEach { it.completeExceptionally(IllegalStateException("PC disconnected")) }
        pending.clear()
    }

    fun receive(payload: JsonObject) {
        val id = payload["request"]?.jsonPrimitive?.content ?: return
        val reply = payload["reply"] as? JsonObject ?: return
        pending.remove(id)?.complete(reply)
    }

    suspend fun ask(host: String, action: String, vod: String = "", data: JSONObject = JSONObject()): JSONObject {
        check(Link.isReady && host == Link.hostId && ContinuitySession.grants and Access.LIBRARY != 0) { "Player unavailable" }
        val payload = Wire.json.parseToJsonElement(data.put("action", action).put("vod", vod).toString())
        val wire = Wire.encode("player.request", Link.deviceId, payload)
        val id = Wire.decode(wire).id
        val wait = CompletableDeferred<JsonObject>()
        pending[id] = wait
        try {
            check(Link.sendRaw(wire)) { "PC disconnected" }
            val result = withTimeoutOrNull(20000) { wait.await() } ?: error("Player timed out")
            check(host == Link.hostId && ContinuitySession.grants and Access.LIBRARY != 0) { "Access ended" }
            return withContext(Dispatchers.Default) {
                val json = JSONObject(result.toString())
                if (json.has("error")) error(json.getString("error"))
                json
            }
        } finally { pending.remove(id) }
    }
}

@Composable
internal fun LibraryEntry() {
    val context = LocalContext.current
    val host = Link.hostId
    var name by remember(host) { mutableStateOf("") }
    LaunchedEffect(host) {
        while (isActive) {
            name = runCatching { LibraryLink.ask(host, "catalog").getString("name") }.getOrDefault("")
            delay(15000)
        }
    }
    if (name.isNotBlank()) OutlinedButton(onClick = {
        context.startActivity(Intent(context, LibraryActivity::class.java).putExtra("host", host))
    }) { Text(name) }
}
