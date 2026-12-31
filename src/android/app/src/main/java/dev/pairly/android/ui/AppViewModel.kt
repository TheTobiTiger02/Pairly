package dev.pairly.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.pairly.android.BuildConfig
import dev.pairly.android.R
import dev.pairly.android.features.clipboard.ClipboardRelay
import dev.pairly.android.features.clipboard.ClipboardSyncController
import dev.pairly.android.features.shizuku.ShizukuGrants
import dev.pairly.android.features.shizuku.ShizukuHelper
import dev.pairly.android.features.sync.FeatureSyncController
import dev.pairly.android.features.update.ReleaseNotes
import dev.pairly.android.features.update.isNewerVersion
import dev.pairly.android.network.ConnectionPhase
import dev.pairly.android.network.ConnectionSettings
import dev.pairly.android.network.ConnectionState
import dev.pairly.android.network.DiscoveredPc
import dev.pairly.android.network.LanDiscovery
import dev.pairly.android.network.PairingLink
import dev.pairly.android.network.PairlyConnection
import dev.pairly.android.network.PairlyConnectionService
import dev.pairly.android.ui.features.PermissionSnapshot
import dev.pairly.android.ui.onboarding.OnboardingStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How one Power mode feature stands right now. */
enum class PowerFeature { Working, Ready, Off, Problem, Starting, WaitingForPc }

/** Power mode (Shizuku), as the guide and the status cards show it. */
data class ShizukuStatus(
    val developerOptions: Boolean = false,
    /** The guide's Wireless debugging step: on now, or no longer needed because Shizuku runs. */
    val wirelessDebugging: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    val allowed: Boolean = false,
    val hasRunBefore: Boolean = false,
    val startsOnBoot: Boolean = false,
    /** Wireless debugging is switched on right now. */
    val wirelessDebuggingOn: Boolean = false,
    /** The user's setting: switch Wireless debugging off whenever Shizuku runs. */
    val turnOffWirelessDebugging: Boolean = true,
    /** Pairly's helper has started and answered since Shizuku came up. */
    val helperWorking: Boolean = false,
    val helperFailed: Boolean = false,
    /** A feature is using the helper right now. */
    val helperInUse: Boolean = false,
    val clipboardSyncEnabled: Boolean = true,
    val skipPromptWanted: Boolean = true,
    val skipPromptActive: Boolean = false
) {
    val ready: Boolean get() = installed && running && allowed
    val working: Boolean get() = ready && !helperFailed

    val clipboard: PowerFeature get() = when {
        !clipboardSyncEnabled -> PowerFeature.Off
        helperFailed -> PowerFeature.Problem
        helperInUse -> PowerFeature.Working
        helperWorking -> PowerFeature.WaitingForPc
        else -> PowerFeature.Starting
    }

    val mirrorPrompt: PowerFeature get() = when {
        !skipPromptWanted -> PowerFeature.Off
        skipPromptActive -> PowerFeature.Working
        helperFailed -> PowerFeature.Problem
        else -> PowerFeature.Starting
    }

    val input: PowerFeature get() = when {
        helperFailed -> PowerFeature.Problem
        helperWorking -> PowerFeature.Ready
        else -> PowerFeature.Starting
    }
}

data class ConnectionDetails(
    val endpoint: String = "",
    val protocolVersion: Int = 0,
    val hostId: String = "",
    val secure: Boolean = false,
    val rejectedReason: String = ""
)

data class AppState(
    val connection: ConnectionState = ConnectionState(ConnectionPhase.Disconnected, ""),
    val hasPairing: Boolean = false,
    val pcName: String = "",
    val autoConnect: Boolean = true,
    val details: ConnectionDetails = ConnectionDetails(),
    val permissions: PermissionSnapshot = PermissionSnapshot(),
    val shizuku: ShizukuStatus = ShizukuStatus(),
    val clipboardSyncEnabled: Boolean = true,
    val discoveredPcs: List<DiscoveredPc> = emptyList(),
    val isDiscovering: Boolean = false
)

