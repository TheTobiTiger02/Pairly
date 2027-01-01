package dev.pairly.android.continuity.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import dev.pairly.android.R
import dev.pairly.android.continuity.link.UpSnap
import dev.pairly.android.continuity.link.UpSnapClient
import dev.pairly.android.continuity.link.WakeOnLan
import dev.pairly.android.continuity.remote.PcPower
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.PillButton
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.theme.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the home server with UpSnap is, and which of its devices is this PC. */
@Composable
fun UpSnapScreen(back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val before = remember { UpSnap.setup(context) }
    var saved by remember { mutableStateOf(before) }
    var address by rememberSaveable { mutableStateOf(before?.address.orEmpty()) }
    var login by rememberSaveable { mutableStateOf(before?.login.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    /** Set when none of its devices is clearly this PC. */
    var choices by remember { mutableStateOf<List<UpSnapClient.Device>?>(null) }
    var schedule by remember { mutableStateOf(false) }

    fun keep(device: UpSnapClient.Device) {
        val setup = UpSnap.Setup(address.trim(), login.trim(), password, device.id, device.name)
        if (UpSnap.save(context, setup)) {
            saved = setup
            schedule = device.schedule != null
            choices = null
            password = ""
        } else problem = R.string.upsnap_not_saved
    }

    fun connect() {
        if (busy || address.isBlank() || login.isBlank() || password.isEmpty()) return
        busy = true
        problem = null
        choices = null
        scope.launch {
            try {
                val devices = withContext(Dispatchers.IO) { UpSnap.connect(UpSnap.Setup(address.trim(), login.trim(), password, "", "")).devices() }
                val own = UpSnapClient.match(devices, WakeOnLan.targets(context).map { it.mac })
                if (own != null) keep(own) else if (devices.isEmpty()) problem = R.string.upsnap_no_devices else choices = devices
            } catch (e: UpSnapClient.Failure) {
                problem = PcPower.reason(e.problem)
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        DetailTopBar(stringResource(R.string.upsnap_title), back)
        ScreenList {
            item { Text(stringResource(R.string.upsnap_intro), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val set = saved
            if (set != null) {
                item {
                    PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) {
                        ListRow(set.deviceName.ifBlank { stringResource(R.string.paired_pc_fallback) }, subtitle = stringResource(R.string.upsnap_ready, set.address), icon = Icons.Rounded.PowerSettingsNew) {
                            TextButton(onClick = { UpSnap.remove(context); saved = null; schedule = false }) { Text(stringResource(R.string.action_remove)) }
                        }
                    }
                }
                if (schedule) item { Text(stringResource(R.string.upsnap_schedule), style = MaterialTheme.typography.bodyMedium) }
            } else {
                item {
                    OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.upsnap_address)) }, placeholder = { Text("192.168.1.10:8090") }, singleLine = true,
                        supportingText = { Text(stringResource(R.string.upsnap_address_hint)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false))
                }
                item {
                    OutlinedTextField(login, { login = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.upsnap_login)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false))
                }
                item {
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.upsnap_password)) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), supportingText = { Text(stringResource(R.string.upsnap_password_hint)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { connect() }))
                }
                problem?.let { text -> item { Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) } }
                item {
                    PillButton(stringResource(if (busy) R.string.upsnap_connecting else R.string.upsnap_connect), Icons.Rounded.PowerSettingsNew, { connect() }, Modifier.fillMaxWidth(),
                        enabled = !busy && address.isNotBlank() && login.isNotBlank() && password.isNotEmpty())
                }
                choices?.let { devices ->
                    item { SectionLabel(stringResource(R.string.upsnap_choose)) }
                    item {
                        PairlyCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.xs)) {
                            devices.forEach { ListRow(it.name, subtitle = it.mac, icon = Icons.Rounded.Computer, onClick = { keep(it) }) }
                        }
                    }
                }
            }
        }
    }
}
