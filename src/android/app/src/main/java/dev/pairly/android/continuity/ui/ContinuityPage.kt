package dev.pairly.android.continuity.ui

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import dev.pairly.android.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.pairly.android.continuity.*

@Composable
fun ContinuityPage() {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(!enabled(context, "handoff")) }
    androidx.activity.compose.BackHandler(settings) { settings = false }
    if (!settings) {
        ContinueScreen { settings = true }
        ChoiceSheetHost()
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = { settings = false }) { Text(stringResource(R.string.continue_title)) }
        Text(stringResource(R.string.continue_setup))
        TextButton(onClick = {
            runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }) { Text(stringResource(R.string.continue_media_access)) }
        dev.pairly.android.ui.features.AccessibilityRoute.best(context)?.let { route ->
            TextButton(onClick = { runCatching { context.startActivity(route.intent) } }) {
                Text(stringResource(R.string.continue_page_access))
            }
        }
        for ((key, name) in listOf(
            "handoff" to stringResource(R.string.continue_handoff),
            "browser" to stringResource(R.string.continue_browser),
            "maps" to stringResource(R.string.continue_maps),
            "chat" to stringResource(R.string.continue_chat),
            "lookups" to stringResource(R.string.continue_lookups),
            "hotspot" to stringResource(R.string.continue_hotspot),
            "ready" to stringResource(R.string.continue_ready),
            "autoOpen" to stringResource(R.string.continue_autoopen),
            "quiet" to stringResource(R.string.continue_quiet),
            "silent" to stringResource(R.string.continue_silent),
            "private" to stringResource(R.string.continue_private)
        )) {
            var active by remember(key) { mutableStateOf(enabled(context, key)) }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                Switch(active, onCheckedChange = {
                    active = it
                    options(context).edit().putBoolean(key, it).apply()
                    if (key == "ready" && !it) dev.pairly.android.features.mirror.MirrorProjectionService.clearIdle(context)
                    if (key in setOf("browser", "chat", "maps")) dev.pairly.android.continuity.handoff.BrowserPages.clear()
                    continuityRefresh(context)
                })
            }
        }
        var swipes by remember { mutableStateOf(ContinuitySettings.swipes(context)) }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.continue_swipes), Modifier.weight(1f))
            Switch(swipes, onCheckedChange = {
                swipes = it
                ContinuitySettings.setSwipes(context, it)
                dev.pairly.android.features.shizuku.ShizukuHelper.syncSwipes(context)
            })
        }
        if (swipes) AppExclusions(stringResource(R.string.continue_disable), ContinuitySettings.swipesOffApps(context)) {
            ContinuitySettings.setSwipesOffApps(context, it)
        }
        AppExclusions(stringResource(R.string.continue_keep), options(context).getStringSet("excluded", emptySet()).orEmpty()) {
            options(context).edit().putStringSet("excluded", it).apply()
        }
        SuggestionSetting()
        NearbySetting()
        WakeRelaySetting()
        if (hasEdgePanel(context)) EdgePanelHint()
        AppChoicesList()
        LinkDiagnosticsSetting()
    }
}

@Composable
private fun AppExclusions(title: String, initial: Set<String>, change: (Set<String>) -> Unit) {
    var selected by remember { mutableStateOf(initial) }
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = true }) { Text("$title (${selected.size})") }
    if (show) {
        val context = LocalContext.current
        val apps by produceState(initialValue = emptyList<dev.pairly.android.continuity.protocol.InstalledApp>()) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.pairly.android.continuity.apps.AppCatalog.apps(context) }
        }
        AlertDialog(onDismissRequest = { show = false }, title = { Text(title) }, text = {
            androidx.compose.foundation.lazy.LazyColumn {
                items(apps.size) { i ->
                    val app = apps[i]
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(app.id in selected, onCheckedChange = {
                            selected = if (it) selected + app.id else selected - app.id
                            change(selected)
                        })
                        Text(app.name)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { show = false }) { Text("OK") } })
    }
}
