package dev.pairly.android.continuity.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Window
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.ui.ContinuityTheme
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.components.DetailTopBar
import dev.pairly.android.ui.components.PairlyCard
import dev.pairly.android.ui.components.SectionLabel
import dev.pairly.android.ui.theme.Space

/** Pick the PC's desktop, an open window or an app to use from this phone. */
class PcWindowsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(LocaleText.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) RemoteViews.load(this)
        setContent { ContinuityTheme { Surface(color = MaterialTheme.colorScheme.background) { PcWindowsScreen(this, ::finish) } } }
    }

    // Back from Windows' sign-in: there are windows to list now.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        RemoteViews.load(this)
    }

    override fun onDestroy() {
        if (isFinishing) RemoteViews.closed(this)
        super.onDestroy()
    }
}

@Composable
private fun PcWindowsScreen(activity: Activity, back: () -> Unit) {
    val page by RemoteViews.page.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        DetailTopBar(stringResource(R.string.views_title), back) {
            IconButton(onClick = { RemoteViews.load(activity) }, enabled = !page.loading) { Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.views_reload)) }
        }
        PcWindowsContent(page, onOpen = { RemoteViews.open(activity, it) }, onReload = { RemoteViews.load(activity) })
    }
}

@Composable
internal fun PcWindowsContent(page: RemoteViews.Page, onOpen: (String) -> Unit, onReload: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val found = page.targets.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    val windows = found.filter { it.running }
    val apps = found.filterNot { it.running }
    val desktop = stringResource(R.string.views_desktop)
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xxl),
        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)
    ) {
        val wide: (@Composable () -> Unit) -> Unit = { content -> item(span = { GridItemSpan(maxLineSpan) }) { content() } }
        page.error?.let { error -> wide { Notice(error, stringResource(R.string.action_try_again), onReload) } }
        if (page.signIn) wide { Notice(stringResource(R.string.views_sign_in), stringResource(R.string.views_sign_in_action), onReload) }
        if (page.loading) wide {
            Row(Modifier.padding(vertical = Space.xl), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(Space.m))
                Text(stringResource(R.string.views_loading), style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (page.targets.isNotEmpty()) wide {
            OutlinedTextField(
                query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = CircleShape,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) }, placeholder = { Text(stringResource(R.string.views_search)) }
            )
        }
        if (page.desktop && (query.isBlank() || desktop.contains(query.trim(), ignoreCase = true))) wide {
            WindowTile(desktop, page.previews[RemoteViews.DESKTOP], null, Icons.Rounded.DesktopWindows, page.opening == RemoteViews.DESKTOP) { onOpen(RemoteViews.DESKTOP) }
        }
        if (windows.isNotEmpty()) wide { SectionLabel(stringResource(R.string.views_windows)) }
        items(windows, key = { it.key }) { window ->
            WindowTile(window.name, page.previews[window.key], page.icons[window.app], Icons.Rounded.Window, page.opening == window.key) { onOpen(window.key) }
        }
        if (apps.isNotEmpty()) wide { SectionLabel(stringResource(R.string.views_apps)) }
        items(apps, key = { it.key }, span = { GridItemSpan(maxLineSpan) }) { app -> AppRow(app.name, page.icons[app.app], page.opening == app.key) { onOpen(app.key) } }
        if (page.targets.isNotEmpty() && found.isEmpty()) wide {
            Text(stringResource(R.string.views_nothing, query.trim()), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WindowTile(name: String, preview: Bitmap?, icon: Bitmap?, fallback: ImageVector, opening: Boolean, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).padding(bottom = Space.xs)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (preview != null) Image(preview.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            else Icon(fallback, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
            if (opening) CircularProgressIndicator(Modifier.size(32.dp))
        }
        Row(Modifier.padding(horizontal = Space.xs).padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Space.s))
            }
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AppRow(name: String, icon: Bitmap?, opening: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(24.dp))
        else Icon(Icons.Rounded.Window, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(Space.l))
        Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (opening) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    PairlyCard(Modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) { Text(action) }
    }
}
