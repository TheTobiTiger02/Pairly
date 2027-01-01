package dev.pairly.android.continuity.remote

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import dev.pairly.android.R
import dev.pairly.android.continuity.link.LinkDiagnostics
import dev.pairly.android.continuity.link.PcHelper
import dev.pairly.android.ui.tr
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/**
 * Straight to Pairly Remote, the service on the PC, for what Windows keeps away from Pairly: questions for administrator rights,
 * programs that have them, Ctrl+Alt+Del. It takes a fingerprint and lasts as long as the picture of the PC is open. From then on
 * everything typed and tapped goes this way, so that nothing changes hands in the middle of a drag.
 */
class DirectControl(
    private val activity: Activity,
    private val scope: CoroutineScope,
    /** On the main thread. */
    private val onChange: () -> Unit,
    /** What Windows shows instead of the desktop, null when that is back. */
    private val onPicture: (Bitmap?) -> Unit
) {
    private var socket: WebSocket? = null
    private var connecting = false
    private var next: (() -> Unit)? = null
    private val waiting = AtomicReference<Bitmap?>()
    private var view: JSONObject? = null

    @Volatile var ready = false
        private set

    /** Asks for the fingerprint unless that was done; [then] runs once the PC listens. */
    fun start(then: () -> Unit = {}) {
        if (ready) { then(); return }
        next = then
        if (connecting) return
        connecting = true
        scope.launch {
            try {
                val key = PcUnlock.key(activity, R.string.direct_prompt_title, R.string.direct_prompt_detail)
                socket = try { PcHelper.control(activity, key, Listener()) } finally { key.fill(0) }
            } catch (e: Exception) {
                connecting = false
                if (e is kotlinx.coroutines.CancellationException) throw e
                PcUnlock.reason(activity, e)?.let(::say)
            }
        }
    }

    /** False when it has to go the usual way. */
    fun input(bytes: ByteArray): Boolean = ready && socket?.send(bytes.toByteString()) == true

    fun keys(combo: String): Boolean = tell(JSONObject().put("type", "keys").put("keys", combo))

    fun secureKeys() = start { tell(JSONObject().put("type", "secure")) }

    /** What the coordinates of everything that follows refer to. */
    fun view(key: String, width: Int, height: Int) {
        view = JSONObject().put("type", "view").put("screen", screenOf(key)).put("width", width).put("height", height)
        if (ready) tell(view!!)
    }

    fun close() {
        ready = false
        socket?.close(1000, null)
        socket = null
        onPicture(null)
    }

    private fun tell(message: JSONObject): Boolean = ready && socket?.send(message.toString()) == true
    private fun say(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = runCatching { JSONObject(text) }.getOrNull() ?: return
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when (message.optString("type")) {
                    "ready" -> {
                        // Closed while it was still connecting.
                        connecting = false
                        ready = true
                        view?.let(::tell)
                        onChange()
                        next?.invoke()
                        next = null
                    }
                    "where" -> if (message.optString("where") == "open") { waiting.set(null); onPicture(null) }
                    "user" -> say(activity.tr(R.string.direct_user))
                    "refused" -> say(activity.tr(R.string.direct_refused))
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val picture = bytes.toByteArray().let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: return
            // Only the newest counts when the phone is slower than the PC.
            if (waiting.getAndSet(picture) == null) activity.runOnUiThread { waiting.getAndSet(null)?.let { if (ready) onPicture(it) } }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            over(webSocket, if (code == KEY_REFUSED) R.string.unlock_again else null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            LinkDiagnostics.record("remote.direct", response?.code?.toString() ?: t.javaClass.simpleName)
            over(webSocket, when (response?.code) {
                null -> if (ready) null else R.string.unlock_unreachable
                404 -> R.string.direct_update
                401 -> R.string.unlock_removed
                429 -> R.string.unlock_blocked
                else -> R.string.unlock_again
            })
        }

        private fun over(which: WebSocket, problem: Int?) = activity.runOnUiThread {
            if (socket !== which && !(socket == null && connecting)) return@runOnUiThread
            socket = null
            ready = false
            connecting = false
            next = null
            waiting.set(null)
            if (activity.isDestroyed) return@runOnUiThread
            problem?.let { say(activity.tr(it)) }
            onPicture(null)
            onChange()
        }
    }

    companion object {
        private const val KEY_REFUSED = 4001

        /** The PC counts its screens with the main one first; -1 is all of them. */
        internal fun screenOf(key: String): Int = if (key == RemoteViews.ALL_SCREENS) -1 else key.substringAfter(':', "0").toIntOrNull() ?: 0
    }
}
