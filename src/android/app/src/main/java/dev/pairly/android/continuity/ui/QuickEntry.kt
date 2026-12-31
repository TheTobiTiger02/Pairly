package dev.pairly.android.continuity.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.pairly.android.R
import dev.pairly.android.continuity.handoff.ContentLinks
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.handoff.KnownApps
import dev.pairly.android.continuity.handoff.MediaSessions
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.Activity as ContinuityActivity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.Playback
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.ui.tr

/** Quick Settings tile: tap sends what's playing to the PC; long-press opens Pairly. */
class SendToPcTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (dev.pairly.android.continuity.sharing(this@SendToPcTileService)) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = if (dev.pairly.android.continuity.sharing(this@SendToPcTileService)) HandoffEngine.local.value.firstOrNull()?.title ?: tr(R.string.tile_nothing) else tr(R.string.tile_offline)
            updateTile()
        }
    }

    override fun onClick() {
        if (!dev.pairly.android.continuity.sharing(this@SendToPcTileService)) return
        HandoffEngine.sendTo()
        qsTile?.apply {
            if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = tr(R.string.tile_sent)
            updateTile()
        }
    }
}

/** Opens a shared web link on the PC. */
object SharedLinks {
    fun find(text: String): String? = Regex("https?://\\S+").find(text)?.value?.takeIf { it.length <= 8192 }

    /**
     * A shared link is exact where a media session's title is not, so a YouTube share combined with
     * the live position from the app's session gives an exact handoff.
     */
    fun openOnPc(context: Context, url: String, subject: String?) {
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

        val title = subject ?: session?.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: url
        HandoffEngine.send(ContinuityActivity(
            id = "share:${Wire.newId()}",
            deviceId = Link.deviceId,
            kind = if (session != null) ActivityKind.WebMedia else ActivityKind.WebPage,
            title = title,
            app = ActivityApp(sourcePackage?.let { MediaSessions.appName(context, it) } ?: "Share", sourcePackage ?: "share"),
            updatedAt = Wire.time(),
            url = if (ContentLinks.youTubeVideoId(url) != null) ContentLinks.withYouTubeTime(url, position) else url,
            playback = session?.let { Playback(position, duration, playing = false, capturedAt = Wire.time()) }
        ))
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
                !dev.pairly.android.continuity.sharing(this@GetFromPcTileService) -> tr(R.string.tile_offline)
                activity == null -> tr(R.string.tile_nothing_pc)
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
