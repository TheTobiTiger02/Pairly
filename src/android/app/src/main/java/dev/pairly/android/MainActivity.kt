package dev.pairly.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import dev.pairly.android.ui.features.restrictedNow
import dev.pairly.android.ui.features.RestrictedState
import dev.pairly.android.ui.features.RestrictedSettings
import dev.pairly.android.ui.features.AccessibilityRoute
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.pairly.android.features.shizuku.ShizukuHelper
import dev.pairly.android.features.clipboard.ClipboardSyncController
import dev.pairly.android.features.mirror.MirrorConsentGate
import dev.pairly.android.features.notifications.NotificationRelayService
import dev.pairly.android.features.sync.FeaturePermissionState
import dev.pairly.android.features.sync.FeatureSyncController
import dev.pairly.android.network.BatteryOptimizationPrompt
import dev.pairly.android.network.PairingLink
import dev.pairly.android.ui.AppViewModel
import dev.pairly.android.ui.FeatureActions
import dev.pairly.android.ui.Links
import dev.pairly.android.ui.LocalFeatureActions
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.PairlyApp
import dev.pairly.android.ui.ShizukuAction
import dev.pairly.android.ui.features.Feature

class MainActivity : ComponentActivity(), FeatureActions {
    // A pairly://pair link the activity was opened with, until the UI has handled it.
    private var incomingPairingLink by mutableStateOf<String?>(null)
    private var language by mutableStateOf(LocaleText.Language.System)
    private val viewModel: AppViewModel by viewModels()
    // The user left for App info to allow restricted settings; see retryAfterAppInfo.
    private var retryOnReturn = false

