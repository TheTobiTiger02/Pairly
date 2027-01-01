package dev.pairly.android.continuity.link

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.RSAKeyGenParameterSpec
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/**
 * Pairly Remote, the service on the PC that answers before anyone has signed in. The PC keeps the Windows password encrypted;
 * what opens it is encrypted for a key that exists only in this phone's keystore and works only after a fingerprint.
 */
object PcHelper {
    enum class Session { SignIn, Locked, Unlocked }
    enum class Problem { Unreachable, Removed, Blocked, Answer }
    class Failure(val problem: Problem) : IOException(problem.name)

    /** [wrappedKey] is what the fingerprint opens; it changes with every unlock. */
    class Seen(val session: Session, val wrappedKey: ByteArray)

    private data class Setup(val addresses: List<String>, val port: Int, val fingerprint: String, val id: String, val token: String)

    private const val CIPHER = "RSA/ECB/OAEPWithSHA-1AndMGF1Padding"
    private val secret = KeystoreText("pairly_remote")
    @Volatile private var lastAddress: String? = null
    @Volatile private var client: Pair<String, OkHttpClient>? = null

    private val changesFlow = MutableStateFlow(0)
    /** Counts up whenever unlocking was set up or removed. */
    val changes: StateFlow<Int> = changesFlow.asStateFlow()

    fun isSetUp(context: Context): Boolean = prefs(context).contains("token")

    suspend fun look(context: Context): Seen {
        val answer = ask(setup(context), "GET", "/v1/state", null)
        val session = when (answer.optString("state")) {
            "signin" -> Session.SignIn
            "locked" -> Session.Locked
            "unlocked" -> Session.Unlocked
            else -> throw Failure(Problem.Answer)
        }
        val key = runCatching { Base64.decode(answer.getString("key"), Base64.DEFAULT) }.getOrNull() ?: throw Failure(Problem.Answer)
        return Seen(session, key)
    }

    /** What came of it, in the service's words. */
    suspend fun unlock(context: Context, key: ByteArray): String =
        ask(setup(context), "POST", "/v1/unlock", JSONObject().put("key", Base64.encodeToString(key, Base64.NO_WRAP))).optString("outcome")

    suspend fun power(context: Context, restart: Boolean) {
        ask(setup(context), "POST", "/v1/power", JSONObject().put("action", if (restart) "restart" else "off"))
    }

    /** Opens the way for clicks and keys, at the address that answered [look]. [key] is sent before anything else. */
    fun control(context: Context, key: ByteArray, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
        val setup = setup(context)
        val address = lastAddress ?: throw Failure(Problem.Unreachable)
        val http = PinnedTls.newClient(setup.fingerprint).newBuilder().connectTimeout(4, TimeUnit.SECONDS).pingInterval(10, TimeUnit.SECONDS).build()
        val request = Request.Builder().url("https://$address:${setup.port}/v1/control").header("Authorization", "Pairly ${setup.id}:${setup.token}").build()
        return http.newWebSocket(request, listener).also { it.send(Base64.encodeToString(key, Base64.NO_WRAP)) }
    }

