package dev.pairly.android.continuity.remote

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.StreamOffer
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.continuity.stream.StreamViewerActivity
import kotlinx.serialization.Serializable
import java.lang.ref.WeakReference

internal object RemoteViews {
    @Serializable data class Target(val key: String, val name: String, val running: Boolean) {
        override fun toString() = if (running) "●  $name" else name
    }
    @Serializable data class Reply(val requestId: String, val desktop: Boolean = false,
        val targets: List<Target> = emptyList(), val offer: StreamOffer? = null,
        val profile: String = "", val error: String? = null,
        val pin: String? = null, val machine: String = "")
    private val main = Handler(Looper.getMainLooper())
    private var pending = ""
    private var owner = WeakReference<Activity>(null)

    fun choose(activity: Activity) = request(activity, "list")

    private fun request(activity: Activity, target: String) {
        val id = Wire.newId()
        owner = WeakReference(activity)
        pending = id
        Link.send("pc.view", mapOf("requestId" to id, "target" to target))
        main.postDelayed({
            if (pending == id) {
                owner.get()?.let { Toast.makeText(it, "PC unavailable. Check the connection and update Pairly.", Toast.LENGTH_LONG).show() }
                pending = ""
                owner.clear()
            }
        }, 12000)
    }

    fun clear() { main.post { pending = ""; owner.clear() } }

    fun receive(reply: Reply) {
        main.post {
            if (reply.requestId != pending) {
                reply.offer?.let { Link.send("stream.control", mapOf("sessionId" to it.sessionId, "action" to "stop")) }
                return@post
            }
            pending = ""
            val activity = owner.get()
            owner.clear()
            if (activity == null || activity.isFinishing || activity.isDestroyed || !activity.window.decorView.isShown) {
                reply.offer?.let { Link.send("stream.control", mapOf("sessionId" to it.sessionId, "action" to "stop")) }
                return@post
            }
            if (reply.pin != null) {
                WindowsSession.prompt(activity, reply.machine, reply.pin)
                return@post
            }
            if (reply.error != null) {
                Toast.makeText(activity, reply.error, Toast.LENGTH_LONG).show()
                return@post
            }
            reply.offer?.let {
                activity.startActivity(StreamViewerActivity.intent(activity, it.sessionId, Link.hostId, null,
                    width = it.width, height = it.height).putExtra("viewProfile", reply.profile).putExtra("viewTitle", it.title))
                return@post
            }
            val entries = buildList {
                if (reply.desktop) add(Target("desktop", "Desktop", true))
                addAll(reply.targets)
            }
            val adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, entries)
            val search = EditText(activity).apply {
                hint = if (java.util.Locale.getDefault().language == "de") "Fenster und Apps suchen" else "Search windows and apps"
                isSingleLine = true
                doAfterTextChanged { adapter.filter.filter(it.toString()) }
            }
            AlertDialog.Builder(activity).setCustomTitle(search)
                .setAdapter(adapter) { _, i -> adapter.getItem(i)?.let { request(activity, it.key) } }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }
}