    private val photosPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        rememberAsked(grants.keys)
        FeaturePermissionState.rememberPhotoResult(this, FeaturePermissionState.hasPhotoAccess(this))
        afterPermissionResult()
    }
    private val smsPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val granted = grants.values.all { it }
        // Denied without the user having answered a dialog: Android refused it itself (it shows its
        // own "App was denied access" notice). That is not the user saying no. Setup shows the
        // App info steps, and Pairly asks again when the user comes back from there.
        val blockedByAndroid = !granted && Feature.Messages.restrictedNow &&
            RestrictedSettings.state(this) != RestrictedState.Allowed &&
            grants.keys.none { shouldShowRequestPermissionRationale(it) || askedBefore(it) }
        if (blockedByAndroid) {
            RestrictedSettings.markAttempted(this, Feature.Messages)
        } else {
            rememberAsked(grants.keys)
            FeaturePermissionState.rememberSmsResult(this, granted)
        }
        afterPermissionResult()
    }
    private val postNotificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        FeaturePermissionState.postNotificationPermission()?.let { rememberAsked(setOf(it)) }
        FeaturePermissionState.rememberPostNotificationsResult(this, granted)
        afterPermissionResult()
    }
    private val legacyStoragePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        afterPermissionResult()
    }
    private val callPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        rememberAsked(grants.keys)
        afterPermissionResult()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleText.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        language = LocaleText.language(this)
        RestrictedSettings.load(this)
        if (savedInstanceState == null) {
            incomingPairingLink = intent.pairingLink()
            handleShortcut(intent)
        }
        setContent {
            CompositionLocalProvider(LocalFeatureActions provides this) {
                PairlyApp(
                    viewModel = viewModel,
                    language = language,
                    onLanguage = ::changeLanguage,
                    incomingPairingLink = incomingPairingLink,
                    onPairingLinkHandled = { incomingPairingLink = null }
                )
            }
        }
    }

    private fun changeLanguage(next: LocaleText.Language) {
        if (next == language) return
        LocaleText.setLanguage(this, next)
        language = next
        // Android 13+ applies per-app languages itself (and recreates the activity).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) recreate()
    }

    private fun afterPermissionResult() {
        FeatureSyncController.syncAll(this)
        viewModel.refresh()
    }

    // --- FeatureActions -------------------------------------------------------------------------

    override fun enable(feature: Feature) {
        if (feature != Feature.Messages && feature.restrictedNow && RestrictedSettings.state(this) == RestrictedState.Blocked) {
            RestrictedSettings.markAttempted(this, feature)
        }
        when (feature) {
            Feature.AppAlerts -> {
                val permission = FeaturePermissionState.postNotificationPermission()
                if (permission != null && !deniedForGood(permission)) postNotificationPermissionLauncher.launch(permission)
                else openAppNotificationSettings()
            }
            Feature.Notifications -> openNotificationAccess()
            Feature.Messages -> {
                val permissions = FeaturePermissionState.smsRequestPermissions()
                if (permissions.any(::deniedForGood)) openAppInfo() else smsPermissionLauncher.launch(permissions)
            }
            Feature.Calls -> {
                val permissions = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE)
                if (permissions.any(::deniedForGood)) openAppInfo() else callPermissionLauncher.launch(permissions)
            }
            Feature.Photos -> {
                val permissions = FeaturePermissionState.photoPermissions(this)
                if (permissions.any(::deniedForGood)) openAppInfo() else photosPermissionLauncher.launch(permissions)
            }
            Feature.Files -> requestAllFilesAccess()
            Feature.RemoteControl -> openAccessibilitySettings()
            Feature.Mirroring -> {
                val opened = start(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                // Since Android 11 this opens the list of all apps, not Pairly's own switch.
                if (opened && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Settings.canDrawOverlays(this)) {
                    android.widget.Toast.makeText(this, LocaleText.of(this).getString(R.string.feature_mirror_step2), android.widget.Toast.LENGTH_LONG).show()
                }
            }
            Feature.Background -> {
                // Already exempt from Android's battery optimization? Then the remaining risk on a
                // Galaxy is One UI's own sleeping apps list, which isIgnoringBatteryOptimizations() can't see.
                if (BatteryOptimizationPrompt.isExempt(this) && BatteryOptimizationPrompt.isOneUi()) {
                    BatteryOptimizationPrompt.openOneUiSleepingApps(this)
                } else {
                    BatteryOptimizationPrompt.requestExemption(this)
                }
            }
            Feature.Clipboard -> shizuku(ShizukuAction.OpenShizuku)
        }
    }

    override fun openPermission(feature: Feature) {
        when (feature) {
            Feature.Messages, Feature.Calls, Feature.Photos -> openAppInfo()
            Feature.AppAlerts -> openAppNotificationSettings()
            Feature.Background -> if (!start(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) openAppInfo()
            Feature.Files -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) requestAllFilesAccess() else openAppInfo()
            else -> enable(feature)
        }
    }

    /** A permission Android will no longer show a dialog for: only App info can grant it now. */
    private fun deniedForGood(permission: String): Boolean {
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) return false
        return askedBefore(permission) && !shouldShowRequestPermissionRationale(permission)
    }

    private fun askedBefore(permission: String): Boolean =
        getSharedPreferences(PREFS_ASKED, MODE_PRIVATE).getBoolean(permission, false)

    /** The user answered Android's dialog for these, so a later silent denial means "don't ask again". */
    private fun rememberAsked(permissions: Collection<String>) {
        val asked = getSharedPreferences(PREFS_ASKED, MODE_PRIVATE).edit()
        permissions.forEach { asked.putBoolean(it, true) }
        asked.apply()
    }

    /**
     * Back from App info after Android had blocked something: carry on with it, so the user doesn't
     * have to find the button again. If restricted settings still aren't allowed, Android says so
     * again and the steps stay up.
     */
    private fun retryAfterAppInfo() {
        if (!retryOnReturn) return
        retryOnReturn = false
        if (RestrictedSettings.state(this) == RestrictedState.Blocked) return
        val permissions = dev.pairly.android.ui.features.PermissionSnapshot.read(this)
        val next = Feature.setupOrder.firstOrNull { RestrictedSettings.attempted[it] == true && !permissions.isOn(it) }
        RestrictedSettings.clearAttempted(this)
        if (next != null) enable(next)
    }

    override fun shizuku(action: ShizukuAction) {
        when (action) {
            ShizukuAction.OpenAboutPhone -> start(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            ShizukuAction.OpenDeveloperOptions -> start(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            ShizukuAction.GetShizuku -> {
                if (!start(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${ShizukuHelper.PACKAGE}")))) {
                    openUrl(Links.SHIZUKU_DOWNLOAD)
                }
            }
            ShizukuAction.OpenShizuku -> ShizukuHelper.open(this)
            ShizukuAction.AllowPairly -> ShizukuHelper.requestPermission(this)
        }
    }

    override fun openAppInfo() {
        retryOnReturn = RestrictedSettings.attempted.isNotEmpty()
        start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    override fun openUrl(url: String) {
        start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    override fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        start(Intent.createChooser(send, null))
    }

    override val canScanQr: Boolean by lazy {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this) == ConnectionResult.SUCCESS
    }

    override fun scanQr(onLink: (PairingLink) -> Unit, onInvalid: () -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options)
            .startScan()
            .addOnSuccessListener { barcode ->
                val link = PairingLink.parse(barcode.rawValue)
                // The code that sets up unlocking goes the same way as one the camera app read.
                if (dev.pairly.android.continuity.link.RemoteLink.parse(barcode.rawValue) != null) incomingPairingLink = barcode.rawValue
                else if (link != null) onLink(link) else onInvalid()
            }
            // The scanner module can still be downloading or the camera busy; code entry stays available.
            .addOnFailureListener {
                android.widget.Toast.makeText(this, LocaleText.of(this).getString(R.string.scan_failed), android.widget.Toast.LENGTH_LONG).show()
            }
    }

    private fun openNotificationAccess() {
        // Android 11+ can open Pairly's own switch directly instead of the whole list.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val component = android.content.ComponentName(this, NotificationRelayService::class.java).flattenToString()
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
            if (start(detail)) return
        }
        start(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    /** Straight to Pairly's switch where the phone allows it, else as close as possible (see [AccessibilityRoute]). */
    private fun openAccessibilitySettings() {
        for (route in AccessibilityRoute.candidates(this)) {
            try {
                startActivity(route.intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
    }

    private fun openAppNotificationSettings() {
        if (!start(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))) openAppInfo()
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!start(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))) {
                start(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun start(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    // --- Lifecycle ------------------------------------------------------------------------------

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.pairingLink()?.let { incomingPairingLink = it }
        handleShortcut(intent)
    }

    /** Home-screen shortcuts (res/xml/shortcuts.xml). */
    private fun handleShortcut(intent: Intent) {
        val paired = dev.pairly.android.network.ConnectionSettings(this).trustKey.isNotBlank()
        val text = LocaleText.of(this)
        when (intent.action) {
            ACTION_SCAN -> if (canScanQr) {
                // The scanned code goes through the same path as a pairly://pair link from the camera.
                val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
                GmsBarcodeScanning.getClient(this, options).startScan().addOnSuccessListener { barcode ->
                    barcode.rawValue?.let { incomingPairingLink = it }
                }
            }
            ACTION_SEND_CLIPBOARD -> if (paired) {
                startActivity(Intent(this, dev.pairly.android.features.clipboard.ClipboardRelayActivity::class.java))
            } else {
                android.widget.Toast.makeText(this, text.getString(R.string.shortcut_disabled), android.widget.Toast.LENGTH_SHORT).show()
            }
            ACTION_SYNC -> if (paired) {
                FeatureSyncController.syncAll(this)
                android.widget.Toast.makeText(this, text.getString(R.string.shortcut_synced), android.widget.Toast.LENGTH_SHORT).show()
            } else {
                android.widget.Toast.makeText(this, text.getString(R.string.shortcut_disabled), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private companion object {
        const val ACTION_SCAN = "dev.pairly.android.action.SCAN_PAIRING_CODE"
        const val ACTION_SEND_CLIPBOARD = "dev.pairly.android.action.SEND_CLIPBOARD"
        const val ACTION_SYNC = "dev.pairly.android.action.SYNC"
        const val PREFS_ASKED = "pairly_permissions_asked"
    }

    private fun Intent.pairingLink(): String? =
        data?.takeIf { action == Intent.ACTION_VIEW && it.scheme == PairingLink.SCHEME }?.toString()

    override fun onStart() {
        super.onStart()
        FeatureSyncController.syncAll(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ClipboardSyncController.startForegroundSync(this)
        else ClipboardSyncController.stopForegroundSync()
    }

    override fun onResume() {
        super.onResume()
        MirrorConsentGate.onAppVisible(this)
        retryAfterAppInfo()
    }

    override fun onPause() {
        MirrorConsentGate.onAppHidden()
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) dev.pairly.android.continuity.remote.WindowsSession.disconnect()
        super.onDestroy()
    }

    override fun onStop() {
        ClipboardSyncController.stopForegroundSync()
        super.onStop()
    }
}
