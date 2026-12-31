package dev.pairly.android.continuity.mirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.pairly.android.R
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.DeviceSoundPayload
import dev.pairly.android.continuity.protocol.MessageTypes
import dev.pairly.android.ui.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * This device's sound on the PC's speakers, without showing its screen. Android lends what apps
 * play only through a screen-capture grant, so it asks the same way mirroring does; only sound is
 * taken. Showing the screen on the PC brings its sound along, so that ends this.
 */
class SoundService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var capture: PlaybackCapture? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> stop()
        }
        if (projection == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        if (intent.getStringExtra("host") != Link.hostId ||
            !dev.pairly.android.continuity.stream.MediaChannel.isOpen ||
            android.os.Build.VERSION.SDK_INT < 29 || dev.pairly.android.continuity.ContinuitySession.grants and Access.AUDIO == 0) return stopSelf()
        ensureChannel()
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        stopCapture()
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("projection")
        val granted = data?.let { getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra("result", 0), it) }
            ?: return stop()
        projection = granted
        granted.registerCallback(object : MediaProjection.Callback() {
            // Android ended the grant (the cast icon, a reboot, some versions on lock).
            override fun onStop() {
                main.post { if (projection === granted) stop() }
            }
        }, main)
        val started = PlaybackCapture(this, granted).takeIf { it.start() } ?: return stop()
        capture = started
        // The PC plays what arrives only while the device says it sends sound.
        Link.send(MessageTypes.DEVICE_SOUND, DeviceSoundPayload(on = true))
        playing.value = true
    }

    private fun stop() {
        stopCapture()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopCapture() {
        val wasPlaying = capture != null
        capture?.stop()
        capture = null
        projection?.stop()
        projection = null
        if (wasPlaying) Link.send(MessageTypes.DEVICE_SOUND, DeviceSoundPayload(on = false))
        playing.value = false
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, SoundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_continuity)
            .setContentTitle(tr(R.string.sound_active))
            .setContentText(tr(R.string.sound_active_detail))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr(R.string.sound_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    companion object {
        const val ACTION_START = "dev.pairly.android.continuity.sound.START"
        const val ACTION_STOP = "dev.pairly.android.continuity.sound.STOP"
        private const val CHANNEL = "sound"
        private const val NOTIFICATION_ID = 10

        private val playing = MutableStateFlow(false)

        /** Whether this device's sound is playing on the PC. */
        val active: StateFlow<Boolean> = playing.asStateFlow()

        /** Asks for Android's consent, then starts. */
        fun start(context: Context) {
            dev.pairly.android.continuity.handoff.Launcher.start(context,
                Intent(context, SoundConsentActivity::class.java).putExtra("host", Link.hostId), context.tr(R.string.remote_sound_there))
        }

        fun stop(context: Context) {
            if (playing.value) context.startService(Intent(context, SoundService::class.java).setAction(ACTION_STOP))
        }
    }
}
