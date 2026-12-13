package dev.pairly.android.continuity.handoff

import dev.pairly.android.features.media.MediaSessionRelay
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityContent
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.MediaActions
import dev.pairly.android.continuity.protocol.Playback
import dev.pairly.android.continuity.protocol.Wire
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Every app on the phone that publishes a media session: YouTube, Spotify, Netflix, Chrome playing
 * video. Reading them needs the notification-listener grant; that is also what lets Continuity pause,
 * play and seek them.
 */
object MediaSessions {
    private const val TAG = "ContinuityMedia"
    private var appContext: Context? = null

    fun start(context: Context) { appContext = context.applicationContext }

    fun stop() { appContext = null }

    /** Activities for every session with something in it, playing first. Main thread. */
    fun activities(deviceId: String): List<Activity> {
        val context = appContext ?: return emptyList()
        return MediaSessionRelay.activeControllers()
            .filter { it.metadata?.title() != null && it.packageName != context.packageName }
            .sortedByDescending { it.playbackState?.isPlayingOrBuffering() == true }
            .mapNotNull { describe(context, deviceId, it) }
    }

    fun controllerFor(packageName: String): MediaController? =
        refreshControllers().firstOrNull { it.packageName == packageName }

    fun pause(packageName: String) {
        controllerFor(packageName)?.transportControls?.pause()
    }

