package dev.pairly.android

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.pairly.android.continuity.options
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.PeerInfo
import dev.pairly.android.continuity.protocol.Playback
import dev.pairly.android.continuity.protocol.PresenceState
import dev.pairly.android.continuity.ui.ContinueScreen
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.player.LibraryActivity
import dev.pairly.android.continuity.player.PlayerCatalog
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

    @Test fun transferOnlyMatchesTheActivePlayer() {
        val catalog = PlayerCatalog("Player", "Player.exe", "one", "Test recording", "session")
        val activity = Activity("file:1", "pc", ActivityKind.LocalMedia, "Test recording",
            ActivityApp("Player", "Player.exe"), Wire.time(), playback = Playback(0, 12000, false, capturedAt = Wire.time()))
        assertTrue(catalog.matches(activity))
        assertFalse(catalog.matches(activity.copy(app = ActivityApp("Other", "Other.exe"))))
        assertFalse(catalog.matches(activity.copy(title = "Other recording")))
        assertFalse(catalog.matches(activity.copy(playback = null)))
        assertFalse(catalog.copy(session = "").matches(activity))
    }

    @Test fun bookmarkUsesTheDisplayedFrameOverPinnedHttps() = playback(false)
    @Test fun tapBuffersThenContinuesAtConfirmedPosition() = playback(true)

    private fun playback(transfer: Boolean) {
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
        val takes = AtomicInteger()
        val previous = options(ctx).getBoolean("handoff", false)
        try {
            instrument.runOnMainSync {
                options(ctx).edit().putBoolean("handoff", transfer).apply()
                ContinuitySession.connect(ctx, "phone", "pc", "127.0.0.1", pin, "test")
                val grants = if (transfer) Access.LIBRARY or Access.REMOTE or Access.HANDOFF else Access.LIBRARY
                ContinuitySession.receive(Wire.encode("access", "pc", mapOf("grants" to grants)))
                val now = Wire.time()
                val video = Activity("media:Player", "pc", ActivityKind.AppMedia, "Test recording",
                    ActivityApp("Player", "Player.exe"), now, playback = Playback(6500, 12000, true, capturedAt = now))
                Link.setPeers(listOf(PeerInfo("pc", "PC", "pc", true, PresenceState.Active, listOf(video))))
                Link.client = client@{ json ->
                    val msg = Wire.decode(json)
                    if (msg.type != "player.request") return@client true
                    val payload = msg.payload.jsonObject
                    val reply = when (payload["action"]!!.jsonPrimitive.content) {
                        "catalog" -> """{"name":"Test","current":"one","appId":"Player.exe","session":"current","videos":[{"id":"one","title":"Test recording","duration":12}]}"""
                        "marks" -> """{"marks":[]}"""
                        "open" -> """{"ticket":"fixture","progress":6.5,"profile":[{"second":0,"lag":1000}],"audio":{}}"""
                        "take" -> {
                            assertTrue(server.requestCount > 0)
                            assertEquals("current", payload["session"]!!.jsonPrimitive.content)
                            assertEquals("one", payload["vod"]!!.jsonPrimitive.content)
                            takes.incrementAndGet()
                            """{"progress":2.0}"""
                        }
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
            if (transfer) {
                ActivityScenario.launch(ComponentActivity::class.java).use { screen ->
                    screen.onActivity { it.setContent { ContinueScreen({}, {}) } }
                    compose.waitUntil(20000) {
                        compose.onAllNodes(hasText("Test recording") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNode(hasText("Test recording") and hasClickAction()).performClick()
                    compose.waitUntil(20000) { takes.get() == 1 }
                    compose.waitUntil(20000) { compose.onAllNodesWithText("Bookmark").fetchSemanticsNodes().isNotEmpty() }
                    // A 2s start with a 1s video correction reaches frame 2 only after playback advances.
                    compose.waitUntil(10000) {
                        if (stamp.get() < 2) compose.onNodeWithText("Bookmark").performClick()
                        stamp.get() >= 2
                    }
                    assertTrue("Unexpected frame " + stamp.get(), stamp.get() in 2..4)
                    assertEquals(1, takes.get())
                    compose.onNodeWithText("Close").performClick()
                }
                return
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
            instrument.runOnMainSync {
                ContinuitySession.stop()
                options(ctx).edit().putBoolean("handoff", previous).apply()
            }
            server.shutdown()
        }
    }
}
