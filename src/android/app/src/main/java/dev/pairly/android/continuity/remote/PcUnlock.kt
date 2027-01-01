package dev.pairly.android.continuity.remote

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.annotation.RequiresApi
import dev.pairly.android.R
import dev.pairly.android.continuity.link.LinkDiagnostics
import dev.pairly.android.continuity.link.PcHelper
import dev.pairly.android.continuity.link.RemoteLink
import dev.pairly.android.continuity.ui.ContinuityNotifications
import dev.pairly.android.ui.tr
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Unlocking the PC with this phone's fingerprint, and setting that up. */
object PcUnlock {
    sealed interface State {
        data object Idle : State
        data object Working : State
        data class Failed(val text: String) : State
    }

    /** Android or the user said no; [said] is Android's own explanation, null when the user simply closed the prompt. */
    private class NoFingerprint(val said: String?) : Exception()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stateFlow = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = stateFlow.asStateFlow()

    /** The wait the prompt has opened for by itself; closing it must not open it again. */
    private var askedFor = 0L

    fun startOnce(activity: Activity, since: Long) {
        if (askedFor == since) return
        askedFor = since
        start(activity)
    }

    fun start(activity: Activity) {
        if (stateFlow.value == State.Working) return
        stateFlow.value = State.Working
        ContinuityNotifications.cancelUnlock(activity)
        scope.launch {
            stateFlow.value = try {
                val seen = PcHelper.look(activity)
                if (seen.session == PcHelper.Session.Unlocked) State.Idle
                else {
                    val key = open(activity, seen.wrappedKey, R.string.unlock_prompt_detail)
                    val outcome = try { PcHelper.unlock(activity, key) } finally { key.fill(0) }
                    LinkDiagnostics.record("remote.unlock", outcome)
                    when (outcome) {
                        "done", "already" -> { PcPower.onUnlocked(); State.Idle }
                        "password" -> State.Failed(activity.tr(R.string.unlock_password))
                        "refused" -> State.Failed(activity.tr(R.string.unlock_refused))
                        "no-screen" -> State.Failed(activity.tr(R.string.unlock_no_screen))
                        else -> State.Failed(activity.tr(R.string.unlock_again))
                    }
                }
            } catch (e: CancellationException) {
                stateFlow.value = State.Idle
                throw e
            } catch (e: Exception) {
                reason(activity, e)?.let { State.Failed(it) } ?: State.Idle
            }
        }
    }

    /** Null when it worked, else what to tell. Ends with a fingerprint, so that what fails does so at home. */
    suspend fun enroll(activity: Activity, link: RemoteLink): String? {
        if (!canUse(activity)) return activity.tr(R.string.unlock_no_fingerprint)
        try {
            withContext(Dispatchers.IO) { PcHelper.enroll(activity, link) }
        } catch (e: PcHelper.Failure) {
            return if (e.problem == PcHelper.Problem.Removed) activity.tr(R.string.unlock_code_over) else reason(activity, e)
        } catch (e: GeneralSecurityException) {
            return activity.tr(R.string.unlock_no_key)
        }
        return try {
            open(activity, PcHelper.look(activity).wrappedKey, R.string.unlock_prompt_check).fill(0)
            null
        } catch (e: NoFingerprint) {
            e.said
        } catch (e: PcHelper.Failure) {
            reason(activity, e)
        } catch (e: GeneralSecurityException) {
            activity.tr(R.string.unlock_no_key)
        }
    }

    fun canUse(context: Context): Boolean = Build.VERSION.SDK_INT >= 29 && context.getSystemService(BiometricManager::class.java).let {
        if (Build.VERSION.SDK_INT >= 30) it.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        else @Suppress("DEPRECATION") (it.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS)
    }

    /** What shows Pairly Remote that the owner of this phone is there. Works once. */
    internal suspend fun key(activity: Activity, title: Int, detail: Int): ByteArray = open(activity, PcHelper.look(activity).wrappedKey, detail, title)

    private suspend fun open(activity: Activity, wrapped: ByteArray, detail: Int, title: Int = R.string.unlock_prompt_title): ByteArray {
        if (Build.VERSION.SDK_INT < 29) throw NoFingerprint(activity.tr(R.string.unlock_no_fingerprint))
        val cipher = prompt(activity, PcHelper.cipher(activity), title, detail)
        return withContext(Dispatchers.Default) { cipher.doFinal(wrapped) }
    }

    @RequiresApi(29)
    private suspend fun prompt(activity: Activity, cipher: Cipher, title: Int, detail: Int): Cipher {
        val result = suspendCancellableCoroutine<Result<Cipher>> { waiting ->
            val stop = CancellationSignal()
            waiting.invokeOnCancellation { stop.cancel() }
            fun done(result: Result<Cipher>) { if (waiting.isActive) waiting.resume(result) }
            val executor = activity.mainExecutor
            BiometricPrompt.Builder(activity).setTitle(activity.tr(title)).setSubtitle(activity.tr(detail))
                .setNegativeButton(activity.tr(R.string.action_cancel), executor) { _, _ -> done(Result.failure(NoFingerprint(null))) }
                .setConfirmationRequired(false)
                .apply { if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG) }
                .build()
                .authenticate(BiometricPrompt.CryptoObject(cipher), stop, executor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) =
                        done(result.cryptoObject?.cipher?.let { Result.success(it) } ?: Result.failure(NoFingerprint(null)))

                    override fun onAuthenticationError(code: Int, text: CharSequence?) =
                        done(Result.failure(NoFingerprint(text?.toString()?.takeIf { code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED })))
                })
        }
        return result.getOrThrow()
    }

    internal fun reason(context: Context, problem: Exception): String? = when (problem) {
        is NoFingerprint -> problem.said
        is KeyPermanentlyInvalidatedException -> context.tr(R.string.unlock_new_fingerprints)
        is PcHelper.Failure -> context.tr(when (problem.problem) {
            PcHelper.Problem.Unreachable -> R.string.unlock_unreachable
            PcHelper.Problem.Removed -> R.string.unlock_removed
            PcHelper.Problem.Blocked -> R.string.unlock_blocked
            PcHelper.Problem.Answer -> R.string.unlock_again
        })
        else -> { LinkDiagnostics.record("remote.unlock", problem.javaClass.simpleName); context.tr(R.string.unlock_again) }
    }
}
