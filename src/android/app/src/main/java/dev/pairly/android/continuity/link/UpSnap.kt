package dev.pairly.android.continuity.link

import android.content.Context

/** The UpSnap server that turns the PC on, as set up on this phone. The password is kept encrypted by the phone's keystore. */
object UpSnap {
    data class Setup(val address: String, val login: String, val password: String, val deviceId: String, val deviceName: String)

    private val secret = KeystoreText("pairly_upsnap")

    fun isSetUp(context: Context): Boolean = prefs(context).contains("password")

    fun setup(context: Context): Setup? {
        val prefs = prefs(context)
        val password = prefs.getString("password", null)?.let(secret::decrypt) ?: return null
        return Setup(prefs.getString("address", "").orEmpty(), prefs.getString("login", "").orEmpty(), password,
            prefs.getString("deviceId", "").orEmpty(), prefs.getString("deviceName", "").orEmpty())
    }

    /** False when the phone can't encrypt the password; nothing is kept then. */
    fun save(context: Context, setup: Setup): Boolean {
        val password = secret.encrypt(setup.password) ?: return false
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

    private fun prefs(context: Context) = context.getSharedPreferences("continuity_upsnap", Context.MODE_PRIVATE)
}
