package dev.pairly.android.continuity.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.pairly.android.R
import dev.pairly.android.continuity.ContinuitySettings
import dev.pairly.android.continuity.apps.AppCatalog
import dev.pairly.android.continuity.continuityRefresh
import dev.pairly.android.continuity.enabled
import dev.pairly.android.continuity.link.NearbyBeacon
import dev.pairly.android.continuity.link.StepWatch
import dev.pairly.android.continuity.link.WakeRelay
import dev.pairly.android.continuity.optionChanges
import dev.pairly.android.continuity.options
import dev.pairly.android.continuity.protocol.InstalledApp
import dev.pairly.android.continuity.setOption
import dev.pairly.android.features.shizuku.ShizukuHelper
import dev.pairly.android.ui.LocalFeatureActions
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.MainSwitch
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.components.SwitchRow
import dev.pairly.android.ui.features.Feature
import dev.pairly.android.ui.features.PermissionSnapshot
import dev.pairly.android.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One switch of [options], following changes made anywhere. */
@Composable
fun OptionRow(key: String, title: Int, detail: Int? = null, enabled: Boolean = true) {
    val context = LocalContext.current
    val on = remember(optionChanges, key) { enabled(context, key) }
    SwitchRow(stringResource(title), detail?.let { stringResource(it) }, on, { setOption(context, key, it) }, enabled = enabled)
}

/** Everything about continuing between the devices: the main switch, what goes along, and when to suggest it. */
@Composable
fun ContinueSettingsScreen(permissions: PermissionSnapshot, powerMode: Boolean, openUpSnap: () -> Unit = {}, back: () -> Unit) {
    val context = LocalContext.current
    val actions = LocalFeatureActions.current
    val state = rememberContinueState()
    val reads = remember(optionChanges) { listOf("browser", "maps", "chat").any { enabled(context, it) } }
    Column(Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.continue_settings_title), back)
        ScreenList {
            item { MainSwitch(stringResource(R.string.continue_handoff), state.on, { setOption(context, "handoff", it) }) }
            item {
                Text(
                    stringResource(if (state.grants != 0 && !state.allowed) R.string.continue_setup else R.string.continue_intro_body),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (state.on && (!permissions.isAllowed(Feature.Notifications) || reads && !permissions.isAllowed(Feature.RemoteControl))) item {
                PairlyCard(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.continue_needs), style = MaterialTheme.typography.titleSmall)
                    if (!permissions.isAllowed(Feature.Notifications)) ListRow(stringResource(R.string.continue_media_access), icon = Icons.Rounded.NotificationsActive,
                        onClick = { actions.enable(Feature.Notifications) })
                    if (reads && !permissions.isAllowed(Feature.RemoteControl)) ListRow(stringResource(R.string.continue_page_access), icon = Icons.Rounded.Accessibility,
                        onClick = { actions.enable(Feature.RemoteControl) })
                }
            }
            item {
                Group(R.string.continue_what) {
                    OptionRow("browser", R.string.continue_browser, enabled = state.on)
                    OptionRow("maps", R.string.continue_maps, enabled = state.on)
                    OptionRow("chat", R.string.continue_chat, R.string.continue_chat_detail, state.on)
                    OptionRow("lookups", R.string.continue_lookups, R.string.continue_lookups_detail, state.on)
                }
            }
            item {
                Group(R.string.continue_suggest) {
                    SuggestionSetting(state.on)
                    NearbySetting(state.on)
                    if (powerMode) SwipesSetting(state.on)
                }
            }
            item {
                Group(R.string.continue_helps) {
                    OptionRow("hotspot", R.string.continue_hotspot, R.string.continue_hotspot_detail)
                    WakeRelaySetting()
                    ListRow(stringResource(R.string.upsnap_title), subtitle = stringResource(R.string.upsnap_row_detail), onClick = openUpSnap)
                }
            }
            if (hasEdgePanel(context)) item {
                Group(R.string.edge_title) {
                    Text(stringResource(R.string.edge_hint), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = Space.m))
                }
            }
            item {
                Group(R.string.choices_title) { AppChoicesList() }
            }
        }
    }
}

@Composable
private fun Group(title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        SectionLabel(stringResource(title))
        PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) { content() }
    }
}

