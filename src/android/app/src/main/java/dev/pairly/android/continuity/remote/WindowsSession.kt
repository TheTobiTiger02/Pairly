package dev.pairly.android.continuity.remote

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.annotation.Keep
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.pairly.android.continuity.Access
import dev.pairly.android.continuity.ContinuitySession
import dev.pairly.android.continuity.link.Link
import java.util.concurrent.atomic.AtomicBoolean

/** FreeRDP owns NLA and the Windows session. Pairly owns all video, control and app selection. */
@Keep
internal class WindowsSession private constructor(private val activity: Activity) {
    init {
        // WinPR resolves its configuration directory before it creates an RDP context.
        android.system.Os.setenv("HOME", activity.noBackupFilesDir.absolutePath, false)
    }
    private val stopped = AtomicBoolean()
    private var announced = false

    private external fun connect(host: ByteArray, user: ByteArray, domain: ByteArray,
        password: ByteArray, pin: ByteArray): Boolean

    @Keep
    private fun keepSession(connected: Boolean): Boolean {
        if (stopped.get()) return false
        if (connected && !announced) {
            announced = true
            main.postDelayed({
                if (current === this && !stopped.get() && !activity.isFinishing && !activity.isDestroyed)
                    RemoteViews.choose(activity)
            }, 2000)
        }
        return true
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private var current: WindowsSession? = null
        var active by mutableStateOf(false)
            private set
        private val available by lazy { runCatching { System.loadLibrary("pairly_rdp") }.isSuccess }

        fun disconnect() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                main.post { disconnect() }
                return
            }
            current?.stopped?.set(true)
            current = null
            active = false
        }

        internal fun privateRoute(address: String): Boolean {
            val parts = address.split('.')
            if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 || it.toInt().toString() != it }) return false
            val (a, b) = parts.map(String::toInt)
            return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127
        }

        fun prompt(activity: Activity, machine: String, fingerprint: String) {
            fun tell(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
            val address = Link.pcAddress
            val host = Link.hostId
            val pin = runCatching { Base64.decode(fingerprint, Base64.NO_WRAP) }.getOrNull()
            if (pin?.size != 32 || !privateRoute(address)) return tell("Connect through your home network or Tailscale to sign in.")
            if (!available) return tell("Windows sign-in is unavailable on this build.")
            if (current != null) return tell("Waiting for Windows. Open Desktop and apps again when ready.")
            val fields = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                setPadding(48, 0, 48, 0)
            }
            val name = EditText(activity).apply {
                hint = "Windows username or domain\\user"
                isSingleLine = true
                isSaveEnabled = false
            }
            val password = EditText(activity).apply {
                hint = "Windows password"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                isSaveEnabled = false
            }
            fields.addView(name)
            fields.addView(password)
            val dialog = AlertDialog.Builder(activity).setTitle("Sign in to $machine")
                .setMessage("Use the account running Pairly. Windows may disconnect the local screen. Your password goes directly to Windows via Remote Desktop.")
                .setView(fields).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Sign in") { _, _ ->
                    val grants = ContinuitySession.grants
                    if (!Link.isReady || Link.hostId != host || Link.pcAddress != address || current != null ||
                        grants and Access.SIGN_IN == 0 || grants and Access.REMOTE == 0) return@setPositiveButton
                    val login = name.text.toString().trim()
                    val account = login.substringAfter('\\')
                    val domain = login.substringBefore('\\', if ('@' in login) "" else machine)
                    if (account.isBlank() || password.text.isEmpty()) return@setPositiveButton tell("Enter a username and password.")
                    val encoded = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(password.text))
                    val secret = ByteArray(encoded.remaining())
                    encoded.get(secret)
                    if (encoded.hasArray()) encoded.array().fill(0)
                    password.text.clear()
                    val session = WindowsSession(activity)
                    current = session
                    active = true
                    tell("Connecting to Windows…")
                    Thread({
                        val ok = try {
                            session.connect(address.toByteArray(), account.toByteArray(), domain.toByteArray(), secret, pin)
                        } catch (_: UnsatisfiedLinkError) { false }
                        finally { secret.fill(0) }
                        main.post {
                            if (current === session) {
                                disconnect()
                                if (!activity.isDestroyed) tell(if (ok) "Windows session ended." else
                                    "Couldn’t sign in. Check your Windows account, certificate and Remote Desktop access.")
                            }
                        }
                    }, "Pairly Windows session").start()
                }.create()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.setOnDismissListener { password.text.clear() }
            dialog.show()
        }
    }
}
