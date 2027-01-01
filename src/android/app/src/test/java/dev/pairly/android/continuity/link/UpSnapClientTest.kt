package dev.pairly.android.continuity.link

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Against a small stand-in that answers like UpSnap's PocketBase routes. */
class UpSnapClientTest {
    private val seen = CopyOnWriteArrayList<String>()
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    private val pc = """{"id":"abc123","name":"Desktop","mac":"02:00:5E:10:00:3B","status":"offline","wake_cron":"0 7 * * *","wake_cron_enabled":false}"""
    private var userExists = true

    init {
        Thread {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val first = reader.readLine()
                    val headers = generateSequence { reader.readLine().takeIf { it.isNotEmpty() } }.toList()
                    val length = headers.firstOrNull { it.startsWith("Content-Length") }?.substringAfter(": ")?.toInt() ?: 0
                    val body = CharArray(length).also { var at = 0; while (at < length) at += reader.read(it, at, length - at) }.concatToString()
                    val signedIn = "Authorization: good-token" in headers
                    seen += "$first $body".trim()
                    val (code, answer) = when {
                        "auth-with-password" in first -> when {
                            "\"password\":\"right\"" !in body -> 400 to "{}"
                            "_superusers" in first || userExists -> 200 to """{"token":"good-token","record":{}}"""
                            else -> 400 to "{}"
                        }
                        !signedIn -> 401 to "{}"
                        "wake/abc123" in first -> 200 to pc
                        "wake/" in first -> 403 to "{}"
                        "records/abc123" in first -> 200 to pc.replace("offline", "online")
                        else -> 200 to """{"items":[{"id":"other","name":"NAS","mac":"11:22:33:44:55:66","status":"online","wake_cron":"0 2 * * *","wake_cron_enabled":true},$pc]}"""
                    }
                    socket.getOutputStream().write("HTTP/1.0 $code X\r\nContent-Type: application/json\r\n\r\n$answer".toByteArray())
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun client() = UpSnapClient("127.0.0.1:${server.localPort}")
    private fun problem(action: () -> Unit): UpSnapClient.Problem = try { action(); fail("No failure"); error("") } catch (e: UpSnapClient.Failure) { e.problem }

    @After fun close() = server.close()

    @Test fun findsThePcByItsNetworkCardAndWakesIt() {
        val upsnap = client().apply { signIn("phone", "right") }
        val devices = upsnap.devices()
        val own = UpSnapClient.match(devices, listOf("02-00-5e-10-00-3b"))!!
        assertEquals("abc123", own.id)
        assertFalse(own.online)
        assertNull("a schedule that is switched off doesn't count", own.schedule)
        assertEquals("0 2 * * *", devices.first { it.id == "other" }.schedule)
        upsnap.wake(own.id)
        assertTrue(seen.last().startsWith("GET /api/upsnap/wake/abc123?async=true "))
        assertTrue(upsnap.device(own.id).online)
    }

    @Test fun triesTheAdministratorWhenThereIsNoSuchUser() {
        userExists = false
        client().signIn("phone", "right")
        assertEquals(2, seen.size)
    }

    @Test fun saysWhatIsWrong() {
        assertEquals(UpSnapClient.Problem.Login, problem { client().signIn("phone", "wrong") })
        assertEquals(UpSnapClient.Problem.Login, problem { client().devices() })
        val upsnap = client().apply { signIn("phone", "right") }
        assertEquals(UpSnapClient.Problem.NotAllowed, problem { upsnap.wake("someoneelse") })
        assertEquals(UpSnapClient.Problem.NotAllowed, problem { upsnap.wake("../settings") })
        assertEquals(UpSnapClient.Problem.Address, problem { UpSnapClient("not an address") })
        // A port nothing ever listened on: closing the stand-in can still let one last connection through on Linux.
        val unused = ServerSocket(0).use { it.localPort }
        assertEquals(UpSnapClient.Problem.Unreachable, problem { UpSnapClient("127.0.0.1:$unused").signIn("phone", "right") })
    }

    @Test fun neverSendsALoginUnencryptedToTheInternet() {
        assertEquals(UpSnapClient.Problem.NeedsHttps, problem { UpSnapClient("http://8.8.8.8").signIn("phone", "right") })
        for (home in listOf("192.168.1.5", "10.0.0.2", "100.64.0.1", "100.127.255.1", "127.0.0.1", "fd7a:115c:a1e0::1")) assertTrue(home, UpSnapClient.isHome(InetAddress.getByName(home)))
        for (away in listOf("8.8.8.8", "100.128.0.1", "100.63.0.1", "2606:4700::1")) assertFalse(away, UpSnapClient.isHome(InetAddress.getByName(away)))
    }

    @Test fun understandsWhatPeopleType() {
        assertEquals("http://homeserver:8090/", UpSnapClient.parse("homeserver").toString())
        assertEquals("http://100.64.0.9:80/".toString().replace(":80/", "/"), UpSnapClient.parse("http://100.64.0.9:80/").toString())
        assertEquals("https://home.example.org/upsnap/", UpSnapClient.parse("https://home.example.org/upsnap/").toString())
        assertNull(UpSnapClient.parse(""))
        assertNull(UpSnapClient.parse("http://me:secret@homeserver"))
    }
}