data class WhatsNew(val version: String, val notes: List<String>)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<Application>()
    private val settings = ConnectionSettings(application)
    private val clipboard = ClipboardRelay(application)
    val preferences = UiPreferences.get(application)

    private val mutableState = MutableStateFlow(readState())
    val state: StateFlow<AppState> = mutableState.asStateFlow()

    private val mutableWhatsNew = MutableStateFlow<WhatsNew?>(null)
    val whatsNew: StateFlow<WhatsNew?> = mutableWhatsNew.asStateFlow()

    private val removeListener = PairlyConnection.addStateListener { connection ->
        mutableState.update {
            it.copy(
                connection = connection,
                hasPairing = settings.trustKey.isNotBlank(),
                pcName = settings.pcDisplayName,
                details = readDetails()
            )
        }
    }

    init {
        PairlyConnection.deviceId = settings.deviceId
        PairlyConnection.host = settings.endpoint
        ShizukuHelper.init(application)
        dev.pairly.android.features.mirror.ScreenCaptureAccess.ensure(application)
        if (settings.autoConnectEnabled && settings.trustKey.isNotBlank()) {
            PairlyConnectionService.startConnect(application)
        }
        viewModelScope.launch { ShizukuHelper.helperState.collect { refresh() } }
        viewModelScope.launch { ShizukuHelper.status.collect { refresh() } }
        viewModelScope.launch { ShizukuHelper.helperCheck.collect { refresh() } }
        viewModelScope.launch { dev.pairly.android.features.mirror.ScreenCaptureAccess.allowedState.collect { refresh() } }
        checkWhatsNew()
    }

    override fun onCleared() {
        removeListener()
    }

    private fun readState(): AppState = AppState(
        connection = PairlyConnection.connectionState,
        hasPairing = settings.trustKey.isNotBlank(),
        pcName = settings.pcDisplayName,
        autoConnect = settings.autoConnectEnabled,
        details = readDetails(),
        permissions = PermissionSnapshot.read(app),
        shizuku = readShizuku(),
        clipboardSyncEnabled = settings.clipboardSyncEnabled
    )

    private fun readDetails() = ConnectionDetails(
        endpoint = settings.endpoint,
        protocolVersion = settings.protocolVersion,
        hostId = settings.hostId,
        secure = settings.useTls,
        rejectedReason = settings.rejectedPairingReason
    )

    private fun readShizuku(): ShizukuStatus {
        val shizuku = ShizukuHelper.status.value
        val developer = runCatching {
            android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        }.getOrDefault(false)
        return ShizukuStatus(
            developerOptions = developer || shizuku.running,
            wirelessDebugging = shizuku.wirelessDebuggingOn || shizuku.running,
            installed = shizuku.installed,
            running = shizuku.running,
            allowed = shizuku.allowed,
            hasRunBefore = shizuku.hasRunBefore,
            startsOnBoot = shizuku.startsOnBoot,
            wirelessDebuggingOn = shizuku.wirelessDebuggingOn,
            turnOffWirelessDebugging = settings.wirelessDebuggingOffWithShizuku,
            helperWorking = ShizukuHelper.helperCheck.value == ShizukuHelper.HelperCheck.Working,
            helperFailed = ShizukuHelper.helperCheck.value == ShizukuHelper.HelperCheck.Failed,
            helperInUse = ShizukuHelper.helperState.value == dev.pairly.android.features.shizuku.ShizukuHelperLifecycle.State.Ready,
            clipboardSyncEnabled = settings.clipboardSyncEnabled,
            skipPromptWanted = dev.pairly.android.features.mirror.ScreenCaptureAccess.wanted(app),
            skipPromptActive = dev.pairly.android.features.mirror.ScreenCaptureAccess.isAllowed(app)
        )
    }

    /** Re-reads permissions and settings; called whenever the app comes back to the foreground. */
    fun refresh() {
        ShizukuHelper.refresh()
        FeatureSyncController.sendDeviceStateIfChanged(app)
        mutableState.update {
            it.copy(
                hasPairing = settings.trustKey.isNotBlank(),
                pcName = settings.pcDisplayName,
                autoConnect = settings.autoConnectEnabled,
                details = readDetails(),
                permissions = PermissionSnapshot.read(app),
                shizuku = readShizuku(),
                clipboardSyncEnabled = settings.clipboardSyncEnabled
            )
        }
    }

    fun discover() {
        if (mutableState.value.isDiscovering) return
        mutableState.update { it.copy(isDiscovering = true) }
        val paired = settings.trustKey.isNotBlank()
        if (!paired) PairlyConnection.updateState(ConnectionPhase.Discovering, LocaleText.of(app).getString(R.string.status_finding_pcs))
        viewModelScope.launch {
            val found = LanDiscovery.discoverPcs(timeoutMs = 2_500)
            mutableState.update { it.copy(discoveredPcs = found, isDiscovering = false) }
            if (!paired && found.isEmpty()) {
                PairlyConnection.updateState(ConnectionPhase.Disconnected, LocaleText.of(app).getString(R.string.status_no_pcs))
            } else if (!paired) {
                PairlyConnection.updateState(ConnectionPhase.Disconnected, "")
            }
        }
    }

    fun pair(pc: DiscoveredPc, code: String) = PairlyConnectionService.startPair(app, pc, code)

    fun pairWithLink(link: PairingLink) =
        PairlyConnectionService.startPair(app, link.toDiscoveredPc(link.addresses.first()), link.code, link.addresses)

    fun rememberManualAddress(value: String) = settings.rememberManualEndpoint(value)

    val savedManualAddress: String get() = settings.host

    fun reconnect() = PairlyConnectionService.startConnect(app, userRetry = true)

    fun forget() {
        PairlyConnectionService.forget(app)
        preferences.update { it.copy(onboardingDone = false, onboardingStep = OnboardingStep.Pair) }
    }

    fun setAutoConnect(enabled: Boolean) {
        settings.autoConnectEnabled = enabled
        if (enabled) reconnect()
        refresh()
    }

    fun setClipboardSync(enabled: Boolean) {
        settings.clipboardSyncEnabled = enabled
        PairlyConnectionService.clipboardSettingsChanged(app)
        refresh()
    }

    fun syncNow() = FeatureSyncController.syncAll(app)

    fun setTurnOffWirelessDebugging(enabled: Boolean) {
        settings.wirelessDebuggingOffWithShizuku = enabled
        ShizukuHelper.refresh()
        refresh()
    }

    /**
     * Power mode's one tap: grants every permission Pairly still lacks through Shizuku, then
     * reports how many features were switched on.
     */
    fun grantAllWithShizuku(done: (granted: Int) -> Unit = {}) {
        val missing = mutableState.value.permissions.missing.map { it.key }.filter { it in ShizukuGrants.keys }
        if (missing.isEmpty()) { done(0); return }
        ShizukuHelper.grant(app, missing) { granted ->
            refresh()
            done(granted.size)
        }
    }

    fun readClipboard(): String = clipboard.readFocusedText().orEmpty()

    fun sendClipboard(text: String): Boolean = ClipboardSyncController.sendPhoneClipboard(app, text)

    fun updatePrefs(change: (UiPrefs) -> UiPrefs) = preferences.update(change)

    private fun checkWhatsNew() {
        val current = BuildConfig.VERSION_NAME
        if (current.contains("-")) return // development build
        val lastSeen = preferences.current.lastSeenVersion
        if (lastSeen.isBlank() && settings.trustKey.isBlank()) {
            // Fresh install: onboarding explains everything; remember the version for next time.
            preferences.update { it.copy(lastSeenVersion = current) }
            return
        }
        // A paired phone without a remembered version updated from a release before this screen existed.
        if (lastSeen.isNotBlank() && !isNewerVersion(current, lastSeen)) return
        viewModelScope.launch {
            val notes = ReleaseNotes.fetch(current) ?: return@launch
            mutableWhatsNew.value = WhatsNew(current, notes)
        }
    }

    /** The notes for the installed version, on request. */
    fun openWhatsNew(unavailable: () -> Unit) {
        val version = BuildConfig.VERSION_NAME.substringBefore('-')
        viewModelScope.launch {
            val notes = ReleaseNotes.fetch(version)
            if (notes == null) unavailable() else mutableWhatsNew.value = WhatsNew(version, notes)
        }
    }

    fun setFeature(feature: dev.pairly.android.ui.features.Feature, on: Boolean) {
        dev.pairly.android.features.sync.FeatureSwitches.set(app, feature, on)
        refresh()
    }

    fun dismissWhatsNew() {
        mutableWhatsNew.value?.let { shown -> preferences.update { it.copy(lastSeenVersion = shown.version) } }
        mutableWhatsNew.value = null
    }
}
