package dev.pairly.android.continuity.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import dev.pairly.android.continuity.apps.AppCatalog
import dev.pairly.android.continuity.ContinuitySettings
import dev.pairly.android.continuity.handoff.ContinuityAccessibilityService
import dev.pairly.android.continuity.link.LinkDiagnostics
import dev.pairly.android.continuity.link.LinkEvent

@Composable
private fun SettingsCardColumn(content: @Composable () -> Unit) {
    Card(shape = RoundedCornerShape(Tokens.CardRadius),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(Tokens.Space4)) { content() }
    }
}

/** "Offer to continue from my PC when I unlock". */
@Composable
fun SuggestionSetting() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ContinuitySettings.suggestFromPc(context)) }
    SettingsCardColumn {
        Row(verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable {
                enabled = !enabled
                ContinuitySettings.setSuggestFromPc(context, enabled)
            }) {
            Column(Modifier.weight(1f)) {
                Text("Offer to continue from my PC", style = MaterialTheme.typography.titleMedium)
                Text("When you unlock this phone after leaving the PC, suggest what it was playing or showing.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(Tokens.Space3))
            Switch(checked = enabled, onCheckedChange = {
                enabled = it
                ContinuitySettings.setSuggestFromPc(context, it)
            })
        }
    }
}

/**
 * "Notice when I'm at my PC": a quiet Bluetooth signal lets the PC tell when this phone comes near
 * or leaves, so suggestions come at the right moment. It only times suggestions; nothing moves by itself.
 */
@Composable
fun NearbySetting() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ContinuitySettings.nearby(context) && dev.pairly.android.continuity.link.NearbyBeacon.hasPermission(context)) }

    fun apply(value: Boolean) {
        enabled = value
        ContinuitySettings.setNearby(context, value)
        dev.pairly.android.continuity.continuityRefresh(context)
    }

    // Bluetooth is what it needs; the step sensor ("Physical activity") makes walking off noticed at once.
    val permissions = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        if (dev.pairly.android.continuity.link.NearbyBeacon.hasPermission(context)) apply(true)
    }

    fun set(value: Boolean) {
        val missing = buildList {
            if (!dev.pairly.android.continuity.link.NearbyBeacon.hasPermission(context) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(android.Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (!dev.pairly.android.continuity.link.StepWatch.hasPermission(context)) add(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
        if (value && missing.isNotEmpty()) permissions.launch(missing.toTypedArray()) else apply(value)
    }

    SettingsCardColumn {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { set(!enabled) }) {
            Column(Modifier.weight(1f)) {
                Text("Notice when I'm at my PC", style = MaterialTheme.typography.titleMedium)
                Text("A quiet Bluetooth signal tells your PC when this phone comes near or goes away, and the step counter " +
                    "notices you walking off. Walk away and this phone offers what the PC was showing; sit down and the PC " +
                    "offers what this phone was doing. It only suggests, and the signal changes every 15 minutes, so only " +
                    "your PC recognises it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(Tokens.Space3))
            Switch(checked = enabled, onCheckedChange = ::set)
        }
        // On from before the step counter was part of it: ask for it, it's what makes the offer prompt.
        if (enabled && !dev.pairly.android.continuity.link.StepWatch.hasPermission(context)) {
            TextButton(onClick = { permissions.launch(arrayOf(android.Manifest.permission.ACTIVITY_RECOGNITION)) }) {
                Text("Allow the step counter, to notice you walking off at once")
            }
        }
    }
}

fun hasEdgePanel(context: android.content.Context): Boolean =
    context.resources.getBoolean(dev.pairly.android.R.bool.edge_panel) &&
        android.os.Build.MANUFACTURER.equals("Samsung", true)

/** Where to find Pairly’s Edge panel (Samsung phones only). */
@Composable
fun EdgePanelHint() {
    SettingsCardColumn {
        Text("Edge panel", style = MaterialTheme.typography.titleMedium)
        Text("Add Pairly’s panel in Settings › Display › Edge panels › Panels. It has buttons to send to your PC and to " +
            "continue your PC's activity here.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** How showing this phone on the PC gets Android's screen-sharing consent. */
@Composable
fun WakeRelaySetting() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ContinuitySettings.wakeRelay(context)) }
    val tailscale = remember { dev.pairly.android.continuity.link.WakeRelay.hasTailscale() }

    fun set(value: Boolean) {
        enabled = value
        ContinuitySettings.setWakeRelay(context, value)
        dev.pairly.android.continuity.continuityRefresh(context)
    }

    SettingsCardColumn {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { set(!enabled) }) {
            Column(Modifier.weight(1f)) {
                Text("Wake your PC for your other devices", style = MaterialTheme.typography.titleMedium)
                Text(
                    "For a device that stays at home, like a tablet. When your PC sleeps and your phone is away, " +
                        "\"Wake your PC\" on the phone asks this device, over Tailscale, to wake it. Only devices paired with your PC can ask. " +
                        if (tailscale) "" else "Tailscale isn't running on this device: turn it on so your phone can reach it from away.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(Tokens.Space3))
            Switch(checked = enabled, onCheckedChange = ::set)
        }
    }
}

/** The link log: why the connection dropped, with a report to copy or share. */
@Composable
fun LinkDiagnosticsSetting() {
    val context = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(context) { LinkDiagnostics.init(context) }
    val events by LinkDiagnostics.events.collectAsStateWithLifecycle()
    var copied by remember { mutableStateOf(false) }
    val causes = remember(events) { LinkEvent.causes(events, System.currentTimeMillis() - 24L * 60L * 60L * 1000L) }

    SettingsCardColumn {
        Text("Connection log", style = MaterialTheme.typography.titleMedium)
        Text("Every connect, drop, network change and Doze change on this phone. It stays on this phone until you " +
            "copy or share the report.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(Tokens.Space3))
        Text(if (causes.isEmpty()) "No drops in the last 24 hours."
            else "Drops in the last 24 hours: " + causes.joinToString(", ") { "${it.first} ×${it.second}" },
            style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(Tokens.Space3))
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space2)) {
            Button(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Pairly link report", LinkDiagnostics.report(context)))
                copied = true
            }) { Text(if (copied) "Copied" else "Copy report") }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Pairly link report")
                    .putExtra(Intent.EXTRA_TEXT, LinkDiagnostics.report(context))
                context.startActivity(Intent.createChooser(send, "Share link report"))
            }) { Text("Share") }
            TextButton(onClick = { LinkDiagnostics.clear() }) { Text("Clear") }
        }
        if (events.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = Tokens.Space3))
            events.sortedByDescending { it.lastAt }.take(RECENT_EVENTS).forEach {
                Text(LinkDiagnostics.line(it), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                    color = if (it.event.startsWith("drop.") || LinkEvent.isUnexpectedExit(it)) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 2.dp))
            }
        }
    }
}

private const val RECENT_EVENTS = 40
