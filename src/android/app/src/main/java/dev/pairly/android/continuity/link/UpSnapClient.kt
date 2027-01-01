package dev.pairly.android.continuity.link

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The few calls Pairly makes to an UpSnap server (github.com/seriousm4x/UpSnap): sign in, list the
 * devices, wake one and see whether it is on. Blocking; call it off the main thread.
 */
class UpSnapClient(address: String) {
    enum class Problem { Address, NeedsHttps, Unreachable, Login, NotAllowed, Answer }
    class Failure(val problem: Problem, cause: Throwable? = null) : IOException(problem.name, cause)

    /** [schedule] is the cron line by which UpSnap also wakes the device on its own, if it does. */
    data class Device(val id: String, val name: String, val mac: String, val online: Boolean, val schedule: String?)

    private val base: HttpUrl = parse(address) ?: throw Failure(Problem.Address)
    private var token: String? = null

    /** A user of UpSnap, or else its administrator; both are asked for the same way. */
    fun signIn(login: String, password: String) {
        val body = buildJsonObject { put("identity", login); put("password", password) }.toString()
        for (collection in listOf("users", "_superusers")) {
            val (code, answer) = call("POST", "api/collections/$collection/auth-with-password", body)
            if (code == 200) {
                token = answer["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' } } ?: throw Failure(Problem.Answer)
                return
            }
            if (code !in 400..404) throw Failure(Problem.Answer)
        }
        throw Failure(Problem.Login)
    }

    /** What this login may see. */
    fun devices(): List<Device> {
        val (code, answer) = call("GET", "api/collections/devices/records?perPage=200")
        check(code)
        return runCatching { answer.getValue("items").jsonArray.mapNotNull { device(it.jsonObject) } }.getOrElse { throw Failure(Problem.Answer, it) }
    }

    fun device(id: String): Device {
        val (code, answer) = call("GET", "api/collections/devices/records/${id.checked()}")
        check(code)
        return device(answer) ?: throw Failure(Problem.Answer)
    }

    /** UpSnap answers at once and goes on by itself ("async"); otherwise it would hold the line until the PC is up. */
    fun wake(id: String) = check(call("GET", "api/upsnap/wake/${id.checked()}?async=true").first)

    private fun check(code: Int) {
        when (code) {
            in 200..299 -> Unit
            401 -> throw Failure(Problem.Login)
            403, 404 -> throw Failure(Problem.NotAllowed)
            else -> throw Failure(Problem.Answer)
        }
    }

    private fun String.checked() = also { if (!it.matches(Regex("[A-Za-z0-9_-]{1,64}"))) throw Failure(Problem.NotAllowed) }

    private fun device(item: JsonObject): Device? {
        fun text(key: String) = item[key]?.jsonPrimitive?.contentOrNull.orEmpty()
        val id = text("id").ifEmpty { return null }
        val scheduled = item["wake_cron_enabled"]?.jsonPrimitive?.booleanOrNull == true
        return Device(id, text("name").ifBlank { text("ip") }, text("mac"), text("status") == "online", text("wake_cron").takeIf { scheduled && it.isNotBlank() })
    }

    private fun call(method: String, path: String, body: String? = null): Pair<Int, JsonObject> {
        val url = base.resolve(path) ?: throw Failure(Problem.Address)
        val (code, text) = try {
            if (url.isHttps) secure(method, url, body) else plain(method, url, body)
        } catch (e: Failure) {
            throw e
        } catch (e: IOException) {
            throw Failure(Problem.Unreachable, e)
        }
        val json = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        if (json == null && code in 200..299 && method == "POST") throw Failure(Problem.Answer)
        return code to (json ?: JsonObject(emptyMap()))
    }

    private fun secure(method: String, url: HttpUrl, body: String?): Pair<Int, String> {
        val request = Request.Builder().url(url).method(method, body?.toRequestBody("application/json".toMediaType()))
        token?.let { request.header("Authorization", it) }
        return https.newCall(request.build()).execute().use { it.code to it.peekBody(MAX_ANSWER.toLong()).string() }
    }

    /**
     * Android refuses plain HTTP for the whole app, and that stays so. UpSnap at home usually has no
     * certificate though, so this one connection is made by hand, and only to an address inside the
     * home network or Tailscale. HTTP/1.0 keeps the answer simple: everything until the line closes.
     */
    private fun plain(method: String, url: HttpUrl, body: String?): Pair<Int, String> {
        val address = InetAddress.getAllByName(url.host).firstOrNull() ?: throw Failure(Problem.Unreachable)
        if (!isHome(address)) throw Failure(Problem.NeedsHttps)
        val content = body?.toByteArray() ?: ByteArray(0)
        val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val head = buildString {
            append("$method $path HTTP/1.0\r\nHost: ${url.host}:${url.port}\r\nAccept: application/json\r\nConnection: close\r\n")
            token?.let { append("Authorization: $it\r\n") }
            if (body != null) append("Content-Type: application/json\r\nContent-Length: ${content.size}\r\n")
            append("\r\n")
        }
        Socket().use { socket ->
            socket.soTimeout = TIMEOUT_MS
            socket.connect(InetSocketAddress(address, url.port), TIMEOUT_MS)
            socket.getOutputStream().apply { write(head.toByteArray()); write(content); flush() }
            val answer = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            val input = socket.getInputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                answer.write(buffer, 0, read)
                if (answer.size() > MAX_ANSWER) throw Failure(Problem.Answer)
            }
            val text = answer.toString("UTF-8")
            val code = Regex("^HTTP/1\\.[01] (\\d{3})").find(text)?.groupValues?.get(1)?.toInt() ?: throw Failure(Problem.Answer)
            return code to text.substringAfter("\r\n\r\n", "")
        }
    }

    companion object {
        private const val TIMEOUT_MS = 6_000
        private const val MAX_ANSWER = 1024 * 1024
        private const val DEFAULT_PORT = 8090
        private val https by lazy {
            OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).followRedirects(false).build()
        }

        /** What someone types ("homeserver:8090", "https://upsnap.example.org"): http and UpSnap's own port unless it says otherwise. */
        fun parse(address: String): HttpUrl? {
            val text = address.trim().trimEnd('/')
            if (text.isEmpty() || text.any { it.isWhitespace() }) return null
            val bare = "://" !in text
            val url = (if (bare) "http://$text" else text).toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null) return null
            val port = text.substringAfter("://").substringBefore('/').substringAfterLast(']').contains(':')
            return url.newBuilder().apply { if (!url.isHttps && !port) port(DEFAULT_PORT) }.fragment(null).addPathSegment("").build()
        }

        /** Inside the home network, this device, or Tailscale (100.64.0.0/10 and fd7a:…). */
        fun isHome(address: InetAddress): Boolean {
            if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
            val bytes = address.address
            return if (address is Inet4Address) bytes[0].toInt() and 0xFF == 100 && (bytes[1].toInt() and 0xC0) == 64
            else bytes[0].toInt() and 0xFE == 0xFC
        }

        /** The one of [devices] with a network card of this PC. */
        fun match(devices: List<Device>, macs: List<String>): Device? {
            fun plain(mac: String) = mac.filter(Char::isLetterOrDigit).lowercase()
            val own = macs.map(::plain).filter { it.length == 12 }.toSet()
            return devices.firstOrNull { plain(it.mac) in own }
        }
    }
}
