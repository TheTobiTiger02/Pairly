package dev.pairly.android.ui.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.pairly.android.R
import dev.pairly.android.continuity.remote.RemoteScreen
import dev.pairly.android.continuity.ui.UpSnapScreen
import dev.pairly.android.continuity.ui.ChoiceSheetHost
import dev.pairly.android.continuity.ui.ContinueScreen
import dev.pairly.android.continuity.ui.ContinueSettingsScreen
import dev.pairly.android.continuity.ui.ContinueState
import dev.pairly.android.continuity.ui.NoticeHost
import dev.pairly.android.ui.AppState
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.UiPrefs
import dev.pairly.android.ui.components.AppIcon
import dev.pairly.android.ui.components.imeVisible
import dev.pairly.android.ui.features.Feature
import dev.pairly.android.ui.features.FeatureDetailCallbacks
import dev.pairly.android.ui.features.FeatureDetailScreen
import dev.pairly.android.ui.features.FeaturesScreen
import dev.pairly.android.ui.features.PairScreen
import dev.pairly.android.ui.features.PowerScreen
import dev.pairly.android.ui.features.ShizukuGuideScreen
import dev.pairly.android.ui.help.ConnectionCheckScreen
import dev.pairly.android.ui.help.HelpCallbacks
import dev.pairly.android.ui.help.HelpScreen
import dev.pairly.android.ui.home.HomeCallbacks
import dev.pairly.android.ui.home.HomeScreen
import dev.pairly.android.ui.onboarding.PairingCallbacks
import dev.pairly.android.ui.settings.SettingsCallbacks
import dev.pairly.android.ui.settings.SettingsScreen
import dev.pairly.android.ui.theme.Pairly
import dev.pairly.android.ui.transfers.TransfersScreen

object Routes {
    const val HOME = "home"
    const val REMOTE = "remote"
    const val SETTINGS = "settings"
    const val HELP = "help"
    const val CHECK = "check"
    const val CONTINUE = "continue"
    const val CONTINUE_SETTINGS = "continue/settings"
    const val UPSNAP = "upsnap"
    const val TRANSFERS = "transfers"
    const val FEATURES = "features"
    const val FEATURE = "feature/{key}"
    const val POWER = "power"
    const val SHIZUKU = "shizuku"
    const val PAIR = "pair?code={code}"

    fun feature(feature: Feature) = "feature/${feature.key}"
    fun pair(typeCode: Boolean = false) = "pair?code=$typeCode"
    val topLevel = setOf(HOME, REMOTE, SETTINGS)
}

private data class Tab(val route: String, val label: Int, val icon: ImageVector)

private val tabs = listOfNotNull(
    Tab(Routes.HOME, R.string.nav_home, Icons.Rounded.Home),
    if (ContinueState.supported) Tab(Routes.REMOTE, R.string.remote_title, Icons.Rounded.TouchApp) else null,
    Tab(Routes.SETTINGS, R.string.nav_settings, Icons.Rounded.Settings)
)

class ShellCallbacks(
    val pairing: PairingCallbacks,
    val reconnect: () -> Unit,
    val syncNow: () -> Unit,
    val forget: () -> Unit,
    val setAutoConnect: (Boolean) -> Unit,
    val setClipboardSync: (Boolean) -> Unit,
    val readClipboard: () -> String,
    val sendClipboard: (String) -> Boolean,
    /** Sends photos or files to the PC's Downloads\\Pairly folder. */
    val sendFiles: (List<Uri>) -> Unit,
    val updatePrefs: ((UiPrefs) -> UiPrefs) -> Unit,
    val setLanguage: (LocaleText.Language) -> Unit,
    val replayOnboarding: () -> Unit,
    val grantAllWithShizuku: () -> Unit,
    val setTurnOffWirelessDebugging: (Boolean) -> Unit,
    val setFeature: (Feature, Boolean) -> Unit,
    val openWhatsNew: () -> Unit
)

