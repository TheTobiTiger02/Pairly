package dev.pairly.android.ui.features

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.pairly.android.R
import dev.pairly.android.continuity.ui.ContinueState
import dev.pairly.android.continuity.ui.KeptNotifications
import dev.pairly.android.continuity.ui.OptionRow
import dev.pairly.android.features.mirror.ScreenCaptureAccess
import dev.pairly.android.features.sync.FeatureSwitches
import dev.pairly.android.network.ConnectionPhase
import dev.pairly.android.ui.AppState
import dev.pairly.android.ui.LocalFeatureActions
import dev.pairly.android.ui.ShizukuAction
import dev.pairly.android.ui.components.CardEndingInButton
import dev.pairly.android.ui.components.CheckBadge
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.MainSwitch
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.PillTone
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.components.SecondaryButton
import dev.pairly.android.ui.components.StatusPill
import dev.pairly.android.ui.components.SwitchRow
import dev.pairly.android.ui.onboarding.PairingCallbacks
import dev.pairly.android.ui.onboarding.PairingContent
import dev.pairly.android.ui.theme.Space

class FeatureDetailCallbacks(
    val back: () -> Unit,
    val openShizukuGuide: () -> Unit,
    val readClipboard: () -> String,
    val sendClipboard: (String) -> Boolean,
    val setClipboardSync: (Boolean) -> Unit,
    /** Pairly's own switch; Android's permission stays as it is. */
    val setFeature: (Feature, Boolean) -> Unit
)

/** Everything this phone can share with the PC, and whether it does. */
@Composable
fun FeaturesScreen(state: AppState, open: (Feature) -> Unit, back: () -> Unit) {
    val features = Feature.setupOrder + Feature.Clipboard
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.features_title), back)
        ScreenList {
            item {
                PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) {
                    features.forEach { feature ->
                        ListRow(stringResource(feature.title), subtitle = stringResource(feature.summary), icon = feature.icon(), onClick = { open(feature) }) {
                            Text(
                                stringResource(when {
                                    state.isOn(feature) -> R.string.permission_on
                                    state.permissions.isOff(feature) || feature == Feature.Clipboard -> R.string.state_off
                                    else -> R.string.permission_off
                                }),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (state.isOn(feature)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The clipboard needs no permission: its switch is the sync setting. */
internal fun AppState.isOn(feature: Feature): Boolean = if (feature == Feature.Clipboard) clipboardSyncEnabled else permissions.isOn(feature)

/** One feature: its switch, what it does, what is still missing in Android, and its options. */
@Composable
fun FeatureDetailScreen(feature: Feature, state: AppState, callbacks: FeatureDetailCallbacks) {
    val actions = LocalFeatureActions.current
    val on = state.isOn(feature)
    val allowed = state.permissions.isAllowed(feature)
    val clipboard = feature == Feature.Clipboard
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(feature.title), callbacks.back)
        ScreenList {
            item {
                MainSwitch(stringResource(if (on) R.string.permission_on else R.string.state_off), on, { wanted ->
                    when {
                        clipboard -> callbacks.setClipboardSync(wanted)
                        // Plain Android permissions: only Android can take them back.
                        feature !in FeatureSwitches.switchable -> if (wanted) actions.enable(feature) else actions.openPermission(feature)
                        else -> {
                            callbacks.setFeature(feature, wanted)
                            if (wanted && !allowed) actions.enable(feature)
                        }
                    }
                })
            }
            item { Text(stringResource(feature.description), style = MaterialTheme.typography.bodyLarge) }
            when {
                clipboard -> {
                    item { ClipboardSendCard(callbacks.readClipboard, callbacks.sendClipboard) }
                    item { ClipboardBackgroundCard(state.shizuku, callbacks.openShizukuGuide) }
                }
                !allowed && !state.permissions.isOff(feature) -> item { FeatureSetupContent(feature, state.permissions, showDescription = false) }
                allowed -> {
                    if (on) item { FeatureOptions(feature) }
                    if (on && feature == Feature.Mirroring) item { StartWithoutAskingCard(state.shizuku, callbacks.openShizukuGuide) }
                    item {
                        PairlyCard(Modifier.fillMaxWidth(), contentPadding = CardEndingInButton) {
                            Text(stringResource(R.string.feature_allowed), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(feature.why), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Space.xs)
                            )
                            TextButton(onClick = { actions.openPermission(feature) }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.feature_change_android)) }
                        }
                    }
                }
            }
        }
    }
}

/** A feature's own choices, where the feature is. */
@Composable
private fun FeatureOptions(feature: Feature) {
    if (!ContinueState.supported || feature !in setOf(Feature.Notifications, Feature.Mirroring, Feature.Files)) return
    PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) {
        when (feature) {
            Feature.Notifications -> {
                OptionRow("quiet", R.string.continue_quiet, R.string.continue_quiet_detail)
                OptionRow("silent", R.string.continue_silent)
                OptionRow("private", R.string.continue_private, R.string.continue_private_detail)
                KeptNotifications()
            }
            Feature.Mirroring -> OptionRow("ready", R.string.continue_ready, R.string.continue_ready_detail)
            else -> OptionRow("autoOpen", R.string.continue_autoopen, R.string.continue_autoopen_detail)
        }
    }
}