@Composable
private fun SuggestionSetting(enabled: Boolean) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ContinuitySettings.suggestFromPc(context)) }
    SwitchRow(stringResource(R.string.suggest_title), stringResource(R.string.suggest_detail), on, {
        on = it
        ContinuitySettings.setSuggestFromPc(context, it)
    }, enabled = enabled)
}

/**
 * A quiet Bluetooth signal lets the PC tell when this phone comes near or leaves, so suggestions
 * come at the right moment. It only times suggestions; nothing moves by itself.
 */
@Composable
private fun NearbySetting(enabled: Boolean) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ContinuitySettings.nearby(context) && NearbyBeacon.hasPermission(context)) }
    fun apply(value: Boolean) {
        on = value
        ContinuitySettings.setNearby(context, value)
        continuityRefresh(context)
    }

    // Bluetooth is what it needs; the step sensor ("Physical activity") makes walking off noticed at once.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (NearbyBeacon.hasPermission(context)) apply(true) }
    SwitchRow(stringResource(R.string.nearby_title), stringResource(R.string.nearby_detail), on, { value ->
        val missing = buildList {
            if (!NearbyBeacon.hasPermission(context) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) add(android.Manifest.permission.BLUETOOTH_ADVERTISE)
            if (!StepWatch.hasPermission(context)) add(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
        if (value && missing.isNotEmpty()) ask.launch(missing.toTypedArray()) else apply(value)
    }, enabled = enabled)
    // On from before the step counter was part of it: ask for it, it's what makes the offer prompt.
    if (on && enabled && !StepWatch.hasPermission(context)) TextButton(onClick = { ask.launch(arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION)) }) {
        Text(stringResource(R.string.nearby_steps))
    }
}

@Composable
private fun SwipesSetting(enabled: Boolean) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ContinuitySettings.swipes(context)) }
    SwitchRow(stringResource(R.string.continue_swipes), stringResource(R.string.continue_swipes_detail), on, {
        on = it
        ContinuitySettings.setSwipes(context, it)
        ShizukuHelper.syncSwipes(context)
    }, enabled = enabled)
    if (on && enabled) AppExclusions(R.string.continue_disable, ContinuitySettings.swipesOffApps(context)) { ContinuitySettings.setSwipesOffApps(context, it) }
}

@Composable
private fun WakeRelaySetting() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ContinuitySettings.wakeRelay(context)) }
    val tailscale = remember { WakeRelay.hasTailscale() }
    SwitchRow(stringResource(R.string.relay_title), stringResource(if (tailscale) R.string.relay_detail else R.string.relay_detail_no_tailscale), on, {
        on = it
        ContinuitySettings.setWakeRelay(context, it)
        continuityRefresh(context)
    })
}

/** Apps whose notifications stay on the phone. */
@Composable
fun KeptNotifications() {
    val context = LocalContext.current
    AppExclusions(R.string.continue_keep, options(context).getStringSet("excluded", emptySet()).orEmpty().toSet()) {
        options(context).edit().putStringSet("excluded", it).apply()
    }
}

/** A row that opens a list of all apps to tick. */
@Composable
private fun AppExclusions(title: Int, initial: Set<String>, change: (Set<String>) -> Unit) {
    var selected by remember { mutableStateOf(initial) }
    var show by remember { mutableStateOf(false) }
    ListRow(
        stringResource(title), onClick = { show = true },
        subtitle = if (selected.isEmpty()) stringResource(R.string.apps_none) else pluralStringResource(R.plurals.apps_count, selected.size, selected.size)
    )
    if (!show) return
    val context = LocalContext.current
    val apps by produceState(initialValue = emptyList<InstalledApp>()) { value = withContext(Dispatchers.IO) { AppCatalog.apps(context) } }
    AlertDialog(onDismissRequest = { show = false }, title = { Text(stringResource(title)) }, text = {
        LazyColumn {
            items(apps, key = { it.id }) { app ->
                val on = app.id in selected
                fun toggle() {
                    selected = if (on) selected - app.id else selected + app.id
                    change(selected)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox, onClick = ::toggle), verticalAlignment = Alignment.CenterVertically) {
                    Text(app.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Checkbox(on, onCheckedChange = null)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { show = false }) { Text(stringResource(R.string.action_done)) } })
}

fun hasEdgePanel(context: Context): Boolean =
    context.resources.getBoolean(R.bool.edge_panel) && android.os.Build.MANUFACTURER.equals("Samsung", true)
