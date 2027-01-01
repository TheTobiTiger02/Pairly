package dev.pairly.android.continuity.remote

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import dev.pairly.android.R
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.StreamOffer
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.continuity.stream.StreamViewerActivity
import dev.pairly.android.ui.tr
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The PC's desktop, open windows and apps, and opening one of them here. Shown by [PcWindowsActivity]. */
internal object RemoteViews {
    @Serializable data class Target(val key: String, val name: String, val running: Boolean, val app: String? = null)
    @Serializable data class Reply(val requestId: String, val desktop: Boolean = false,
        val targets: List<Target> = emptyList(), val offer: StreamOffer? = null,
        val profile: String = "", val error: String? = null,
        val icons: Map<String, String>? = null,
        val locked: Boolean? = null, val screens: List<PcScreens.Wire>? = null, val windows: List<String> = emptyList(), val all: Boolean = false)
    /** A small picture of one window; they follow the list one by one. */
    @Serializable data class Preview(val requestId: String, val key: String, val image: String)

    data class Page(
        val loading: Boolean = false,
        /** The key being opened right now. */
        val opening: String? = null,
        val desktop: Boolean = false,
        val targets: List<Target> = emptyList(),
        val icons: Map<String, Bitmap> = emptyMap(),
        val previews: Map<String, Bitmap> = emptyMap(),
        val error: String? = null
    )

    const val DESKTOP = "desktop"
    /** Every monitor in one picture. */
    const val ALL_SCREENS = "desktop:all"
    private const val TIMEOUT_MS = 12_000L
    private val main = Handler(Looper.getMainLooper())
    private val pageFlow = MutableStateFlow(Page())
    val page: StateFlow<Page> = pageFlow.asStateFlow()
    @Volatile private var pending = ""
    @Volatile private var listed = ""
    private var owner = WeakReference<Activity>(null)

    /** Opens the page to pick from (or brings it back and loads it again). */
    fun choose(activity: Activity) =
        activity.startActivity(Intent(activity, PcWindowsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))

    fun load(activity: Activity) {
        pageFlow.value = Page(loading = true)
        request(activity, "list")
    }

    fun open(activity: Activity, key: String) {
        if (pageFlow.value.opening != null) return
        pageFlow.update { it.copy(opening = key, error = null) }
        request(activity, key)
    }

    private fun request(activity: Activity, target: String) {
        val id = Wire.newId()
        owner = WeakReference(activity)
        pending = id
        if (target == "list") listed = id
        Link.send("pc.view", buildJsonObject {
            put("requestId", id)
            put("target", target)
            put("previews", true)
        })
        main.postDelayed({
            if (pending != id) return@postDelayed
            pending = ""
            pageFlow.update { it.copy(loading = false, opening = null, error = activity.tr(R.string.views_no_answer)) }
        }, TIMEOUT_MS)
    }

    /** [activity] is gone. A page opened since then keeps what it loads. */
    fun closed(activity: Activity) {
        if (owner.get() === activity) clear()
    }

    fun clear() {
        main.post {
            pending = ""
            listed = ""
            owner.clear()
            pageFlow.value = Page()
        }
    }

    fun receive(reply: Reply) {
        if (reply.screens != null) return PcScreens.receive(reply)
        val icons = reply.icons.orEmpty().mapNotNull { (app, image) -> decode(image)?.let { app to it } }.toMap()
        main.post {
            val activity = owner.get()?.takeUnless { it.isFinishing || it.isDestroyed }
            if (reply.requestId != pending || activity == null) {
                reply.offer?.let { Link.send("stream.control", mapOf("sessionId" to it.sessionId, "action" to "stop")) }
                return@post
            }
            pending = ""
            val offer = reply.offer
            when {
                reply.locked == true -> pageFlow.update { it.copy(loading = false, opening = null, error = activity.tr(R.string.views_locked)) }
                reply.error != null -> pageFlow.update { it.copy(loading = false, opening = null, error = reply.error) }
                offer != null -> {
                    val key = pageFlow.value.opening
                    pageFlow.update { it.copy(opening = null) }
                    activity.startActivity(StreamViewerActivity.intent(activity, offer.sessionId, Link.hostId, null,
                        width = offer.width, height = offer.height).putExtra("viewProfile", reply.profile).putExtra("viewTitle", offer.title)
                        .putExtra("viewKey", key))
                    if (activity is PcWindowsActivity) activity.finish()
                }
                else -> pageFlow.update { it.copy(loading = false, desktop = reply.desktop, targets = reply.targets, icons = icons) }
            }
        }
    }

    fun receive(preview: Preview) {
        if (preview.requestId != listed) return
        val image = decode(preview.image) ?: return
        main.post { if (preview.requestId == listed) pageFlow.update { it.copy(previews = it.previews + (preview.key to image)) } }
    }

    private fun decode(image: String): Bitmap? =
        runCatching { Base64.decode(image, Base64.DEFAULT) }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
}
