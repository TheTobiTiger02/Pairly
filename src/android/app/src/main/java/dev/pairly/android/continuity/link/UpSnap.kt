package dev.pairly.android.continuity.link

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The UpSnap server that turns the PC on, as set up on this phone. The password is kept encrypted by the phone's keystore. */
object UpSnap {
    data class Setup(val address: String, val login: String, val password: String, val deviceId: String, val deviceName: String)

    private const val ALIAS = "pairly_upsnap"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun isSetUp(context: Context): Boolean = prefs(context).contains("password")

    fun setup(context: Context): Setup? {
        val prefs = prefs(context)
        val password = prefs.getString("password", null)?.let(::decrypt) ?: return null
        return Setup(prefs.getString("address", "").orEmpty(), prefs.getString("login", "").orEmpty(), password,
            prefs.getString("deviceId", "").orEmpty(), prefs.getString("deviceName", "").orEmpty())
    }

    /** False when the phone can't encrypt the password; nothing is kept then. */
    fun save(context: Context, setup: Setup): Boolean {
        val password = encrypt(setup.password) ?: return false
        prefs(context).edit().putString("address", setup.address).putString("login", setup.login).putString("password", password)
            .putString("deviceId", setup.deviceId).putString("deviceName", setup.deviceName)
            .putString("host", Link.hostId.ifEmpty { null }).apply()
        return true
    }

    fun remove(context: Context) = prefs(context).edit().clear().apply()

    /** Connected to [host]: a setup made for another PC must not turn that one on. */
    fun onHost(context: Context, host: String) {
        val prefs = prefs(context)
        if (!prefs.contains("password")) return
        val own = prefs.getString("host", null)
        if (own == null) prefs.edit().putString("host", host).apply() else if (own != host) remove(context)
    }

    /** Signed in and ready to ask about the PC. Blocking. */
    fun connect(setup: Setup): UpSnapClient = UpSnapClient(setup.address).apply { signIn(setup.login, setup.password) }

    private fun encrypt(text: String): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }.getOrNull()

    private fun decrypt(text: String): String? = runCatching {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("continuity_upsnap", Context.MODE_PRIVATE)
}