/** Power mode on its own page: status, what it does, and its one setting. */
@Composable
fun PowerScreen(state: AppState, openGuide: () -> Unit, grantAll: () -> Unit, turnOffWirelessDebugging: (Boolean) -> Unit, back: () -> Unit) {
    val actions = LocalFeatureActions.current
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.power_title), back)
        ScreenList {
            item {
                PowerModeCard(
                    status = state.shizuku, missingFeatures = state.permissions.missing.size, onSetUp = openGuide,
                    onOpenShizuku = { actions.shizuku(ShizukuAction.OpenShizuku) }, onAllow = { actions.shizuku(ShizukuAction.AllowPairly) },
                    onGrantAll = grantAll, onTurnOffWirelessDebugging = turnOffWirelessDebugging
                )
            }
        }
    }
}

/**
 * Android asks before every screen mirror. With Shizuku running, Pairly can tell Android to skip
 * that prompt (see ScreenCaptureAccess). The checklist shows each piece, so it is clear what is
 * still missing and that Shizuku is no longer needed once the last item is done.
 */
@Composable
private fun StartWithoutAskingCard(shizuku: dev.pairly.android.ui.ShizukuStatus, onOpenGuide: () -> Unit) {
    val context = LocalContext.current
    var wanted by remember { mutableStateOf(ScreenCaptureAccess.wanted(context)) }
    val allowed by ScreenCaptureAccess.allowedState.collectAsState()
    // Re-check whenever Shizuku's state changes, and apply the setting as soon as it can be.
    LaunchedEffect(shizuku) { ScreenCaptureAccess.ensure(context) }
    val active = wanted && allowed
    PairlyCard(Modifier.fillMaxWidth()) {
        SwitchRow(
            stringResource(R.string.mirror_skip_prompt_title),
            stringResource(R.string.mirror_skip_prompt_detail),
            checked = wanted,
            onCheckedChange = { on -> wanted = on; ScreenCaptureAccess.setWanted(context, on) }
        )
        Spacer(Modifier.height(Space.s))
        StatusPill(
            stringResource(
                when {
                    !wanted -> R.string.mirror_skip_prompt_off
                    active -> R.string.mirror_skip_prompt_on
                    shizuku.working -> R.string.mirror_skip_prompt_applying
                    else -> R.string.mirror_skip_prompt_off
                }
            ),
            when {
                active -> PillTone.Positive
                wanted && shizuku.working -> PillTone.Busy
                else -> PillTone.Neutral
            }
        )
        if (!wanted) return@PairlyCard

        Spacer(Modifier.height(Space.m))
        if (active) {
            // Android keeps the grant on its own; Shizuku and Wireless debugging can go.
            Text(
                stringResource(R.string.mirror_skip_prompt_done_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@PairlyCard
        }
        ChecklistRow(stringResource(R.string.mirror_check_shizuku_installed), shizuku.installed)
        ChecklistRow(stringResource(R.string.mirror_check_shizuku_running), shizuku.running)
        ChecklistRow(stringResource(R.string.mirror_check_shizuku_allowed), shizuku.allowed)
        ChecklistRow(stringResource(R.string.mirror_check_prompt_skipped), allowed)
        if (!shizuku.ready) {
            Spacer(Modifier.height(Space.s))
            Text(
                stringResource(R.string.mirror_skip_prompt_setup),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(Space.m))
            SecondaryButton(stringResource(R.string.mirror_skip_prompt_setup_action), onClick = onOpenGuide)
        }
    }
}

@Composable
private fun ChecklistRow(label: String, done: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        if (done) {
            CheckBadge(size = 20.dp)
        } else {
            androidx.compose.foundation.layout.Box(
                Modifier.width(20.dp).height(20.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            )
        }
        Spacer(Modifier.width(Space.m))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ShizukuGuideScreen(state: AppState, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.shizuku_title), back)
        ScreenList {
            item {
                Text(stringResource(R.string.shizuku_intro), style = MaterialTheme.typography.bodyLarge)
            }
            item { ShizukuGuide(state.shizuku) }
        }
    }
}

/** Pair (again) from Settings or Home, outside onboarding. Goes back on its own once connected. */
@Composable
fun PairScreen(state: AppState, pairing: PairingCallbacks, back: () -> Unit, typeCode: Boolean = false, openCheck: (() -> Unit)? = null) {
    val startedPaired = rememberSaveable { state.hasPairing && state.connection.phase == ConnectionPhase.Ready }
    LaunchedEffect(state.connection.phase, state.hasPairing) {
        if (!startedPaired && state.hasPairing && state.connection.phase == ConnectionPhase.Ready) back()
    }
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.pair_title), back)
        ScreenList {
            item {
                Text(stringResource(R.string.onboarding_connect_body), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(Space.l))
            }
            item { PairingContent(state, pairing, startWithCode = typeCode, openCheck = openCheck) }
        }
    }
}

