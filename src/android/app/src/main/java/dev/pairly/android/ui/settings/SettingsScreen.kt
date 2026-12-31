package dev.pairly.android.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import dev.pairly.android.BuildConfig
import dev.pairly.android.R
import dev.pairly.android.continuity.ui.ContinueState
import dev.pairly.android.features.update.AppUpdater
import dev.pairly.android.ui.AppState
import dev.pairly.android.ui.Links
import dev.pairly.android.ui.LocalFeatureActions
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.UiPrefs
import dev.pairly.android.ui.components.ChoiceRow
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.ScreenList
import dev.pairly.android.ui.components.ScreenTitle
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.components.SwitchRow
import dev.pairly.android.ui.components.connectionLabel
import dev.pairly.android.ui.features.Feature
import dev.pairly.android.ui.features.PowerState
import dev.pairly.android.ui.features.isOn
import dev.pairly.android.ui.features.powerState
import dev.pairly.android.ui.theme.Space
import dev.pairly.android.ui.theme.ThemeMode
import kotlinx.coroutines.launch

class SettingsCallbacks(
    val setAutoConnect: (Boolean) -> Unit,
    val reconnect: () -> Unit,
    val syncNow: () -> Unit,
    val pairAnother: () -> Unit,
    val openCheck: () -> Unit,
    val forget: () -> Unit,
    val openFeatures: () -> Unit,
    val openContinue: () -> Unit,
    val openPower: () -> Unit,
    val updatePrefs: ((UiPrefs) -> UiPrefs) -> Unit,
    val setLanguage: (LocaleText.Language) -> Unit,
    val openHelp: () -> Unit,
    val openWhatsNew: () -> Unit,
    val replayOnboarding: () -> Unit
)

