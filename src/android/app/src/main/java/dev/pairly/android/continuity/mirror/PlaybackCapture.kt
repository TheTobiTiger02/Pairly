package dev.pairly.android.continuity.mirror

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.SystemClock
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.stream.MediaChannel
import dev.pairly.android.continuity.stream.OpusAudio
import dev.pairly.android.continuity.stream.OpusEncoder
import dev.pairly.android.continuity.stream.StreamProtocol

/**
 * What this device plays, sent to the PC as audio records: 10 ms chunks of 48 kHz 16-bit stereo
 * PCM, or Opus away from home. Android lends it through a screen-capture grant; apps that opt out
 * of capture stay silent. The device's own media sound is muted meanwhile, since the sound now
 * plays on the PC (the capture is taken before the volume), and comes back on [stop].
 */
class PlaybackCapture(private val context: Context, private val projection: MediaProjection) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var muted = false

    /** False without the microphone permission (Android files playback capture under it), or when Android refuses. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            android.util.Log.d("PairlyAudio", "No microphone permission: no sound for the PC")
            return false
        }
        val record = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build())
                .setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build())
                .setBufferSizeInBytes(CHUNK_BYTES * 8)
                .build()
        }.getOrNull() ?: return false
        context.getSystemService(AudioManager::class.java)?.let { manager ->
            runCatching { manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0) }
            muted = true
        }
        // Opus away from home, when the PC plays it: a tenth of the upload for the same sound.
        val opus = if (Link.isRemote && OpusAudio.CODEC in MediaChannel.pcAudioCodecs && OpusAudio.canEncode)
            runCatching { OpusEncoder() }.getOrNull() else null
        android.util.Log.d("PairlyAudio", if (opus != null) "Sound to the PC as Opus" else "Sound to the PC as PCM")
        running = true
        thread = Thread({
            val chunk = ByteArray(CHUNK_BYTES)
            try {
                record.startRecording()
                while (running) {
                    var filled = 0
                    while (filled < CHUNK_BYTES && running) {
                        val read = record.read(chunk, filled, CHUNK_BYTES - filled)
                        if (read < 0) return@Thread
                        filled += read
                    }
                    val now = SystemClock.elapsedRealtimeNanos() / 1000
                    if (opus == null) {
                        MediaChannel.sendNow(StreamProtocol.CHANNEL_AUDIO, chunk, 0, now, 0, filled)
                    } else {
                        opus.encode(chunk, filled, now) { packet, size, at ->
                            MediaChannel.sendNow(StreamProtocol.CHANNEL_AUDIO, packet, StreamProtocol.FLAG_OPUS, at, 0, size)
                        }
                    }
                }
            } finally {
                opus?.close()
                runCatching { record.stop() }
                record.release()
            }
        }, "Continuity sound to PC").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }

    fun stop() {
        running = false
        thread?.join(200)
        thread = null
        if (muted) {
            // Back to this device: its sound too.
            runCatching {
                context.getSystemService(AudioManager::class.java)?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            muted = false
        }
    }

    private companion object {
        const val CHUNK_BYTES = 48_000 / 100 * 2 * 2
    }
}