/** The app after onboarding: Home, Remote and Settings in a tab bar (a rail on wide screens). */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalLayoutApi::class)
@Composable
fun MainShell(
    state: AppState,
    prefs: UiPrefs,
    language: LocaleText.Language,
    callbacks: ShellCallbacks,
    nav: NavHostController = rememberNavController()
) {
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val style = Pairly.style
    val haptics = LocalHapticFeedback.current
    val selectTab: (String) -> Unit = { target ->
        if (target != route) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        nav.navigateTab(target)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                AnimatedVisibility(
                    // Out of the way of the keyboard, which needs the room.
                    visible = !wide && route in Routes.topLevel && !imeVisible(),
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut()
                ) {
                    PairlyNavBar(
                        tabs.map { tab ->
                            NavItem(stringResource(tab.label), tab.icon, route == tab.route) { selectTab(tab.route) }
                        }
                    )
                }
            }
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) {
                    NavigationRail(Modifier.fillMaxHeight(), containerColor = Color.Transparent) {
                        Spacer(Modifier.height(16.dp))
                        AppIcon(Modifier.size(40.dp))
                        Spacer(Modifier.height(24.dp))
                        tabs.forEach { tab ->
                            NavigationRailItem(
                                selected = route == tab.route,
                                onClick = { selectTab(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(stringResource(tab.label)) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = style.navActive,
                                    selectedIconColor = style.onNavActive,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface
                                )
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    SharedTransitionLayout(Modifier.widthIn(max = 600.dp).fillMaxHeight()) {
                        CompositionLocalProvider(LocalSharedScope provides this) {
                            PairlyNavHost(nav, state, prefs, language, callbacks)
                        }
                    }
                    if (ContinueState.supported) {
                        NoticeHost(Modifier.align(Alignment.BottomCenter).widthIn(max = 600.dp))
                        ChoiceSheetHost()
                    }
                }
            }
        }
    }
}

private fun NavHostController.navigateTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Position in the bottom bar, or null for screens that aren't tabs. */
private fun tabIndex(entry: NavBackStackEntry): Int? = tabs.indexOfFirst { it.route == entry.destination.route }.takeIf { it >= 0 }