@Composable
fun SettingsScreen(state: AppState, prefs: UiPrefs, language: LocaleText.Language, callbacks: SettingsCallbacks) {
    val actions = LocalFeatureActions.current
    var showForget by remember { mutableStateOf(false) }
    val rows = PaddingValues(horizontal = Space.l, vertical = Space.xs)

    ScreenList(contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xxxl)) {
        item { ScreenTitle(stringResource(R.string.settings_title)) }

        item {
            PairlyCard(Modifier.fillMaxWidth(), contentPadding = rows) {
                val features = Feature.setupOrder + Feature.Clipboard
                ListRow(
                    stringResource(R.string.features_title), subtitle = stringResource(R.string.home_features_count, features.count(state::isOn), features.size),
                    icon = Icons.Rounded.Tune, onClick = callbacks.openFeatures
                )
                if (ContinueState.supported) ListRow(
                    stringResource(R.string.continue_settings_title), subtitle = stringResource(R.string.settings_continue_detail),
                    icon = Icons.Rounded.Devices, onClick = callbacks.openContinue
                )
                ListRow(
                    stringResource(R.string.power_title),
                    subtitle = stringResource(when (state.shizuku.powerState()) {
                        PowerState.On -> R.string.permission_on
                        PowerState.Problem -> R.string.power_feature_problem
                        PowerState.Paused -> R.string.settings_power_paused
                        PowerState.NotAllowed, PowerState.Off -> R.string.permission_off
                    }),
                    icon = Icons.Rounded.Bolt, onClick = callbacks.openPower
                )
            }
        }

        item { SectionLabel(stringResource(R.string.settings_connection)) }
        item {
            PairlyCard(Modifier.fillMaxWidth(), contentPadding = rows) {
                if (state.hasPairing) {
                    ListRow(state.pcName.ifBlank { stringResource(R.string.paired_pc_fallback) }, subtitle = connectionLabel(state.connection.phase), icon = Icons.Rounded.Computer)
                    SwitchRow(
                        stringResource(R.string.settings_auto_connect), stringResource(R.string.settings_auto_connect_detail),
                        checked = state.autoConnect, onCheckedChange = callbacks.setAutoConnect, icon = Icons.Rounded.Autorenew
                    )
                    if (state.connection.isReady) ListRow(stringResource(R.string.action_sync_now), subtitle = stringResource(R.string.settings_sync_detail), icon = Icons.Rounded.Sync, onClick = callbacks.syncNow)
                    else ListRow(stringResource(R.string.action_reconnect), icon = Icons.Rounded.Refresh, onClick = callbacks.reconnect)
                }
                ListRow(stringResource(R.string.check_title), icon = Icons.Rounded.NetworkCheck, onClick = callbacks.openCheck)
                ListRow(
                    stringResource(if (state.hasPairing) R.string.settings_pair_another else R.string.action_pair_with_pc),
                    icon = Icons.Rounded.AddLink, onClick = callbacks.pairAnother
                )
                if (state.hasPairing) ListRow(
                    stringResource(R.string.action_forget_pc), subtitle = stringResource(R.string.settings_forget_detail),
                    icon = Icons.Rounded.LinkOff, onClick = { showForget = true }
                )
            }
        }

        item { SectionLabel(stringResource(R.string.settings_appearance)) }
        item {
            PairlyCard(Modifier.fillMaxWidth()) {
                ListRow(stringResource(R.string.settings_accent), icon = Icons.Rounded.ColorLens)
                AccentPicker(prefs.accent, onSelect = { chosen -> callbacks.updatePrefs { it.copy(accent = chosen) } })
                Spacer(Modifier.height(Space.m))
                ListRow(stringResource(R.string.settings_theme), icon = Icons.Rounded.DarkMode)
                ChoiceRow(
                    options = listOf(
                        ThemeMode.System to stringResource(R.string.theme_system),
                        ThemeMode.Light to stringResource(R.string.theme_light),
                        ThemeMode.Dark to stringResource(R.string.theme_dark)
                    ),
                    selected = prefs.themeMode,
                    onSelect = { mode -> callbacks.updatePrefs { it.copy(themeMode = mode) } }
                )
                Spacer(Modifier.height(Space.m))
                ListRow(stringResource(R.string.settings_language), icon = Icons.Rounded.Translate)
                ChoiceRow(
                    options = listOf(
                        LocaleText.Language.System to stringResource(R.string.language_system),
                        LocaleText.Language.English to "English",
                        LocaleText.Language.German to "Deutsch"
                    ),
                    selected = language,
                    onSelect = callbacks.setLanguage
                )
            }
        }

        item { SectionLabel(stringResource(R.string.settings_about)) }
        item {
            PairlyCard(Modifier.fillMaxWidth(), contentPadding = rows) {
                UpdateRow()
                ListRow(stringResource(R.string.whats_new_row), icon = Icons.Rounded.NewReleases, onClick = callbacks.openWhatsNew)
                ListRow(stringResource(R.string.nav_help), icon = Icons.AutoMirrored.Rounded.HelpOutline, onClick = callbacks.openHelp)
                ListRow(stringResource(R.string.help_replay_onboarding), icon = Icons.Rounded.Replay, onClick = callbacks.replayOnboarding)
                ListRow(stringResource(R.string.settings_privacy), subtitle = stringResource(R.string.settings_privacy_detail), icon = Icons.Rounded.PrivacyTip, onClick = { actions.openUrl(Links.PRIVACY) })
                ListRow(stringResource(R.string.settings_source), icon = Icons.Rounded.Code, onClick = { actions.openUrl(Links.SOURCE) })
            }
        }
    }

    if (showForget) {
        AlertDialog(
            onDismissRequest = { showForget = false },
            title = { Text(stringResource(R.string.forget_dialog_title)) },
            text = { Text(stringResource(R.string.forget_dialog_body)) },
            confirmButton = {
                TextButton(onClick = { showForget = false; callbacks.forget() }) {
                    Text(stringResource(R.string.action_forget), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showForget = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

/** Looks for an update, and installs it only after asking. */
@Composable
private fun UpdateRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var available by rememberSaveable { mutableStateOf<String?>(null) }
    val upToDate = stringResource(R.string.update_up_to_date)
    val checking = stringResource(R.string.update_checking)
    val installing = stringResource(R.string.update_installing)
    val failed = stringResource(R.string.update_failed)
    ListRow(
        stringResource(R.string.update_check),
        subtitle = message ?: stringResource(R.string.update_version, BuildConfig.VERSION_NAME),
        icon = Icons.Rounded.SystemUpdate,
        onClick = if (busy) null else ({
            busy = true
            message = checking
            scope.launch {
                when (val result = AppUpdater.check()) {
                    AppUpdater.Check.UpToDate -> message = upToDate
                    is AppUpdater.Check.Available -> { message = null; available = result.version }
                    is AppUpdater.Check.Failed -> message = failed.format(result.message)
                }
                busy = false
            }
        })
    )
    available?.let { version ->
        AlertDialog(
            onDismissRequest = { available = null },
            title = { Text(stringResource(R.string.update_available_title, version)) },
            text = { Text(stringResource(R.string.update_available_body, BuildConfig.VERSION_NAME)) },
            confirmButton = {
                TextButton(onClick = {
                    available = null
                    busy = true
                    message = installing.format(version)
                    scope.launch {
                        when (val result = AppUpdater.checkAndInstall(context)) {
                            AppUpdater.Result.UpToDate -> message = upToDate
                            is AppUpdater.Result.Installing -> message = installing.format(result.version)
                            is AppUpdater.Result.Failed -> message = failed.format(result.message)
                        }
                        busy = false
                    }
                }) { Text(stringResource(R.string.action_install)) }
            },
            dismissButton = { TextButton(onClick = { available = null }) { Text(stringResource(R.string.action_not_now)) } }
        )
    }
}
