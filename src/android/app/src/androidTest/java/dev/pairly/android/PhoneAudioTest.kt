package dev.pairly.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.mirror.SoundService
import dev.pairly.android.continuity.protocol.*
import dev.pairly.android.continuity.stream.*
import java.net.InetAddress
import java.security.MessageDigest
import kotlin.math.sin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class PhoneAudioTest {
    @Test fun audioOnlyWithInteractiveConsent() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val ctx = instrument.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveAudio") == "true" &&
            ctx.packageName.endsWith(".s25preview"))
        val audio = ctx.getSystemService(AudioManager::class.java)
        val before = audio.isStreamMute(AudioManager.STREAM_MUSIC)
        val cert = HeldCertificate.Builder().commonName("Pairly test").build()
        val pin = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(cert.certificate.encoded), Base64.NO_WRAP)
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext()
        val address = "127.0.0.1"
        val ticket = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val server = tls.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName(address))
        server.soTimeout = 10000
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            instrument.runOnMainSync {
                ContinuitySession.connect(ctx, "phone", "test", address, pin, "fixture")
                Link.client = { true }
                ContinuitySession.receive(Wire.encode("access", "test", mapOf("grants" to Access.AUDIO)))
                val offer = MediaChannelPayload(Base64.encodeToString(ticket, Base64.NO_WRAP), 1L, server.localPort)
                ContinuitySession.receive(Wire.encode(MessageTypes.MEDIA_CHANNEL, "test", offer))
            }
            server.accept().use { socket ->
                socket.soTimeout = 8000
                val input = socket.getInputStream()
                val hello = ByteArray(StreamProtocol.HANDSHAKE_BYTES)
                StreamProtocol.readFully(input, hello)
                assertArrayEquals(ticket, StreamProtocol.decodeHandshake(hello).ticket)
                instrument.runOnMainSync {
                    ContinuitySession.receive(Wire.encode(MessageTypes.DEVICE_SOUND, "test", DeviceSoundPayload(true)))
                }
                Log.i("PairlyAudioTest", "Waiting for approval")
                runBlocking { withTimeout(120000) { SoundService.active.first { it } } }
                val samples = ShortArray(48000) { (640 * sin(it * 2 * Math.PI * 440 / 48000)).toInt().toShort() }
                val tone = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
                try {
                    tone.write(samples, 0, samples.size)
                    tone.setLoopPoints(0, samples.size, 2)
                    tone.play()
                    val buffer = ByteArray(1920)
                    var nonSilent = 0
                    var first = 0L
                    var last = 0L
                    var worst = 0L
                    repeat(500) { index ->
                        val h = StreamProtocol.readHeader(input)
                        assertEquals(StreamProtocol.CHANNEL_AUDIO, h.channel)
                        assertEquals(buffer.size, h.length)
                        StreamProtocol.readFully(input, buffer)
                        if (buffer.any { it != 0.toByte() }) nonSilent++
                        buffer.fill(0)
                        if (index == 0) first = h.presentationTimeUs
                        else worst = maxOf(worst, h.presentationTimeUs - last)
                        last = h.presentationTimeUs
                    }
                    Log.i("PairlyAudioTest", "audio=500 video=0 nonSilent=$nonSilent durationUs=${last-first} worstReadGapUs=$worst")
                    assertTrue("No audible playback captured", nonSilent > 0)
                } finally { tone.release() }
            }
        } finally {
            instrument.runOnMainSync { SoundService.stop(ctx) }
            runBlocking { withTimeout(5000) { SoundService.active.first { !it } } }
            instrument.runOnMainSync { ContinuitySession.stop() }
            scenario.close()
            server.close()
            assertEquals(before, audio.isStreamMute(AudioManager.STREAM_MUSIC))
        }
    }
}
