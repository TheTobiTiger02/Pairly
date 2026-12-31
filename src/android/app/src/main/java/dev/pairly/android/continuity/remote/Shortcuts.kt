package dev.pairly.android.continuity.remote

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.pairly.android.R
import dev.pairly.android.continuity.protocol.PcControlActions
import dev.pairly.android.continuity.ui.Tokens
import org.json.JSONArray
import org.json.JSONObject

/** A button on the remote: a key combination to press on the PC, or a web page to open there. */
data class Shortcut(val label: String, val action: String, val value: String)

/** The remote's shortcuts, kept on this phone. A first look comes with a few that suit most PCs. */
object ShortcutStore {
    private const val PREFS = "continuity_remote"
    private const val KEY = "shortcuts"

    private val defaults = listOf(
        Shortcut("Show desktop", PcControlActions.KEYS, "Win+D"),
        Shortcut("Switch window", PcControlActions.KEYS, "Win+Tab"),
        Shortcut("Close tab", PcControlActions.KEYS, "Ctrl+W")
    )

    fun load(context: Context): List<Shortcut> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return defaults
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { index ->
                array.getJSONObject(index).let { Shortcut(it.getString("label"), it.getString("action"), it.getString("value")) }
            }
        }.getOrDefault(defaults)
    }

    fun save(context: Context, shortcuts: List<Shortcut>) {
        val array = JSONArray()
        shortcuts.forEach { array.put(JSONObject().put("label", it.label).put("action", it.action).put("value", it.value)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
    }
}

/** The shortcut buttons: tap to run on the PC, hold to remove, "+" to add one. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Shortcuts() {
    val context = LocalContext.current
    var shortcuts by remember { mutableStateOf(ShortcutStore.load(context)) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Shortcut?>(null) }

    fun update(next: List<Shortcut>) {
        shortcuts = next
        ShortcutStore.save(context, next)
    }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Tokens.Space2), verticalAlignment = Alignment.CenterVertically) {
        shortcuts.forEach { shortcut ->
            Surface(
                shape = RoundedCornerShape(10.dp), color = Color.Transparent,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.combinedClickable(
                    onClick = { PcControl.send(shortcut.action, text = shortcut.value) },
                    onLongClick = { removing = shortcut },
                    onClickLabel = stringResource(R.string.shortcut_run),
                    onLongClickLabel = stringResource(R.string.action_remove)
                )
            ) {
                Text(label(shortcut), style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.padding(horizontal = Tokens.Space3, vertical = 10.dp))
            }
        }
        IconButton(onClick = { adding = true }) { Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.shortcut_add)) }
    }

    if (adding) AddShortcutDialog(onDismiss = { adding = false }) { shortcut ->
        adding = false
        update(shortcuts + shortcut)
    }
    removing?.let { shortcut ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.shortcut_remove_title, label(shortcut))) },
            confirmButton = { TextButton(onClick = { update(shortcuts - shortcut); removing = null }) { Text(stringResource(R.string.action_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
private fun AddShortcutDialog(onDismiss: () -> Unit, onAdd: (Shortcut) -> Unit) {
    var label by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var action by remember { mutableStateOf(PcControlActions.KEYS) }
    val keys = action == PcControlActions.KEYS
    val valid = label.isNotBlank() && value.isNotBlank() &&
        (keys || value.startsWith("https://") || value.startsWith("http://"))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shortcut_new)) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space2)) {
                    FilterChip(selected = keys, onClick = { action = PcControlActions.KEYS }, label = { Text(stringResource(R.string.shortcut_keys)) })
                    FilterChip(selected = !keys, onClick = { action = PcControlActions.OPEN }, label = { Text(stringResource(R.string.shortcut_website)) })
                }
                Spacer(Modifier.height(Tokens.Space2))
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text(stringResource(R.string.shortcut_name)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(Tokens.Space2))
                OutlinedTextField(
                    value = value, onValueChange = { value = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(if (keys) R.string.shortcut_keys_hint else R.string.shortcut_website_hint)) }
                )
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onAdd(Shortcut(label.trim(), action, value.trim())) }) { Text(stringResource(R.string.action_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}

/** The shortcuts Pairly comes with are named in the app's language; your own keep the name you gave them. */
@Composable
private fun label(shortcut: Shortcut): String = when (shortcut.label) {
    "Show desktop" -> stringResource(R.string.shortcut_desktop)
    "Switch window" -> stringResource(R.string.shortcut_switch)
    "Close tab" -> stringResource(R.string.shortcut_close_tab)
    else -> shortcut.label
}
