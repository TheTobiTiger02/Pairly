package dev.pairly.android.continuity.stream

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue

/**
 * Plays the PC's audio records (48 kHz 16-bit stereo PCM, or Opus away from home): a streamed
 * window's sound, or the PC's own when it plays here. Called on the media channel's reader thread.
 */
class AudioPlayer {
    @Volatile private var released = false
    private var track: AudioTrack? = null
    @Volatile private var opus: OpusDecoder? = null

    // Bound latency without making video and input wait for the Android audio device.
    private val pending = ArrayBlockingQueue<Pair<StreamProtocol.RecordHeader, ByteArray>>(8)
    private val worker = Thread({
        try {
            while (!released) {
                val (header, bytes) = pending.take()
                decode(header, bytes)
            }
        } catch (_: InterruptedException) {
            // Viewer closed.
        } catch (e: RuntimeException) {
            Log.w(TAG, "Audio output unavailable", e)
        } finally {
            runCatching { track?.release() }
            opus?.close()
        }
    }, "Pairly audio playback").apply { start() }

    fun play(header: StreamProtocol.RecordHeader, payload: ByteArray) {
        if (released) return
        val packet = header to payload
        if (!pending.offer(packet)) {
            pending.poll()
            pending.offer(packet)
        }
    }

    private fun decode(header: StreamProtocol.RecordHeader, payload: ByteArray) {
        if (released) return
        if (!header.isOpus) return write(payload, payload.size)
        val decoder = opus ?: runCatching { OpusDecoder() }.getOrNull()?.also { opus = it } ?: return
        runCatching { decoder.decode(payload) { pcm, size -> write(pcm, size) } }
            .onFailure { Log.w(TAG, "Opus decode failed: ${it.message}") }
    }

    private fun write(pcm: ByteArray, size: Int) {
        if (released) return
        val track = track ?: AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 3)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build().also {
                it.play()
                track = it
            }
        var offset = 0
        while (!released && offset < size) {
            val written = track.write(pcm, offset, size - offset, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) return
            offset += written
        }
    }

    @Synchronized
    fun release() {
        released = true
        pending.clear()
        worker.interrupt()
    }

    private companion object {
        const val TAG = "ContinuityAudio"
    }
}
