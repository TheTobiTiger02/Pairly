package dev.pairly.android.continuity

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.pairly.android.continuity.apps.AppCatalog
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.handoff.MediaSessions
import dev.pairly.android.continuity.link.*
import dev.pairly.android.continuity.link.WakeRelay
import dev.pairly.android.continuity.protocol.*
import dev.pairly.android.continuity.protocol.Wire.read
import dev.pairly.android.continuity.remote.PcRemote
import dev.pairly.android.continuity.stream.MediaChannel
import dev.pairly.android.continuity.ui.ContinuityNotifications
import dev.pairly.android.network.PairlyConnection
import dev.pairly.android.protocol.ProtocolJson
import kotlinx.serialization.json.*
import org.json.JSONObject

fun options(context: Context) = context.getSharedPreferences("continuity_features", Context.MODE_PRIVATE)
fun enabled(context: Context, key: String) = options(context).getBoolean(key, false)

/** Counts changes to the switches, so screens that show one follow it wherever it was changed. */
var optionChanges by androidx.compose.runtime.mutableIntStateOf(0)
    private set

fun setOption(context: Context, key: String, on: Boolean) {
    options(context).edit().putBoolean(key, on).apply()
    optionChanges++
    if (key == "ready" && !on) dev.pairly.android.features.mirror.MirrorProjectionService.clearIdle(context)
    if (key in setOf("browser", "chat", "maps")) dev.pairly.android.continuity.handoff.BrowserPages.clear()
    continuityRefresh(context)
}
fun continuityRefresh(context: Context) = ContinuitySession.refresh(context.applicationContext)

fun sharing(ctx: Context) = Link.isReady && ContinuitySession.grants and Access.HANDOFF != 0 && enabled(ctx, "handoff")
fun readingPages(ctx: Context) = sharing(ctx) && listOf("browser", "maps", "chat").any { enabled(ctx, it) }

// Shared wire values with Pairly.Continuity.Access.
internal object Access {
    const val HANDOFF = 1
    const val REMOTE = 2
    const val STREAM = 4
    const val AUDIO = 8
    const val FOLDERS = 16
    const val WAKE = 32
    const val HOTSPOT = 64
    const val POWER = 128
    const val HISTORY = 256
    const val DESKTOP = 512
    const val LIBRARY = 1024
    // 4096 was the sign-in over Remote Desktop; older PCs may still send it.
    const val MEDIA_CHANNEL = REMOTE or STREAM or AUDIO
    const val REMOTE_PANEL = REMOTE or AUDIO or POWER
}

object ContinuitySession {
    private fun refreshAccessibility() {
        dev.pairly.android.features.control.PairlyAccessibilityService.instance?.refreshEvents()
    }

    private val main = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var secret = ""
    var grants by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    fun connect(ctx: Context, id: String, host: String, address: String, pin: String, trustKey: String) {
        stop()
        context = ctx.applicationContext
        secret = trustKey
        LinkDiagnostics.init(ctx)
        LinkDiagnostics.record("session.ready")
        val prefs = options(ctx)
        if (prefs.getString("wakeHost", null) != pin) {
            WakeRelay.forget(ctx)
            prefs.edit().putString("wakeHost", pin).apply()
        }
        Link.deviceId = id
        Link.hostId = host
        Link.pcAddress = address
        Link.pcFingerprint = pin
        Link.client = { json -> PairlyConnection.isConnected && PairlyConnection.send(ProtocolJson.envelope("continuity.v1", id, JSONObject(json))) }
        Link.sendRaw(Wire.encode("hello", id, buildJsonObject { put("handoff", enabled(ctx, "handoff")) }))
        dev.pairly.android.continuity.link.UpSnap.onHost(ctx, host)
        dev.pairly.android.continuity.link.PcHelper.onHost(ctx, host, address)
        dev.pairly.android.continuity.remote.PcPower.onConnected(ctx.applicationContext)
    }