/**
 * Whether a change moves to the right: towards a tab further right, or (for anything else) deeper
 * into the app. Going back, or to a tab on the left (like Home), slides the other way.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.forward(pop: Boolean): Boolean {
    val from = tabIndex(initialState)
    val to = tabIndex(targetState)
    return if (from != null && to != null) to > from else !pop
}

@Composable
private fun PairlyNavHost(
    nav: NavHostController,
    state: AppState,
    prefs: UiPrefs,
    language: LocaleText.Language,
    callbacks: ShellCallbacks
) {
    val style = Pairly.style
    // Every change slides; the direction follows the bottom bar's order or how deep the screen is.
    val enter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = { Motion.slideIn(style, forward(pop = false)) }
    val exit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = { Motion.slideOut(style, forward(pop = false)) }
    val popEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = { Motion.slideIn(style, forward(pop = true)) }
    val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = { Motion.slideOut(style, forward(pop = true)) }

    val openFeature: (Feature) -> Unit = { nav.navigate(Routes.feature(it)) }
    val openCheck: () -> Unit = { nav.navigate(Routes.CHECK) }
    val back: () -> Unit = { nav.popBackStack() }

    NavHost(
        navController = nav,
        startDestination = Routes.HOME,
        enterTransition = enter,
        exitTransition = exit,
        popEnterTransition = popEnter,
        popExitTransition = popExit
    ) {
        composable(Routes.HOME) {
            CompositionLocalProvider(LocalAnimatedScope provides this) {
                HomeScreen(
                    state,
                    HomeCallbacks(
                        pairing = callbacks.pairing,
                        openPairing = { nav.navigate(Routes.pair(it)) },
                        reconnect = callbacks.reconnect,
                        sendClipboard = { callbacks.sendClipboard(callbacks.readClipboard()) },
                        sendFiles = callbacks.sendFiles,
                        openContinue = { nav.navigate(Routes.CONTINUE) },
                        openContinueSettings = { nav.navigate(Routes.CONTINUE_SETTINGS) },
                        openTransfers = { nav.navigate(Routes.TRANSFERS) },
                        openCheck = openCheck,
                        openFeatures = { nav.navigate(Routes.FEATURES) },
                        openPower = { nav.navigate(Routes.POWER) },
                        dismissPower = { callbacks.updatePrefs { it.copy(powerOfferDismissed = true) } }
                    ),
                    showPowerOffer = !prefs.powerOfferDismissed
                )
            }
        }
        composable(Routes.REMOTE) { RemoteScreen(state.pcName, state.hasPairing, openCheck) { nav.navigate(Routes.UPSNAP) } }
        composable(Routes.UPSNAP) { UpSnapScreen(back) }
        composable(Routes.CONTINUE) { ContinueScreen(back) { nav.navigate(Routes.CONTINUE_SETTINGS) } }
        composable(Routes.CONTINUE_SETTINGS) { ContinueSettingsScreen(state.permissions, state.shizuku.ready, { nav.navigate(Routes.UPSNAP) }, back) }
        composable(Routes.TRANSFERS) { TransfersScreen(back) }
        composable(Routes.CHECK) { ConnectionCheckScreen(state, back) }
        composable(Routes.FEATURES) { FeaturesScreen(state, openFeature, back) }
        composable(Routes.FEATURE) { backStack ->
            val feature = Feature.fromKey(backStack.arguments?.getString("key")) ?: Feature.Notifications
            FeatureDetailScreen(
                feature, state,
                FeatureDetailCallbacks(
                    back = back,
                    openShizukuGuide = { nav.navigate(Routes.SHIZUKU) },
                    readClipboard = callbacks.readClipboard,
                    sendClipboard = callbacks.sendClipboard,
                    setClipboardSync = callbacks.setClipboardSync,
                    setFeature = callbacks.setFeature
                )
            )
        }
        composable(Routes.POWER) {
            PowerScreen(state, { nav.navigate(Routes.SHIZUKU) }, callbacks.grantAllWithShizuku, callbacks.setTurnOffWirelessDebugging, back)
        }
        composable(Routes.SHIZUKU) { ShizukuGuideScreen(state, back) }
        composable(Routes.PAIR, listOf(navArgument("code") { type = NavType.BoolType; defaultValue = false })) { backStack ->
            PairScreen(state, callbacks.pairing, back, typeCode = backStack.arguments?.getBoolean("code") == true, openCheck = openCheck)
        }
        composable(Routes.HELP) {
            HelpScreen(
                HelpCallbacks(
                    openCheck = openCheck,
                    openWhatsNew = callbacks.openWhatsNew,
                    openPower = { nav.navigate(Routes.POWER) },
                    replayOnboarding = callbacks.replayOnboarding,
                    back = back
                )
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                state, prefs, language,
                SettingsCallbacks(
                    setAutoConnect = callbacks.setAutoConnect,
                    reconnect = callbacks.reconnect,
                    syncNow = callbacks.syncNow,
                    pairAnother = { nav.navigate(Routes.pair()) },
                    openCheck = openCheck,
                    forget = callbacks.forget,
                    openFeatures = { nav.navigate(Routes.FEATURES) },
                    openContinue = { nav.navigate(Routes.CONTINUE_SETTINGS) },
                    openPower = { nav.navigate(Routes.POWER) },
                    updatePrefs = callbacks.updatePrefs,
                    setLanguage = callbacks.setLanguage,
                    openHelp = { nav.navigate(Routes.HELP) },
                    openWhatsNew = callbacks.openWhatsNew,
                    replayOnboarding = callbacks.replayOnboarding
                )
            )
        }
    }
}
