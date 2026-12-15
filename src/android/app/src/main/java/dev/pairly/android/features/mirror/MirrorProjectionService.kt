package dev.pairly.android.features.mirror

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dev.pairly.android.R
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.features.sync.FeatureSyncController
import dev.pairly.android.network.PairlyConnection
import dev.pairly.android.protocol.ProtocolJson
import dev.pairly.streamcore.MirrorProfile
import org.json.JSONObject

class MirrorProjectionService : Service() {

    private var mirrorSession: StreamMirrorSession? = null
    private var projectionSessionId: String? = null
    private var capture: ProjectionVideoSource? = null
    private var activeProjection: android.media.projection.MediaProjection? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val expire = Runnable { endProjection(); stopSelf() }
    private var releasing = false

    private fun endProjection() {
        handler.removeCallbacks(expire)
        idleDevice = null
        projectionSessionId = null
        releasing = true
        stopSession("Screen sharing ended.")
        if (capture != null) capture?.stopProjection() else runCatching { activeProjection?.stop() }
        capture = null
        activeProjection = null
        releasing = false
    }

    private fun keepReady(deviceId: String): Boolean {
        if (releasing || capture == null || !PairlyConnection.isConnected ||
            !dev.pairly.android.continuity.enabled(this, "ready")) return false
        idleDevice = deviceId
        handler.removeCallbacks(expire)
        handler.postDelayed(expire, 4L * 60 * 60 * 1000)
        startMirrorForeground()
        return true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // A failed re-fit must end the mirror with a reason, never crash the app.
        runCatching { mirrorSession?.handleOrientationChange() }
            .onFailure { stopSession("The phone rotated and the mirror could not follow: ${it.message}") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_RELEASE -> {
                // A user close ends the consent even if the socket already went idle.
                if (intent.action == ACTION_STOP && projectionSessionId != null &&
                    intent.getStringExtra(EXTRA_SESSION_ID) != projectionSessionId) return START_NOT_STICKY
                endProjection()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_QUALITY -> {
                runCatching {
                    mirrorSession?.applyQuality(JSONObject(intent.getStringExtra(EXTRA_QUALITY_JSON).orEmpty()))
                }
                return START_NOT_STICKY
            }

            ACTION_KEYFRAME -> {
                mirrorSession?.requestKeyframe()
                return START_NOT_STICKY
            }

            ACTION_START -> startSession(intent, startId)
        }

        // START_NOT_STICKY throughout: a restarted service has no MediaProjection token, so a
        // sticky restart could only ever produce a service that cannot capture anything. The PC
        // re-requests a session instead, which is a path that actually works.
        return START_NOT_STICKY
    }

    private fun startSession(intent: Intent, startId: Int) {
        startMirrorForeground()

        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, android.app.Activity.RESULT_OK)
        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        val pcSessionId = intent.getStringExtra(EXTRA_PC_SESSION_ID).orEmpty()
        val host = intent.getStringExtra(EXTRA_HOST).orEmpty()
        val port = intent.getIntExtra(EXTRA_STREAM_PORT, 0)
        val ticket = intent.getStringExtra(EXTRA_STREAM_TICKET).orEmpty()
        val streamId = intent.getLongExtra(EXTRA_STREAM_ID, 0L)

        // A consent dialog or a queued start can finish after the viewer closed.
        if (!MirrorConsentGate.isCurrent(sessionId)) {
            if (activeProjection == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return
        }

        val reuse = resultData == null && idleDevice == deviceId && capture != null &&
            dev.pairly.android.continuity.enabled(this, "ready")
        if ((!reuse && resultData == null) || deviceId.isBlank() || sessionId.isBlank() || host.isBlank() || port <= 0 || ticket.isBlank()) {
            publishFailure(deviceId, sessionId, pcSessionId, "Mirror could not start because session data was incomplete.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        // Order matters: an app holds one MediaProjection at a time, so stopping the previous
        // session after acquiring the new projection stops the new one. Measured on a Galaxy S21.
        if (!reuse) endProjection()
        idleDevice = null
        handler.removeCallbacks(expire)
        startMirrorForeground()

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val projection = if (reuse) activeProjection else resultData?.let {
            runCatching { projectionManager?.getMediaProjection(resultCode, it) }.getOrNull()
        }
        activeProjection = projection
        if (projection == null) {
            publishFailure(deviceId, sessionId, pcSessionId, "Android did not grant screen capture.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        projectionSessionId = sessionId
        lateinit var session: StreamMirrorSession
        session = StreamMirrorSession(
            context = this,
            deviceId = deviceId,
            sessionId = sessionId,
            pcSessionId = pcSessionId,
            projection = projection,
            sourceForSession = { width, height ->
                capture ?: ProjectionVideoSource(projection, width, height, resources.displayMetrics.densityDpi) {
                    if (projection === activeProjection) { endProjection(); stopSelf() }
                }.also { capture = it }
            },
            host = host,
            port = port,
            ticketBase64 = ticket,
            streamId = streamId,
            controlTicketBase64 = intent.getStringExtra(EXTRA_CONTROL_TICKET)?.takeIf { it.isNotBlank() },
            controlStreamId = intent.getLongExtra(EXTRA_CONTROL_STREAM_ID, 0L),
            audioTicketBase64 = intent.getStringExtra(EXTRA_AUDIO_TICKET)?.takeIf { it.isNotBlank() },
            audioStreamId = intent.getLongExtra(EXTRA_AUDIO_STREAM_ID, 0L),
            useTls = intent.getBooleanExtra(EXTRA_STREAM_USE_TLS, true),
            certificateFingerprint = intent.getStringExtra(EXTRA_CERTIFICATE_FINGERPRINT),
            profile = MirrorProfile.fromWireName(intent.getStringExtra(EXTRA_PROFILE)),
            maxWidth = intent.getIntExtra(EXTRA_MAX_WIDTH, 0),
            maxHeight = intent.getIntExtra(EXTRA_MAX_HEIGHT, 0),
            maxFps = intent.getIntExtra(EXTRA_MAX_FPS, 60),
            supportedCodecs = intent.getStringArrayExtra(EXTRA_SUPPORTED_CODECS)?.toList() ?: listOf("h264"),
            onStopped = {
                // A replaced session also reports stopping; only the current one may end the
                // service, or it tears down the session that replaced it.
                if (mirrorSession === session) {
                    mirrorSession = null
                    FeatureSyncController.sendDeviceState(this, mirroringActive = false)
                    if (!releasing && !keepReady(deviceId)) {
                        endProjection()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        )
        mirrorSession = session
        session.start()

        FeatureSyncController.sendDeviceState(this, mirroringActive = true)
    }

    private fun stopSession(reason: String) {
        mirrorSession?.stop(reason)
        mirrorSession = null
        FeatureSyncController.sendDeviceState(this, mirroringActive = false)
    }

    override fun onDestroy() {
        endProjection()
        super.onDestroy()
    }

    private fun startMirrorForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(42, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(42, notification())
        }
    }

    private fun publishFailure(deviceId: String, sessionId: String, pcSessionId: String, message: String) {
        if (deviceId.isBlank() || sessionId.isBlank()) {
            return
        }

        PairlyConnection.send(
            ProtocolJson.mirrorState(
                deviceId = deviceId,
                sessionId = sessionId,
                targetDeviceId = pcSessionId,
                state = "failed",
                reason = message,
                needsUserAction = true
            )
        )
    }

    private fun notification() =
        NotificationCompat.Builder(this, ensureChannel())
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(LocaleText.of(this).getString(R.string.mirror_active_notification_title))
            .setContentText(LocaleText.of(this).getString(if (idleDevice != null) R.string.mirror_ready else R.string.mirror_active_notification_text))
            .addAction(0, getString(R.string.mirror_end), android.app.PendingIntent.getService(this, 24,
                Intent(this, MirrorProjectionService::class.java).setAction(ACTION_RELEASE),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(true)
            .build()

    private fun ensureChannel(): String {
        val channelId = "mirror"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                LocaleText.of(this).getString(R.string.mirror_active_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return channelId
    }

    companion object {
        @Volatile private var idleDevice: String? = null
        private const val ACTION_RELEASE = "dev.pairly.android.RELEASE_CAPTURE"
        fun clearIdle(context: android.content.Context) {
            if (idleDevice != null) context.stopService(Intent(context, MirrorProjectionService::class.java))
        }

        fun reuse(context: android.content.Context, request: Intent): Boolean {
            val device = idleDevice ?: return false
            if (device != request.getStringExtra(EXTRA_DEVICE_ID) || !dev.pairly.android.continuity.enabled(context, "ready")) return false
            return runCatching {
                context.startService(Intent(context, MirrorProjectionService::class.java).setAction(ACTION_START).putExtras(request)) != null
            }.getOrDefault(false)
        }

        const val ACTION_START = "dev.pairly.android.START_MIRROR"
        const val ACTION_STOP = "dev.pairly.android.STOP_MIRROR"
        const val ACTION_QUALITY = "dev.pairly.android.MIRROR_QUALITY"
        const val ACTION_KEYFRAME = "dev.pairly.android.MIRROR_KEYFRAME"

        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val EXTRA_HOST = "host"
        const val EXTRA_CERTIFICATE_FINGERPRINT = "certificateFingerprint"
        const val EXTRA_DEVICE_ID = "deviceId"
        const val EXTRA_SESSION_ID = "sessionId"
        const val EXTRA_PC_SESSION_ID = "pcSessionId"
        const val EXTRA_STREAM_PORT = "streamPort"
        const val EXTRA_STREAM_TICKET = "streamTicket"
        const val EXTRA_STREAM_ID = "streamId"
        const val EXTRA_CONTROL_TICKET = "controlTicket"
        const val EXTRA_AUDIO_TICKET = "audioTicket"
        const val EXTRA_AUDIO_STREAM_ID = "audioStreamId"
        const val EXTRA_CONTROL_STREAM_ID = "controlStreamId"
        const val EXTRA_STREAM_USE_TLS = "streamUseTls"
        const val EXTRA_SUPPORTED_CODECS = "supportedCodecs"
        const val EXTRA_MAX_WIDTH = "maxWidth"
        const val EXTRA_MAX_HEIGHT = "maxHeight"
        const val EXTRA_MAX_FPS = "maxFps"
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_QUALITY_JSON = "qualityJson"
    }
}
