package dev.pairly.android.continuity.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.Wire as Envelope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the PC's monitors show, for the Remote tab. Asked for again every few seconds while that is open. */
object PcScreens {
    /** [id] names the picture; [image] is absent when this phone already has it. */
    @Serializable data class Wire(val key: String, val width: Int, val height: Int, val id: String = "", val image: String? = null)

    data class Screen(val key: String, val width: Int, val height: Int, val id: String, val picture: Bitmap?)
    data class Page(val locked: Boolean? = null, val screens: List<Screen> = emptyList(), val selected: String = DESKTOP_KEY,
        /** A few of the programs open there. */
        val windows: List<String> = emptyList(),
        /** The PC can show all of them in one picture. */
        val all: Boolean = false) {
        val shown: Screen? get() = screens.firstOrNull { it.key == selected } ?: screens.firstOrNull()
    }

    private const val DESKTOP_KEY = RemoteViews.DESKTOP
    private val pageFlow = MutableStateFlow(Page())
    val page: StateFlow<Page> = pageFlow.asStateFlow()

    fun ask() {
        val page = pageFlow.value
        Link.send("pc.view", buildJsonObject {
            put("requestId", Envelope.newId())
            put("target", "screens")
            put("selected", page.shown?.key ?: RemoteViews.DESKTOP)
            putJsonArray("have") { page.screens.filter { it.picture != null }.forEach { add(JsonPrimitive(it.id)) } }
        })
    }

    fun select(key: String) {
        pageFlow.update { it.copy(selected = key) }
        ask()
    }

    fun clear() { pageFlow.value = Page() }

    internal fun receive(reply: RemoteViews.Reply) {
        val pictures = reply.screens.orEmpty().associate { it.id to it.image?.let(::decode) }
        pageFlow.update { page ->
            val known = page.screens.associate { it.id to it.picture }
            page.copy(locked = reply.locked, windows = reply.windows, all = reply.all, screens = reply.screens.orEmpty().map { wire ->
                // A picture that can't be taken right now leaves the last one of that monitor.
                val picture = pictures[wire.id] ?: known[wire.id] ?: page.screens.firstOrNull { it.key == wire.key }?.picture
                Screen(wire.key, wire.width, wire.height, wire.id, picture)
            })
        }
    }

    private fun decode(image: String): Bitmap? =
        runCatching { Base64.decode(image, Base64.DEFAULT) }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
}
