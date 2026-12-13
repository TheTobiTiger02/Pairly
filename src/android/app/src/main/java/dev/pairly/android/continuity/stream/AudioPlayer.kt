package dev.pairly.android.continuity.stream

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/**
 * Plays the PC's audio records (48 kHz 16-bit stereo PCM, or Opus away from home): a streamed
 * window's sound, or the PC's own when it plays here. Called on the media channel's reader thread.
 */
class AudioPlayer {
    @Volatile private var released = false
    private var track: AudioTrack? = null
    @Volatile private var opus: OpusDecoder? = null

    fun play(header: StreamProtocol.RecordHeader, payload: ByteArray) {
        if (released) return
        if (!header.isOpus) return write(payload, payload.size)
        val decoder = opus ?: runCatching { OpusDecoder() }.getOrNull()?.also { opus = it } ?: return
        runCatching { decoder.decode(payload) { pcm, size -> write(pcm, size) } }
            .onFailure { Log.w(TAG, "Opus decode failed: ${it.message}") }
    }

    @Synchronized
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
        // Never block the channel's reader: if the track is full, this bit of sound is late anyway.
        track.write(pcm, 0, size, AudioTrack.WRITE_NON_BLOCKING)
    }

    @Synchronized
    fun release() {
        released = true
        runCatching { track?.release() }
        track = null
        opus?.close()
        opus = null
    }

    private companion object {
        const val TAG = "ContinuityAudio"
    }
}
