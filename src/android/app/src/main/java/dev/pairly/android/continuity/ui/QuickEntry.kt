package dev.pairly.android.continuity.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.pairly.android.continuity.handoff.ContentLinks
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.handoff.KnownApps
import dev.pairly.android.continuity.handoff.MediaSessions
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.Activity as ContinuityActivity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.HandoffDeliverPayload
import dev.pairly.android.continuity.protocol.MessageTypes
import dev.pairly.android.continuity.protocol.Playback
import dev.pairly.android.continuity.protocol.Wire

/** Quick Settings tile: tap sends what's playing to the PC; long-press opens Continuity. */
class SendToPcTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (dev.pairly.android.continuity.sharing(this@SendToPcTileService)) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = if (dev.pairly.android.continuity.sharing(this@SendToPcTileService)) HandoffEngine.local.value.firstOrNull()?.title ?: "Nothing playing" else "Not connected"
            updateTile()
        }
    }

    override fun onClick() {
        if (!dev.pairly.android.continuity.sharing(this@SendToPcTileService)) return
        HandoffEngine.sendTo()
        qsTile?.apply {
            if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = "Sent"
            updateTile()
        }
    }
}

/**
 * "Continue on PC" in the share sheet. A shared link is exact where a media session's title is
 * not, so a YouTube share combined with the live position from the app's session gives an exact
 * handoff.
 */
class ShareToPcActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)
        val url = text?.let { Regex("https?://\\S+").find(it)?.value }
        if (url == null || url.length > 8192 || !dev.pairly.android.continuity.sharing(this)) {
            Toast.makeText(this, if (url == null) "Choose a web link to continue." else "Not connected to your PC.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // ACTION_SEND can also come directly from another app. Confirm before pausing or opening anything.
        android.app.AlertDialog.Builder(this)
            .setTitle(dev.pairly.android.R.string.continue_send)
            .setMessage(url)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(dev.pairly.android.R.string.continue_send) { _, _ ->
                if (dev.pairly.android.continuity.sharing(this)) sendLink(url) else finish()
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun sendLink(url: String) {
        // The share sheet hides who shared, so the app is inferred from the link itself.
        // Any build of it: ReVanced shares YouTube links too.
        val sourceApp = when {
            url.contains("music.youtube.com") -> KnownApps.fromProvider("youtubemusic")
            ContentLinks.youTubeVideoId(url) != null -> KnownApps.fromProvider("youtube")
            ContentLinks.twitchUrl(url) != null -> KnownApps.fromProvider("twitch")
            url.contains("spotify") -> KnownApps.fromProvider("spotify")
            else -> null
        }
        val session = sourceApp?.let { MediaSessions.controllerForApp(it) }
        val sourcePackage = session?.packageName ?: sourceApp?.androidPackage
        val position = session?.playbackState?.let { state -> with(MediaSessions) { state.currentPosition() } } ?: 0L
        val duration = session?.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        session?.transportControls?.pause()

        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: session?.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: url
        val activity = ContinuityActivity(
            id = "share:${Wire.newId()}",
            deviceId = Link.deviceId,
            kind = if (session != null) ActivityKind.WebMedia else ActivityKind.WebPage,
            title = title,
            app = ActivityApp(sourcePackage?.let { MediaSessions.appName(this, it) } ?: "Share", sourcePackage ?: "share"),
            updatedAt = Wire.time(),
            url = if (ContentLinks.youTubeVideoId(url) != null) ContentLinks.withYouTubeTime(url, position) else url,
            playback = session?.let { Playback(position, duration, playing = false, capturedAt = Wire.time()) }
        )
        HandoffEngine.send(activity)
        Toast.makeText(this, "Continuing on your PC", Toast.LENGTH_SHORT).show()
        finish()
    }
}

/**
 * Quick Settings tile: tap continues the PC's activity here, the way the three-finger swipe down
 * does, on any phone and without Shizuku. It names what the PC is doing.
 */
class GetFromPcTileService : TileService() {
    override fun onStartListening() {
        val activity = Link.peers.value.firstOrNull { it.kind == "pc" }?.activities?.firstOrNull()
        qsTile?.apply {
            state = if (dev.pairly.android.continuity.sharing(this@GetFromPcTileService) && activity != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = when {
                !dev.pairly.android.continuity.sharing(this@GetFromPcTileService) -> "Not connected"
                activity == null -> "Nothing on your PC"
                else -> activity.title
            }
            updateTile()
        }
    }

    override fun onClick() {
        if (!dev.pairly.android.continuity.sharing(this@GetFromPcTileService)) return
        // Through an activity of Continuity's: the shade closes, and Android lets the app open from the front.
        val intent = Intent(this, PullFromPcActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, intent,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}

/** Invisible: continues the PC's activity here, then gets out of the way. */
class PullFromPcActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HandoffEngine.pullFromPc()
        finish()
    }
}