    /** Ready for a fingerprint. Throws KeyPermanentlyInvalidatedException once the phone's fingerprints have changed. */
    fun cipher(context: Context): Cipher {
        val alias = prefs(context).getString("alias", null)
        val key = alias?.let { keystore().getKey(it, null) } as? PrivateKey ?: throw Failure(Problem.Removed)
        return Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key) }
    }

    /** Shows the PC a new key and keeps what it answers. The setup before stays until this one works. */
    suspend fun enroll(context: Context, link: RemoteLink) {
        val old = if (isSetUp(context)) runCatching { setup(context) }.getOrNull() else null
        val alias = "pairly_unlock_" + java.util.UUID.randomUUID().toString().take(8)
        try {
            val publicKey = createKey(alias)
            val fresh = Setup(link.addresses, link.port, link.fingerprint, old?.id.orEmpty(), old?.token.orEmpty())
            val body = JSONObject().put("secret", link.secret).put("name", Build.MODEL).put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
            if (old != null && old.fingerprint == link.fingerprint) body.put("replaces", old.id)
            val answer = ask(fresh, "POST", "/v1/enroll", body)
            val id = answer.optString("id")
            val token = secret.encrypt(answer.optString("token"))
            if (id.isEmpty() || token == null) throw Failure(Problem.Answer)
            val before = prefs(context).getString("alias", null)
            prefs(context).edit().clear().putString("addresses", link.addresses.joinToString(",")).putInt("port", link.port).putString("fingerprint", link.fingerprint)
                .putString("id", id).putString("token", token).putString("alias", alias).putString("host", Link.hostId.ifEmpty { null }).commit()
            lastAddress = null
            changesFlow.update { it + 1 }
            before?.let { runCatching { keystore().deleteEntry(it) } }
        } catch (e: Exception) {
            runCatching { keystore().deleteEntry(alias) }
            throw e
        }
    }

    fun remove(context: Context) {
        val prefs = prefs(context)
        prefs.getString("alias", null)?.let { runCatching { keystore().deleteEntry(it) } }
        prefs.edit().clear().apply()
        lastAddress = null
        client = null
        changesFlow.update { it + 1 }
    }

    /** Connected to [host] at [address]: a setup made for another PC goes, and this one learns where its PC is now. */
    fun onHost(context: Context, host: String, address: String) {
        val prefs = prefs(context)
        if (!prefs.contains("token")) return
        val own = prefs.getString("host", null)
        if (own != null && own != host) return remove(context)
        val known = prefs.getString("addresses", "").orEmpty().split(',').filter { it.isNotEmpty() }
        val home = address.isNotEmpty() && address.all { it.isDigit() || it == '.' } && runCatching { UpSnapClient.isHome(java.net.InetAddress.getByName(address)) }.getOrDefault(false)
        val all = if (home) (listOf(address) + known).distinct().take(6) else known
        prefs.edit().putString("host", host).putString("addresses", all.joinToString(",")).apply()
    }

    private fun setup(context: Context): Setup {
        val prefs = prefs(context)
        val token = prefs.getString("token", null)?.let(secret::decrypt) ?: throw Failure(Problem.Removed)
        return Setup(prefs.getString("addresses", "").orEmpty().split(',').filter { it.isNotEmpty() }, prefs.getInt("port", 0),
            prefs.getString("fingerprint", "").orEmpty(), prefs.getString("id", "").orEmpty(), token)
    }

    private suspend fun ask(setup: Setup, method: String, path: String, body: JSONObject?): JSONObject {
        val http = client?.takeIf { it.first == setup.fingerprint }?.second ?: PinnedTls.newClient(setup.fingerprint).newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).pingInterval(0, TimeUnit.SECONDS).build()
            .also { client = setup.fingerprint to it }
        suspend fun at(address: String): Pair<Int, String> {
            val request = Request.Builder().url("https://$address:${setup.port}$path")
                .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
            if (setup.id.isNotEmpty()) request.header("Authorization", "Pairly ${setup.id}:${setup.token}")
            return http.newCall(request.build()).await().also { lastAddress = address }
        }
        // At home and away the PC has different addresses. Looking goes to all at once; anything else only to one at a time.
        val (status, text) = if (method == "GET") race(setup.addresses, ::at)
        else lastAddress?.takeIf { it in setup.addresses }?.let { at(it) }
            ?: setup.addresses.firstNotNullOfOrNull { try { at(it) } catch (_: Failure) { null } } ?: throw Failure(Problem.Unreachable)
        when (status) {
            200 -> return runCatching { JSONObject(text) }.getOrNull() ?: throw Failure(Problem.Answer)
            401, 403 -> throw Failure(Problem.Removed)
            429 -> throw Failure(Problem.Blocked)
            else -> throw Failure(Problem.Answer)
        }
    }

    /** The first of [addresses] that works; the certificate makes sure it is the right PC. */
    private suspend fun <T> race(addresses: List<String>, attempt: suspend (String) -> T): T = coroutineScope {
        val results = Channel<Result<T>>(addresses.size)
        addresses.forEach { address -> launch { results.send(try { Result.success(attempt(address)) } catch (e: IOException) { Result.failure(e) }) } }
        repeat(addresses.size) {
            results.receive().onSuccess { found -> coroutineContext.cancelChildren(); return@coroutineScope found }
        }
        throw Failure(Problem.Unreachable)
    }

    private suspend fun Call.await(): Pair<Int, String> = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (waiting.isActive) waiting.resumeWithException(Failure(Problem.Unreachable)) }
            override fun onResponse(call: Call, response: Response) {
                val answer = runCatching { response.use { it.code to it.body!!.source().apply { request(MAX_ANSWER) }.buffer.snapshot().utf8() } }
                if (waiting.isActive) answer.fold({ waiting.resume(it) }, { waiting.resumeWithException(Failure(Problem.Unreachable)) })
            }
        })
    }

    private fun createKey(alias: String): ByteArray {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setAlgorithmParameterSpec(RSAKeyGenParameterSpec(3072, RSAKeyGenParameterSpec.F4))
            .setDigests(KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)
            // A fingerprint added later could be somebody else's.
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
            initialize(spec.build())
            generateKeyPair().public.encoded
        }
    }

    private const val MAX_ANSWER = 16_384L
    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun prefs(context: Context) = context.getSharedPreferences("continuity_remote", Context.MODE_PRIVATE)
}
