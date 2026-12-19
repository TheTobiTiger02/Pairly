package dev.pairly.android

import android.content.Intent
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.player.LibraryActivity
import dev.pairly.android.continuity.protocol.Wire
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryPlaybackTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun bookmarkUsesTheDisplayedFrameOverPinnedHttps() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val ctx = instrument.targetContext
        val fixture = instrument.context.assets.open("timing-fixture.mp4").use { it.readBytes() }
        val server = MockWebServer()
        val cert = HeldCertificate.Builder().commonName("Pairly test").build()
        val pin = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(cert.certificate.encoded), Base64.NO_WRAP)
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/continuity/files/fixture") return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")
                val start = range?.substringAfter("=")?.substringBefore("-")?.toInt() ?: 0
                val response = MockResponse().setHeader("Content-Type", "video/mp4")
                if (range != null) response.setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-${fixture.lastIndex}/${fixture.size}")
                return response.setBody(Buffer().write(fixture, start, fixture.size - start))
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), Link.FILE_PORT)
        val stamp = AtomicInteger(-1)
        try {
            instrument.runOnMainSync {
                ContinuitySession.connect(ctx, "phone", "pc", "127.0.0.1", pin, "test")
                ContinuitySession.receive(Wire.encode("access", "pc", mapOf("grants" to Access.LIBRARY)))
                Link.client = client@{ json ->
                    val msg = Wire.decode(json)
                    if (msg.type != "player.request") return@client true
                    val payload = msg.payload.jsonObject
                    val reply = when (payload["action"]!!.jsonPrimitive.content) {
                        "catalog" -> """{"name":"Test","videos":[{"id":"one","title":"Test recording","duration":12}]}"""
                        "marks" -> """{"marks":[]}"""
                        "open" -> """{"ticket":"fixture","progress":6.5,"profile":[{"second":0,"lag":1000}],"audio":{}}"""
                        "mark" -> {
                            stamp.set(payload["at"]!!.jsonPrimitive.int)
                            """{"saved":{"start":5}}"""
                        }
                        else -> """{}"""
                    }
                    ContinuitySession.receive(Wire.encode("player.reply", "pc", buildJsonObject {
                        put("request", msg.id)
                        put("reply", Wire.json.parseToJsonElement(reply))
                    }))
                    true
                }
            }
            ActivityScenario.launch<LibraryActivity>(Intent(ctx, LibraryActivity::class.java).putExtra("host", "pc")).use {
                compose.waitUntil(20000) { compose.onAllNodesWithText("Test recording").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Test recording").performClick()
                compose.waitUntil(20000) { compose.onAllNodesWithText("Bookmark").fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(20000) {
                    if (stamp.get() < 0) compose.onNodeWithText("Bookmark").performClick()
                    stamp.get() >= 0
                }
                assertEquals(5, stamp.get())
                assertTrue(server.requestCount > 0)
            }
        } finally {
            instrument.runOnMainSync { ContinuitySession.stop() }
            server.shutdown()
        }
    }
}
