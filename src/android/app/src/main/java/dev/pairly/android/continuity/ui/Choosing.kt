package dev.pairly.android.continuity.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.MainActivity
import dev.pairly.android.R
import dev.pairly.android.continuity.apps.AppCatalog
import dev.pairly.android.continuity.apps.Choices
import dev.pairly.android.continuity.handoff.Launcher
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ChoiceKinds
import dev.pairly.android.continuity.protocol.HandoffChoice
import dev.pairly.android.continuity.protocol.InstalledApp
import dev.pairly.android.ui.components.ListRow
import dev.pairly.android.ui.theme.Pairly
import dev.pairly.android.ui.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Continue with…": which app something should continue in. Shown the first time an app is
 * continued (or when asked to change), answered once, and remembered from then on.
 */
object ChoicePrompt {
    data class Request(
        val activity: Activity,
        val targetName: String,
        val targetIsPhone: Boolean,
        val options: List<HandoffChoice>,
        /** Null when no option is a better guess than the others; the user then picks one before continuing. */
        val preselected: HandoffChoice?,
        val answer: CompletableDeferred<HandoffChoice?>
    )

    private val requestFlow = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = requestFlow.asStateFlow()

    @Volatile var appVisible = false

    /**
     * Shows the sheet (bringing Continuity to the front if needed) and waits for the pick; null when dismissed.
     * [ranked] options come best first, so the first is suggested when nothing is remembered.
     */
    suspend fun ask(context: Context, activity: Activity, targetDeviceId: String, options: List<HandoffChoice>, remembered: HandoffChoice?, ranked: Boolean = true): HandoffChoice? {
        val targetIsPhone = targetDeviceId == Link.deviceId
        val targetName = if (targetIsPhone) context.tr(R.string.this_phone) else Link.peers.value.firstOrNull { it.deviceId == targetDeviceId }?.name ?: context.tr(R.string.paired_pc_fallback)
        val preselected = options.firstOrNull { it.kind == remembered?.kind && it.appId == remembered.appId && it.url == remembered.url } ?: options.first().takeIf { ranked }
        val answer = CompletableDeferred<HandoffChoice?>()
        requestFlow.value?.answer?.complete(null)
        requestFlow.value = Request(activity, targetName, targetIsPhone, options, preselected, answer)
        if (!appVisible) {
            Launcher.start(context, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), activity.title)
        }
        return try {
            answer.await()
        } finally {
            if (requestFlow.value?.answer === answer) requestFlow.value = null
        }
    }

    fun answer(choice: HandoffChoice?) {
        requestFlow.value?.answer?.complete(choice)
        requestFlow.value = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChoiceSheetHost() {
    val request by ChoicePrompt.request.collectAsStateWithLifecycle()
    val current = request ?: return
    ModalBottomSheet(onDismissRequest = { ChoicePrompt.answer(null) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ChoiceSheet(current, ChoicePrompt::answer)
    }
}

@Composable
internal fun ChoiceSheet(current: ChoicePrompt.Request, onAnswer: (HandoffChoice) -> Unit) {
    var selected by remember(current) { mutableStateOf(current.preselected) }
    var remember by remember(current) { mutableStateOf(current.preselected != null) }
    Column(Modifier.padding(horizontal = Tokens.Space5).navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActivityArt(current.activity, 48.dp)
            Spacer(Modifier.width(Tokens.Space3))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.choose_continue, current.activity.title), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (current.targetIsPhone) stringResource(R.string.choose_on_phone) else stringResource(R.string.choose_on_pc, current.targetName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(Tokens.Space3))
        // Takes what is left, so the button below stays on the screen with any number of apps.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            current.options.forEach { option ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { selected = option }.padding(vertical = 6.dp)
                ) {
                    RadioButton(selected = option == selected, onClick = { selected = option })
                    OptionIcon(option, current.targetIsPhone)
                    Spacer(Modifier.width(Tokens.Space3))
                    Column(Modifier.weight(1f)) {
                        Text(if (option.kind == ChoiceKinds.DOCUMENT) stringResource(R.string.choose_open_file) else option.label, style = MaterialTheme.typography.bodyLarge)
                        Text(describe(option, current.targetIsPhone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = Tokens.Space2)) {
            Text(stringResource(R.string.choose_always, subjectName(LocalContext.current, current.activity)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = remember, onCheckedChange = { remember = it })
        }
        Button(onClick = { selected?.let { onAnswer(it.copy(remember = remember)) } }, enabled = selected != null, modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Pairly.style.buttonColor, contentColor = Pairly.style.onButton)) {
            Text(stringResource(R.string.continue_title), style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(Tokens.Space4))
    }
}

@Composable
private fun OptionIcon(option: HandoffChoice, targetIsPhone: Boolean) {
    val context = LocalContext.current
    val icon = if (targetIsPhone && option.kind == ChoiceKinds.APP) option.appId?.let { remember(it) { AppCatalog.icon(context, it) } } else null
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
        if (icon != null) {
            Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(36.dp))
        } else {
            Icon(glyphFor(option), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun glyphFor(option: HandoffChoice): ImageVector = when (option.kind) {
    ChoiceKinds.WEB -> Icons.Rounded.Language
    ChoiceKinds.STREAM -> Icons.Rounded.Cast
    ChoiceKinds.DOCUMENT -> Icons.Rounded.Description
    ChoiceKinds.DEFAULT -> Icons.Rounded.PlayCircle
    else -> Icons.Rounded.Computer
}

@Composable
private fun describe(option: HandoffChoice, targetIsPhone: Boolean): String = when (option.kind) {
    ChoiceKinds.DEFAULT -> stringResource(R.string.choose_same)
    ChoiceKinds.WEB -> option.url?.removePrefix("https://")?.removeSuffix("/") ?: stringResource(R.string.choose_site)
    ChoiceKinds.STREAM -> stringResource(if (targetIsPhone) R.string.choose_watch else R.string.choose_show)
    ChoiceKinds.DOCUMENT -> stringResource(R.string.choose_document)
    else -> stringResource(if (targetIsPhone) R.string.choose_app_phone else R.string.choose_app_pc)
}

/** Every app on this phone, e.g. to continue on the PC (not just the one in front). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPickerSheet(onDismiss: () -> Unit, onPick: (InstalledApp) -> Unit) {
    val context = LocalContext.current
    val apps = remember { AppCatalog.apps(context) }
    var query by remember { mutableStateOf("") }
    val shown = remember(query, apps) { apps.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = Tokens.Space5)) {
            Text(stringResource(R.string.continue_another_app), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(Tokens.Space3))
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.search_apps)) }, modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(Tokens.Space2))
            LazyColumn(Modifier.heightIn(max = 520.dp).navigationBarsPadding()) {
                items(shown, key = { it.id }) { app ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(app) }.padding(vertical = 8.dp, horizontal = 4.dp)
                    ) {
                        val icon = remember(app.id) { AppCatalog.icon(context, app.id) }
                        if (icon != null) Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(40.dp))
                        else Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(40.dp))
                        Spacer(Modifier.width(Tokens.Space3))
                        Text(app.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** The remembered choices, each removable (the next handoff of that app asks again). */
@Composable
fun AppChoicesList() {
    val preferences by Choices.preferences.collectAsStateWithLifecycle()
    if (preferences.isEmpty()) Text(
        stringResource(R.string.choices_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = Tokens.Space3)
    )
    preferences.values.sortedBy { it.sourceName.lowercase() }.forEach { preference ->
        val toPc = preference.key.endsWith("->windows")
        ListRow(preference.sourceName, subtitle = stringResource(if (toPc) R.string.choice_on_pc else R.string.choice_on_phone, preference.choice.label)) {
            IconButton(onClick = { Choices.forget(preference.key) }) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.choice_forget, preference.sourceName)) }
        }
    }
}

/** "YouTube" or "x.com" for something in a browser (choices are per site there), the app's name otherwise. */
fun subjectName(context: Context, activity: Activity): String {
    val subject = dev.pairly.android.continuity.protocol.ChoiceKeys.subject(activity)
    if (!subject.startsWith("site:")) return activity.app.name
    val site = subject.removePrefix("site:")
    return dev.pairly.android.continuity.handoff.KnownApps.fromProvider(site)?.displayName ?: if (site == "web") context.tr(R.string.choose_other_pages) else site
}

/** What a card's app opens in on the other side, for the card's "Opens in…" line. */
fun rememberedLabel(activity: Activity, sourceDeviceId: String, targetDeviceId: String): String? =
    Choices.remembered(activity, sourceDeviceId, targetDeviceId)?.label