    fun refresh(ctx: Context) {
        if (context == null) return
        dev.pairly.android.features.shizuku.ShizukuHelper.syncSwipes(ctx)
        val handoff = grants and Access.HANDOFF != 0 && enabled(ctx, "handoff")
        Link.setStatus(LinkStatus(if (grants != 0) LinkPhase.Ready else LinkPhase.NotAllowed))
        Link.send("participation", buildJsonObject { put("handoff", enabled(ctx, "handoff")) })
        refreshAccessibility()
        if (handoff) {
            HandoffEngine.start(ctx)
            MediaSessions.start(ctx)
            HandoffEngine.onReady()
            AppCatalog.publish(ctx)
            PcRemote.start(ctx)
        } else {
            HandoffEngine.stop()
            MediaSessions.stop()
            PcRemote.stop()
            Link.setPeers(emptyList())
            ContinuityNotifications.clear(ctx)
        }
        if (handoff && ContinuitySettings.nearby(ctx)) {
            NearbyBeacon.start(ctx, secret)
            StepWatch.start(ctx)
        } else { NearbyBeacon.stop(); StepWatch.stop() }
        val relay = grants and Access.WAKE != 0 && ContinuitySettings.wakeRelay(ctx)
        if (relay) WakeRelay.start(ctx) else WakeRelay.stop()
        val screen = ctx.resources.displayMetrics
        Link.send(MessageTypes.DEVICE_INFO, DeviceInfoPayload(Build.MODEL, Build.MODEL,
            screenWidth = screen.widthPixels, screenHeight = screen.heightPixels,
            audioCodecs = dev.pairly.android.continuity.stream.OpusAudio.decodable,
            wakeRelay = if (relay) WakeRelay.addresses() else null, documents = true))
        if (grants and Access.MEDIA_CHANNEL != 0 && !MediaChannel.isOpen) Link.send(MessageTypes.MEDIA_CHANNEL, JsonObject(emptyMap()))
        else if (grants and Access.MEDIA_CHANNEL == 0) MediaChannel.close()
    }

