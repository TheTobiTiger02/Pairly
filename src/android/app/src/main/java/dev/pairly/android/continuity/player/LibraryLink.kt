package dev.pairly.android.continuity.player

import android.content.Intent
import dev.pairly.android.continuity.protocol.Activity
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

internal data class PlayerCatalog(val name: String, val appId: String, val current: String, val title: String, val session: String) {
    fun matches(activity: Activity) = activity.playback != null && appId.isNotBlank() &&
        activity.app.id.equals(appId, ignoreCase = true) && session.isNotBlank() &&
        title.isNotBlank() && title == activity.title && current.isNotBlank()

    companion object {
        fun read(data: JSONObject): PlayerCatalog {
            val current = data.optString("current")
            val videos = data.getJSONArray("videos")
            val active = (0 until videos.length()).map { videos.getJSONObject(it) }.singleOrNull { it.optString("id") == current }
            return PlayerCatalog(data.getString("name"), data.optString("appId"), current,
                active?.optString("title").orEmpty(), data.optString("session"))
        }
    }
}

@Composable
internal fun rememberPlayerCatalog(host: String, titles: List<String>): PlayerCatalog? {
    var catalog by remember(host) { mutableStateOf<PlayerCatalog?>(null) }
    LaunchedEffect(host, titles) {
        while (isActive) {
            catalog = runCatching { PlayerCatalog.read(LibraryLink.ask(host, "catalog")) }.getOrNull()
            delay(15000)
        }
    }
    return catalog
}

@Composable
internal fun LibraryEntry(name: String) {
    val context = LocalContext.current
    if (name.isNotBlank()) OutlinedButton(onClick = {
        context.startActivity(Intent(context, LibraryActivity::class.java).putExtra("host", Link.hostId))
    }) { Text(name) }
}
