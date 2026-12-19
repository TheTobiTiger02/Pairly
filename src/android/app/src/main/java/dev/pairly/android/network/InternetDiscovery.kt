package dev.pairly.android.network

import android.content.Context
import dev.pairly.android.continuity.options
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

internal object InternetDiscovery {
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(3, TimeUnit.SECONDS).build()
    }

    fun publicAddress(address: String): Boolean {
        val parts = address.split('.')
        if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 || it.toInt().toString() != it }) return false
        val (a, b) = parts.map(String::toInt)
        return a in 1..223 && a != 10 && a != 127 && !(a == 169 && b == 254) &&
            !(a == 172 && b in 16..31) && !(a == 192 && b in listOf(0, 168)) &&
            !(a == 100 && b in 64..127) && !(a == 198 && b in 18..19)
    }

    fun lookup(context: Context, host: String, secret: String): EndpointCandidate? {
        val url = options(context).getString("discovery/$host", null) ?: return null
        if (secret.isBlank() || !url.startsWith("https://")) return null
        val key = MessageDigest.getInstance("SHA-256").digest(("Pairly discovery v1/" + secret).toByteArray())
            .joinToString("") { "%02X".format(it) }
        return runCatching {
            val request = Request.Builder().url(url).header("Pairly-Key", key).build()
            http.newCall(request).execute().use { reply ->
                if (!reply.isSuccessful) return null
                val address = reply.peekBody(16).string()
                if (publicAddress(address)) EndpointCandidate(address, 7818, "internet", 1) else null
            }
        }.getOrNull()
    }
}