    fun receive(json: String) {
        val ctx = context ?: return
        val msg = Wire.decode(json)
        if (msg.v != Wire.VERSION || msg.deviceId != Link.hostId) return
        when (msg.type) {
            "access" -> {
                grants = msg.payload.jsonObject.getValue("grants").jsonPrimitive.int
                options(ctx).edit().putString("discovery/${Link.hostId}",
                    msg.payload.jsonObject["coordinator"]?.jsonPrimitive?.contentOrNull).apply()
                if (grants and Access.LIBRARY == 0) dev.pairly.android.continuity.player.LibraryLink.clear()
                if (grants and Access.HISTORY == 0) HandoffEngine.onTimeline(TimelinePayload(emptyList()))
                if (grants and Access.AUDIO == 0) dev.pairly.android.continuity.mirror.SoundService.stop(ctx)
                if (grants and Access.FOLDERS == 0) dev.pairly.android.continuity.transfer.PcFiles.clear()
                if (grants and Access.WAKE == 0) WakeRelay.forget(ctx)
                dev.pairly.android.continuity.remote.PcControl.clear()
                refresh(ctx)
                dev.pairly.android.continuity.documents.Documents.onAccess(ctx, msg.payload.jsonObject)
            }
            MessageTypes.HOST_ENDPOINTS -> if (grants and Access.WAKE != 0) {
                val data = msg.read<HostEndpointsPayload>()
                data.wake?.let { WakeOnLan.remember(ctx, it) }
                WakeRelay.remember(ctx, data.wakeKey, data.wakeRelays)
            }
            MessageTypes.MEDIA_CHANNEL -> if (grants and Access.MEDIA_CHANNEL != 0) {
                MediaChannel.open(Link.pcAddress, Link.pcFingerprint, msg.read()) {
                    main.postDelayed({
                        if (Link.isReady && grants and Access.MEDIA_CHANNEL != 0) Link.send(MessageTypes.MEDIA_CHANNEL, JsonObject(emptyMap()))
                    }, 1000)
                }
            }
            MessageTypes.DEVICE_SOUND -> if (grants and Access.AUDIO != 0 && Build.VERSION.SDK_INT >= 29) {
                val on = msg.read<DeviceSoundPayload>().on
                val host = Link.hostId
                main.post {
                    if (context == null || Link.hostId != host || grants and Access.AUDIO == 0) return@post
                    val service = dev.pairly.android.continuity.mirror.SoundService
                    if (!on) service.stop(ctx)
                    else if (!service.active.value) service.start(ctx)
                }
            }
            "player.reply" -> if (grants and Access.LIBRARY != 0)
                dev.pairly.android.continuity.player.LibraryLink.receive(msg.payload.jsonObject)
            "pc.views" -> if (grants and Access.REMOTE != 0)
                dev.pairly.android.continuity.remote.RemoteViews.receive(msg.read<dev.pairly.android.continuity.remote.RemoteViews.Reply>())
            "pc.view.preview" -> if (grants and Access.REMOTE != 0)
                dev.pairly.android.continuity.remote.RemoteViews.receive(msg.read<dev.pairly.android.continuity.remote.RemoteViews.Preview>())
            MessageTypes.PC_STATE -> dev.pairly.android.continuity.remote.PcControl.onState(msg.read())
            MessageTypes.FOLDER_LISTING -> if (grants and Access.FOLDERS != 0) dev.pairly.android.continuity.transfer.PcFiles.onListing(msg.read())
            MessageTypes.FILE_OFFER -> if (grants and Access.FOLDERS != 0) dev.pairly.android.continuity.transfer.FileTransfers.onOffer(ctx, msg.read())
            MessageTypes.HOTSPOT_OPEN -> if (grants and Access.HOTSPOT != 0 && enabled(ctx, "hotspot")) dev.pairly.android.continuity.telephony.Hotspot.open(ctx)
            else -> if (enabled(ctx, "handoff") && grants and Access.HANDOFF != 0) when (msg.type) {
                "document.recents", "document.ticket", "document.version.list", "document.settled", "document.changed" ->
                    dev.pairly.android.continuity.documents.Documents.receive(ctx, msg)
                MessageTypes.PEERS -> {
                    Link.setPeers(msg.read<PeersPayload>().peers)
                    ContinuityNotifications.updateLink(ctx)
                }
                MessageTypes.TIMELINE -> if (grants and Access.HISTORY != 0) HandoffEngine.onTimeline(msg.read())
                MessageTypes.PROXIMITY -> HandoffEngine.onProximity(ctx, msg.read<ProximityPayload>().near)
                else -> HandoffEngine.onMessage(msg)
            }
        }
    }

    fun stop() {
        val app = context ?: return
        context = null
        secret = ""
        dev.pairly.android.continuity.remote.PcPower.onLost(app)
        dev.pairly.android.continuity.player.LibraryLink.clear()
        dev.pairly.android.continuity.remote.RemoteViews.clear()
        grants = 0
        dev.pairly.android.features.shizuku.ShizukuHelper.syncSwipes(app)
        dev.pairly.android.continuity.mirror.SoundService.stop(app)
        Link.client = null
        Link.setStatus(LinkStatus(LinkPhase.Offline))
        Link.setPeers(emptyList())
        MediaChannel.close()
        dev.pairly.android.continuity.remote.PcControl.clear()
        dev.pairly.android.continuity.transfer.PcFiles.clear()
        HandoffEngine.stop()
        PcRemote.stop()
        MediaSessions.stop()
        NearbyBeacon.stop()
        StepWatch.stop()
        refreshAccessibility()
        ContinuityNotifications.clear(app)
        LinkDiagnostics.record("drop.session")
    }
}
