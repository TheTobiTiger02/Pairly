package dev.pairly.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.PcStatePayload
import dev.pairly.android.continuity.protocol.Playback
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.continuity.remote.PcPower
import dev.pairly.android.continuity.remote.PcWindowsContent
import dev.pairly.android.continuity.remote.RemoteContent
import dev.pairly.android.continuity.remote.RemoteState
import dev.pairly.android.continuity.remote.RemoteViews
import dev.pairly.android.continuity.ui.ActivityCard
import dev.pairly.android.continuity.ui.ContinueScreen
import dev.pairly.android.continuity.ui.ContinueSettingsScreen
import dev.pairly.android.continuity.ui.RemoteControl
import dev.pairly.android.features.clipboard.RecentClips
import dev.pairly.android.features.files.IncomingFile
import dev.pairly.android.features.files.IncomingFiles
import dev.pairly.android.network.ConnectionCheck.Outcome
import dev.pairly.android.network.ConnectionCheck.Step
import dev.pairly.android.network.ConnectionCheck.Verdict
import dev.pairly.android.network.ConnectionPhase
import dev.pairly.android.network.ConnectionState
import dev.pairly.android.network.DiscoveredPc
import dev.pairly.android.ui.components.PairlyBackground
import dev.pairly.android.ui.features.Feature
import dev.pairly.android.ui.features.FeatureDetailCallbacks
import dev.pairly.android.ui.features.FeatureDetailScreen
import dev.pairly.android.ui.features.FeaturesScreen
import dev.pairly.android.ui.features.PairScreen
import dev.pairly.android.ui.features.PermissionSnapshot
import dev.pairly.android.ui.features.PowerScreen
import dev.pairly.android.ui.features.RestrictedSettings
import dev.pairly.android.ui.features.RestrictedState
import dev.pairly.android.ui.features.ShizukuGuideScreen
import dev.pairly.android.ui.help.CheckResult
import dev.pairly.android.ui.help.HelpCallbacks
import dev.pairly.android.ui.help.HelpScreen
import dev.pairly.android.ui.navigation.MainShell
import dev.pairly.android.ui.navigation.ShellCallbacks
import dev.pairly.android.ui.onboarding.OnboardingScreen
import dev.pairly.android.ui.onboarding.OnboardingStep
import dev.pairly.android.ui.onboarding.PairingCallbacks
import dev.pairly.android.ui.settings.SettingsCallbacks
import dev.pairly.android.ui.settings.SettingsScreen
import dev.pairly.android.ui.theme.Accent
import dev.pairly.android.ui.theme.PairlyTheme
import dev.pairly.android.ui.theme.ThemeMode
import dev.pairly.android.ui.transfers.TransfersScreen
import dev.pairly.android.ui.whatsnew.WhatsNewContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every screen in light and dark mode, plus German and the largest
 * font size, so they can be compared side by side without a phone:
 *
 *   ./gradlew :app:recordRoborazziDebug   → app/build/outputs/roborazzi/<case>/<screen>.png
 *   ./gradlew :app:verifyRoborazziDebug   → fails if a screen changed unexpectedly
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest(private val case: Case) {
    data class Case(
        val mode: ThemeMode,
        val language: String,
        val fontScale: Float = 1f,
        val accent: Accent = Accent.Violet
    ) {
        val folder = "${mode.name.lowercase()}-$language" + (if (accent != Accent.Violet) "-${accent.name.lowercase()}" else "") + if (fontScale > 1f) "-large" else ""
        override fun toString() = folder
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Case> = listOf(
            Case(ThemeMode.Light, "en"),
            Case(ThemeMode.Dark, "en"),
            Case(ThemeMode.Light, "en", accent = Accent.Pink),
            Case(ThemeMode.Dark, "en", accent = Accent.Amber),
            Case(ThemeMode.Light, "de"),
            Case(ThemeMode.Dark, "de"),
            Case(ThemeMode.Light, "de", fontScale = 2f, accent = Accent.Teal)
        )
    }

    @get:Rule
    val compose = createComposeRule()

    private val pc = DiscoveredPc("192.168.1.20", "Office PC", 7816, "host", 2, "AB:CD", 7817)

    private val connected = AppState(
        connection = ConnectionState(ConnectionPhase.Ready, ""),
        hasPairing = true,
        pcName = "Office PC",
        details = ConnectionDetails("wss://192.168.1.20:7817", 3, "3f2a9c", true),
        permissions = PermissionSnapshot(setOf(Feature.AppAlerts, Feature.Notifications, Feature.Messages, Feature.Photos, Feature.Background)),
        shizuku = ShizukuStatus(developerOptions = true, wirelessDebugging = true, installed = true)
    )

    private val unpaired = AppState(
        connection = ConnectionState(ConnectionPhase.Discovering, "Looking for Pairly on your network…"),
        discoveredPcs = listOf(pc)
    )

    private val pairing = PairingCallbacks({}, { _, _ -> }, {}, {}, "")

    private fun capture(name: String, content: @Composable () -> Unit) {
        if (case.language != "en") RuntimeEnvironment.setQualifiers("${case.language}-w411dp-h891dp-xxhdpi")
        if (case.fontScale != 1f) RuntimeEnvironment.setFontScale(case.fontScale)
        compose.setContent {
            CompositionLocalProvider(LocalFeatureActions provides NoFeatureActions) {
                PairlyTheme(case.mode, case.accent) {
                    PairlyBackground { content() }
                }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/${case.folder}/$name.png")
    }

    @Composable
    private fun Screen(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().statusBarsPadding()) { content() }

    private fun onboarding(step: OnboardingStep, state: AppState = unpaired) = capture("onboarding-${step.ordinal.toString().padStart(2, '0')}-${step.name.lowercase()}") {
        OnboardingScreen(step, state, pairing, LocaleText.Language.System, {}, {}, {})
    }

    private val shell = ShellCallbacks(pairing, {}, {}, {}, {}, {}, { "" }, { true }, {}, {}, {}, {}, {}, {}, { _, _ -> }, {})
    private val prefs get() = UiPrefs(themeMode = case.mode)

    @Test fun onboardingWelcome() = onboarding(OnboardingStep.Welcome)
    @Test fun onboardingTour() = onboarding(OnboardingStep.Tour)
    @Test fun onboardingInstall() = onboarding(OnboardingStep.InstallPc)
    @Test fun onboardingPair() = onboarding(OnboardingStep.Pair)
    @Test fun onboardingPowerMode() = onboarding(OnboardingStep.PowerMode, connected)
    @Test fun onboardingPermissions() = onboarding(OnboardingStep.Permissions, connected.copy(permissions = PermissionSnapshot()))
    @Test fun onboardingDone() = onboarding(OnboardingStep.Done, connected)

    @Test fun home() = capture("home") { MainShell(connected, prefs, LocaleText.Language.System, shell) }
    @Test fun homeNotPaired() = capture("home-not-paired") { MainShell(AppState(), prefs, LocaleText.Language.System, shell) }
    @Test fun homeReconnecting() = capture("home-reconnecting") {
        MainShell(connected.copy(connection = ConnectionState(ConnectionPhase.Reconnecting, "Your PC isn’t reachable yet. Retrying automatically…")), prefs, LocaleText.Language.System, shell)
    }
    /** Someone who uses it daily: everything on, something playing on the PC, files that came and went. */
    @Test fun homeBusy() {
        val now = System.currentTimeMillis()
        receivedFile()
        RecentClips.text("https://example.com/recipes/potato-soup", now - 4 * 60_000)
        try {
            capture("home-busy") {
                MainShell(
                    connected.copy(permissions = PermissionSnapshot(Feature.entries.toSet(), switchedOff = setOf(Feature.Calls)), shizuku = powerOn),
                    prefs, LocaleText.Language.System, shell
                )
            }
        } finally {
            IncomingFiles.clearFinished()
        }
    }
    @Test fun activityCards() = capture("activity-cards") {
        Screen {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)
            ) {
                ActivityCard(playing, "Playing on your PC", "Watch here", Icons.Rounded.PlayArrow, {}, remote = RemoteControl { _, _, _ -> }, showVolume = true)
                ActivityCard(page, "Open on this phone", "Continue on PC", Icons.Rounded.Computer, {})
            }
        }
    }
    private fun receivedFile() {
        IncomingFiles.begin(IncomingFile("a", "Contract.pdf", 240_000, mime = "application/pdf"))
        IncomingFiles.saved("a", "Contract.pdf", null, "application/pdf")
    }
    private val playing = Activity(
        id = "a", deviceId = "pc", kind = ActivityKind.WebMedia, title = "How a mechanical watch works", subtitle = "Bartosz Ciechanowski",
        app = ActivityApp("YouTube", "chrome.exe"), updatedAt = Wire.time(), volume = 0.6,
        playback = Playback(272_000, 1_140_000, playing = false, capturedAt = Wire.time())
    )
    private val page = Activity(id = "b", deviceId = "phone", kind = ActivityKind.WebPage, title = "Potato soup with marjoram", app = ActivityApp("Chrome", "com.android.chrome"), updatedAt = Wire.time(), url = "https://example.com")
    private val powerOn = ShizukuStatus(developerOptions = true, wirelessDebugging = true, installed = true, running = true, allowed = true)

    /** A stand-in for a desktop: a wide main monitor with a document, and a second one with a browser. */
    private fun desktop(width: Int, height: Int, window: Int) = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        fun box(x: Float, y: Float, w: Float, h: Float, color: Int) { paint.color = color; canvas.drawRect(x * width, y * height, (x + w) * width, (y + h) * height, paint) }
        canvas.drawColor(0xFF29435C.toInt())
        box(.08f, .08f, .5f, .76f, 0xFFF6F6F6.toInt()); box(.08f, .08f, .5f, .06f, window)
        for (line in 0..9) box(.13f, .22f + line * .055f, if (line % 4 == 3) .2f else .38f, .015f, 0xFF9AA0A8.toInt())
        box(.62f, .2f, .3f, .5f, 0xFF1F2328.toInt()); box(.62f, .2f, .3f, .05f, 0xFF3A3F47.toInt())
        box(0f, .94f, 1f, .06f, 0xFF1F2A36.toInt())
    }
    private val screens = dev.pairly.android.continuity.remote.PcScreens.Page(
        locked = false, windows = listOf("Acrobat", "Excel", "YouTube", "Settings"),
        screens = listOf(
            dev.pairly.android.continuity.remote.PcScreens.Screen("desktop", 2560, 1080, "a", desktop(960, 405, 0xFFB3261E.toInt())),
            dev.pairly.android.continuity.remote.PcScreens.Screen("desktop:1", 1920, 1080, "b", desktop(320, 180, 0xFF2D5FA8.toInt()))
        )
    )
    private val noon = java.time.LocalDateTime.of(2027, 1, 2, 8, 14).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val ready = RemoteState(true, 0xFFFF, "How a mechanical watch works", "YouTube", true, PcStatePayload(volume = 0.4, locked = false), "DESKTOP-4F2K", screens = screens, now = noon)
    private val away = ready.copy(connected = false, grants = 0, pc = null, canTurnOn = true, upSnap = true, screens = dev.pairly.android.continuity.remote.PcScreens.Page(),
        lastSeen = PcPower.LastSeen(noon - 9 * 3_600_000, turnedOff = true))

    @Test fun remote() = capture("remote") { Screen { RemoteContent(ready, {}) } }
    @Test fun remoteOffline() = capture("remote-offline") { Screen { RemoteContent(away, {}) } }
    @Test fun remoteNoUpSnap() = capture("remote-no-upsnap") {
        Screen { RemoteContent(away.copy(upSnap = false, lastSeen = PcPower.LastSeen(noon - 90 * 3_600_000, false), power = PcPower.State.Failed(dev.pairly.android.R.string.wake_failed)), {}) }
    }
    @Test fun remoteStarting() = capture("remote-starting") {
        Screen { RemoteContent(away.copy(power = PcPower.State.TurningOn(android.os.SystemClock.elapsedRealtime() - 18_000, 41)), {}) }
    }
    @Test fun remoteWaitsForSignIn() = capture("remote-waits-for-sign-in") {
        Screen { RemoteContent(away.copy(power = PcPower.State.TurningOn(android.os.SystemClock.elapsedRealtime() - 60_000, 41, isOn = true)), {}) }
    }
    @Test fun remoteLocked() = capture("remote-locked") { Screen { RemoteContent(ready.copy(screens = screens.copy(locked = true, screens = emptyList())), {}) } }
    @Test fun remoteLockedUnlock() = capture("remote-locked-unlock") { Screen { RemoteContent(ready.copy(canUnlock = true, screens = screens.copy(locked = true, screens = emptyList())), {}) } }
    @Test fun remoteAtSignIn() = capture("remote-at-sign-in") { Screen { RemoteContent(away.copy(canUnlock = true, session = dev.pairly.android.continuity.link.PcHelper.Session.SignIn), {}) } }
    @Test fun remoteStartedNeedsUnlock() = capture("remote-started-needs-unlock") {
        Screen { RemoteContent(away.copy(canUnlock = true, power = PcPower.State.TurningOn(android.os.SystemClock.elapsedRealtime() - 41_000, 41, isOn = true, session = dev.pairly.android.continuity.link.PcHelper.Session.SignIn)), {}) }
    }
    @Test fun remoteSigningIn() = capture("remote-signing-in") {
        Screen { RemoteContent(away.copy(canUnlock = true, power = PcPower.State.TurningOn(android.os.SystemClock.elapsedRealtime() - 45_000, 41, isOn = true, session = dev.pairly.android.continuity.link.PcHelper.Session.Unlocked)), {}) }
    }
    @Test fun remoteCameBack() = capture("remote-came-back") { Screen { RemoteContent(away.copy(power = PcPower.State.CameBack(noon - 300_000)), {}) } }
    @Test fun remoteOlderPc() = capture("remote-older-pc") { Screen { RemoteContent(ready.copy(pc = PcStatePayload(volume = 0.4), screens = dev.pairly.android.continuity.remote.PcScreens.Page()), {}) } }
    @Test fun remoteNotAllowed() = capture("remote-not-allowed") { Screen { RemoteContent(RemoteState(true, 0), {}) } }
    @Test fun upSnap() = capture("upsnap") { Screen { dev.pairly.android.continuity.ui.UpSnapScreen {} } }
    @Test fun pcWindows() = capture("pc-windows") {
        Screen {
            PcWindowsContent(
                RemoteViews.Page(
                    desktop = true,
                    targets = listOf(
                        RemoteViews.Target("w1", "Budget 2027 - Excel", true), RemoteViews.Target("w2", "Inbox - Outlook", true),
                        RemoteViews.Target("a1", "Calculator", false), RemoteViews.Target("a2", "Notepad", false), RemoteViews.Target("a3", "Paint", false)
                    )
                ), {}, {}
            )
        }
    }
    @Test fun connectionCheck() = capture("connection-check") {
        Screen {
            androidx.compose.foundation.layout.Box(Modifier.padding(16.dp)) {
                CheckResult(
                    mapOf(Step.Network to Outcome.Ok, Step.Discovery to Outcome.Ok, Step.Session to Outcome.Failed, Step.Streams to Outcome.Failed),
                    Verdict.SessionBlocked, false
                ) {}
            }
        }
    }
    @Test fun features() = capture("features") { Screen { FeaturesScreen(connected.copy(permissions = PermissionSnapshot(Feature.entries.toSet() - Feature.Files, switchedOff = setOf(Feature.Calls))), {}, {}) } }
    @Test fun featureOn() = capture("feature-on") { Screen { FeatureDetailScreen(Feature.Notifications, connected, detailCallbacks) } }
    @Test fun power() = capture("power") { Screen { PowerScreen(connected.copy(shizuku = powerOn), {}, {}, {}, {}) } }
    @Test fun continueSettings() = capture("continue-settings") { Screen { ContinueSettingsScreen(connected.permissions, false) {} } }
    @Test fun continuePage() = capture("continue") { Screen { ContinueScreen({}) {} } }
    @Test fun transfers() {
        receivedFile()
        try { capture("transfers") { Screen { TransfersScreen {} } } } finally { IncomingFiles.clearFinished() }
    }
    @Test fun pairWithCode() = capture("pair-code") { Screen { PairScreen(unpaired, pairing, {}, typeCode = true, openCheck = {}) } }

    @Test fun featureBlocked() {
        RestrictedSettings.attempted[Feature.Messages] = true
        try {
            capture("feature-blocked") {
                Screen { FeatureDetailScreen(Feature.Messages, connected.copy(permissions = PermissionSnapshot(restricted = RestrictedState.Blocked)), detailCallbacks) }
            }
        } finally {
            RestrictedSettings.attempted.clear()
        }
    }
    @Test fun featureDetail() = capture("feature-detail") { Screen { FeatureDetailScreen(Feature.RemoteControl, connected, detailCallbacks) } }
    @Test fun mirroring() = capture("feature-mirroring") { Screen { FeatureDetailScreen(Feature.Mirroring, connected, detailCallbacks) } }
    @Test fun mirroringWithShizuku() = capture("feature-mirroring-shizuku") {
        Screen {
            FeatureDetailScreen(
                Feature.Mirroring,
                connected.copy(shizuku = ShizukuStatus(developerOptions = true, wirelessDebugging = true, installed = true, running = true, allowed = true)),
                detailCallbacks
            )
        }
    }
    @Test fun clipboard() = capture("feature-clipboard") { Screen { FeatureDetailScreen(Feature.Clipboard, connected, detailCallbacks) } }
    @Test fun shizukuGuide() = capture("shizuku-guide") { Screen { ShizukuGuideScreen(connected) {} } }
    @Test fun help() = capture("help") { Screen { HelpScreen(HelpCallbacks({}, {}, {}, {}, {})) } }
    @Test fun settings() = capture("settings") {
        Screen {
            SettingsScreen(
                connected, prefs, LocaleText.Language.System,
                SettingsCallbacks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            )
        }
    }
    @Test fun appearance() = capture("appearance") {
        Screen {
            androidx.compose.foundation.layout.Column(Modifier.padding(20.dp)) {
                androidx.compose.foundation.layout.Spacer(Modifier.padding(8.dp))
                dev.pairly.android.ui.settings.AccentPicker(case.accent, onSelect = {})
            }
        }
    }
    @Test fun whatsNew() = capture("whats-new") {
        Screen { WhatsNewContent(WhatsNew("1.6.0", listOf("Send files and photos to your PC from the share sheet", "A calmer glass design", "Clearer setup when Android blocks a permission"))) {} }
    }

    private val detailCallbacks = FeatureDetailCallbacks({}, {}, { "" }, { true }, {}, { _, _ -> })
}