    /** A remote command from another device for the app's session. Volume is the phone's media volume. */
    fun command(packageName: String, action: String, positionMs: Long?, volume: Double?): Boolean {
        val controller = controllerFor(packageName) ?: return false
        val controls = controller.transportControls
        when (action) {
            MediaActions.PLAY -> controls.play()
            MediaActions.PAUSE -> controls.pause()
            MediaActions.TOGGLE -> if (controller.playbackState?.isPlayingOrBuffering() == true) controls.pause() else controls.play()
            MediaActions.SEEK -> controls.seekTo(positionMs ?: return false)
            MediaActions.SKIP -> controls.seekTo(((controller.playbackState?.currentPosition() ?: 0L) + (positionMs ?: return false)).coerceAtLeast(0))
            MediaActions.NEXT -> controls.skipToNext()
            MediaActions.PREVIOUS -> controls.skipToPrevious()
            MediaActions.VOLUME -> {
                val audio = appContext?.getSystemService(android.media.AudioManager::class.java) ?: return false
                val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, ((volume ?: return false) * max).roundToInt().coerceIn(0, max), 0)
            }
            else -> return false
        }
        return true
    }

    /**
     * Waits for a session matching [matches] to load (it has a duration), then seeks it to
     * [positionMs] when it is more than [toleranceMs] away and makes sure it plays. This is what
     * makes an app resume at the right second even when the link that opened it had no timestamp.
     */
    suspend fun reconcile(
        matches: (MediaController) -> Boolean,
        positionMs: Long,
        play: Boolean,
        timeoutMs: Long = 25_000,
        toleranceMs: Long = 3_000
    ): Boolean = withTimeoutOrNull(timeoutMs) {
        var controller = findLoaded(matches, positionMs)
        while (controller == null) {
            delay(500)
            controller = findLoaded(matches, positionMs)
        }

        val state = controller.playbackState
        if (positionMs > 0 && abs((state?.currentPosition() ?: 0L) - positionMs) > toleranceMs) {
            controller.transportControls.seekTo(positionMs)
        }
        if (play && state?.isPlayingOrBuffering() != true) controller.transportControls.play()
        Log.i(TAG, "Reconciled ${controller.packageName} to $positionMs ms")
        true
    } ?: false

    /** A matching session that has loaded its content (a duration), so a seek will stick. */
    private fun findLoaded(matches: (MediaController) -> Boolean, positionMs: Long): MediaController? =
        refreshControllers().firstOrNull { matches(it) && (it.duration() > 0 || positionMs <= 0) }

    private fun refreshControllers(): List<MediaController> =
        if (appContext == null) emptyList() else MediaSessionRelay.activeControllers()

    private fun describe(context: Context, deviceId: String, controller: MediaController): Activity? {
        val metadata = controller.metadata ?: return null
        val title = metadata.title() ?: return null
        val state = controller.playbackState
        val packageName = controller.packageName
        val known = KnownApps.fromPackage(packageName)
        if (known != null && !known.isBrowser && state?.isPlayingOrBuffering() == true) noteUsed(known.provider, packageName)
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val url = if (known?.provider == "twitch") ContentLinks.twitchMediaUrl(listOf(
            metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI), metadata.description.mediaUri?.toString(), mediaId
        ), title, artist) else null
        val updatedAt = state?.lastPositionUpdateTime?.takeIf { it > 0 }
            ?.let { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it) }
            ?: System.currentTimeMillis()
        val playing = state?.isPlayingOrBuffering() == true
        val query = listOfNotNull(title, artist).joinToString(" ")

        return Activity(
            id = "media:$packageName",
            deviceId = deviceId,
            kind = if (known?.isBrowser == true) ActivityKind.WebMedia else ActivityKind.AppMedia,
            title = title,
            app = ActivityApp(appName(context, packageName), packageName),
            updatedAt = Wire.time(if (playing) System.currentTimeMillis() else updatedAt),
            subtitle = artist,
            url = url,
            artworkJpegBase64 = MediaSessionRelay.artwork(packageName, metadata),
            content = ActivityContent(
                provider = when {
                    known == null -> "unknown"
                    known.isBrowser -> "web"
                    else -> known.provider
                },
                id = mediaId?.takeIf { it.startsWith("spotify:") },
                query = query
            ),
            playback = Playback(
                positionMs = (state?.position ?: 0L).coerceAtLeast(0L),
                durationMs = Playback.plausibleDuration(metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)),
                playing = playing,
                rate = (state?.playbackSpeed?.takeIf { it > 0 } ?: 1f).toDouble(),
                capturedAt = Wire.time(updatedAt)
            )
        )
    }

    /** The build of each known app (YouTube, ReVanced...) that last had a session: the one in use. */
    fun lastUsed(provider: String): String? =
        appContext?.getSharedPreferences("continuity_apps", Context.MODE_PRIVATE)?.getString("last_used_$provider", null)

    /** A known app came to the front: that build is the one in use. */
    fun noteForeground(packageName: String) {
        val known = KnownApps.fromPackage(packageName) ?: return
        if (!known.isBrowser) noteUsed(known.provider, packageName)
    }

    /** The session of whichever build of [app] has one, e.g. ReVanced rather than stock YouTube. */
    fun controllerForApp(app: KnownApp): MediaController? =
        refreshControllers().firstOrNull { it.packageName in app.packages || KnownApps.fromPackage(it.packageName) == app }

    private fun noteUsed(provider: String, packageName: String) {
        val prefs = appContext?.getSharedPreferences("continuity_apps", Context.MODE_PRIVATE) ?: return
        if (prefs.getString("last_used_$provider", null) != packageName) prefs.edit().putString("last_used_$provider", packageName).apply()
    }

    fun appName(context: Context, packageName: String): String = try {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    private fun MediaMetadata.title(): String? =
        (getString(MediaMetadata.METADATA_KEY_TITLE) ?: getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))?.takeIf { it.isNotBlank() }

    private fun MediaController.duration(): Long = Playback.plausibleDuration(metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)

    private fun PlaybackState.isPlayingOrBuffering(): Boolean =
        state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING

    /** The position now, extrapolated from the state's last update while playing. */
    fun PlaybackState.currentPosition(): Long {
        if (state != PlaybackState.STATE_PLAYING || lastPositionUpdateTime <= 0) return position
        return position + ((SystemClock.elapsedRealtime() - lastPositionUpdateTime) * playbackSpeed).toLong()
    }
}
