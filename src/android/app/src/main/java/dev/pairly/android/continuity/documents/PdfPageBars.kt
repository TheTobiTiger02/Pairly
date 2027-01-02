package dev.pairly.android.continuity.documents

import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pairly.android.R
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.ui.theme.LocalPairlyStyle
import dev.pairly.android.ui.theme.Space
import java.util.Date

@Stable
class PdfPageState {
    var document by mutableStateOf<LocalDocument?>(null)
    var loading by mutableStateOf(true)
    /** Null until the file has been looked at; false also when the user writes on it anyway. */
    var signed by mutableStateOf<Boolean?>(null)
    var tools by mutableStateOf(PdfTools())
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var unsaved by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var fingerWrites by mutableStateOf(false)
    var hasPen by mutableStateOf(false)
    var choosing by mutableStateOf(false)

    val writes: Boolean get() = document?.editable == true && signed == false
    val undecided: Boolean get() = document?.state.let { it == LocalDocument.State.Conflict || it == LocalDocument.State.Gone }
}

interface PdfPageActions {
    fun back()
    fun done()
    fun undo()
    fun redo()
    fun use(tools: PdfTools)
    fun fingerWrites(on: Boolean)
    fun elsewhere()
    fun writeAnyway()
    fun openDirectly()
}

@Composable private fun isWide() = LocalConfiguration.current.screenWidthDp >= 600

/** Everything in one bar: where the changes are on the left, the tools, and the way back to the PC. */
@Composable
fun PdfTopBar(state: PdfPageState, actions: PdfPageActions) {
    val wide = isWide()
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(if (wide) 56.dp else 52.dp).padding(start = 2.dp, end = if (wide) Space.xs else Space.s), verticalAlignment = Alignment.CenterVertically) {
                IconButton(actions::back, Modifier.size(44.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back)) }
                if (wide || !state.writes) Column(Modifier.weight(1f).padding(horizontal = Space.xs)) {
                    Text(state.document?.name.orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Status(state, actions::done)
                } else Spacer(Modifier.weight(1f))
                if (state.writes) {
                    Tools(state, actions, if (wide) 46.dp else 42.dp)
                    if (wide) VerticalDivider(Modifier.height(24.dp).padding(horizontal = Space.xs))
                    IconButton(actions::undo, Modifier.size(if (wide) 46.dp else 42.dp), enabled = state.canUndo) { Icon(Icons.AutoMirrored.Rounded.Undo, stringResource(R.string.pdf_undo), Modifier.size(22.dp)) }
                    if (wide) IconButton(actions::redo, Modifier.size(46.dp), enabled = state.canRedo) { Icon(Icons.AutoMirrored.Rounded.Redo, stringResource(R.string.pdf_redo), Modifier.size(22.dp)) }
                    Spacer(Modifier.width(if (wide) Space.s else Space.xs))
                    Button(actions::done, shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = if (wide) 18.dp else 13.dp), modifier = Modifier.height(38.dp)) {
                        Text(stringResource(if (state.undecided) R.string.documents_choose else R.string.action_done), maxLines = 1)
                    }
                }
                if (wide || !state.writes) More(state, actions)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
    Questions(state, actions)
}

/** On a phone: what has no room above. On a tablet only the space of the navigation bar. */
@Composable
fun PdfBottomBar(state: PdfPageState, actions: PdfPageActions) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (isWide() || !state.writes) return@Column
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.height(48.dp).padding(start = Space.l), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.pdf_finger), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Status(state, actions::done)
                }
                val label = stringResource(R.string.pdf_finger)
                Switch(state.fingerWrites, actions::fingerWrites, Modifier.scale(0.8f).semantics { contentDescription = label })
                More(state, actions)
            }
        }
    }
}

@Composable
private fun Status(state: PdfPageState, choose: () -> Unit) {
    val context = LocalContext.current
    val document = state.document ?: return
    val peers by Link.peers.collectAsStateWithLifecycle()
    val link by Link.status.collectAsStateWithLifecycle()
    val pc = peers.firstOrNull { it.kind == "pc" }?.name ?: stringResource(R.string.pdf_pc)
    val changed = state.unsaved || document.state == LocalDocument.State.Unsent
    val (text, color) = when {
        state.failed -> stringResource(R.string.pdf_not_saved) to MaterialTheme.colorScheme.error
        !document.editable -> stringResource(R.string.pdf_read_only) to MaterialTheme.colorScheme.onSurfaceVariant
        state.undecided -> Documents.status(context, document) to MaterialTheme.colorScheme.error
        document.state == LocalDocument.State.Refused -> stringResource(R.string.pdf_refused) to MaterialTheme.colorScheme.error
        state.unsaved || changed && link.isReady && Documents.live(context) -> stringResource(R.string.pdf_saving) to MaterialTheme.colorScheme.onSurfaceVariant
        changed -> stringResource(R.string.pdf_unsent) to LocalPairlyStyle.current.warning
        document.savedAt > 0 -> stringResource(R.string.pdf_saved, pc, DateFormat.getTimeFormat(context).format(Date(document.savedAt))) to LocalPairlyStyle.current.success
        else -> stringResource(R.string.pdf_from, pc) to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = if (state.undecided) Modifier.clickable(onClick = choose) else Modifier)
}

@Composable
private fun Tools(state: PdfPageState, actions: PdfPageActions, size: Dp) {
    var choosing by remember { mutableStateOf(false) }
    val tools = state.tools
    Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        for (tool in PdfTool.entries) {
            val selected = tools.tool == tool
            val (icon, name) = when (tool) {
                PdfTool.Pen -> PenIcon to R.string.pdf_pen
                PdfTool.Highlighter -> HighlighterIcon to R.string.pdf_highlighter
                PdfTool.Eraser -> EraserIcon to R.string.pdf_eraser
            }
            val label = stringResource(name)
            Box(Modifier.size(size).clip(RoundedCornerShape(8.dp)).selectable(selected, role = Role.RadioButton) {
                // In hand already: its colour and width.
                if (selected && tool != PdfTool.Eraser) choosing = true else actions.use(tools.copy(tool = tool))
            }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                Surface(shape = RoundedCornerShape(8.dp), modifier = Modifier.size(36.dp),
                    color = if (selected) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, null, Modifier.size(21.dp), tint = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        val label = stringResource(R.string.pdf_color)
        Box(Modifier.size(size).clip(CircleShape).clickable(role = Role.Button) { choosing = true }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            Dot(tools.color, 20.dp)
            DropdownMenu(choosing, { choosing = false }) { Look(tools) { actions.use(it) } }
        }
    }
}

@Composable
private fun Dot(color: Int, size: Dp) =
    Box(Modifier.size(size).background(Color(color), CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))

@Composable
private fun Look(tools: PdfTools, use: (PdfTools) -> Unit) {
    val marks = tools.tool == PdfTool.Highlighter
    val colors = if (marks) PdfTools.HIGHLIGHTERS else PdfTools.PENS
    val names = if (marks) listOf(R.string.pdf_yellow, R.string.pdf_green, R.string.pdf_blue, R.string.pdf_pink, R.string.pdf_orange)
        else listOf(R.string.pdf_blue, R.string.pdf_black, R.string.pdf_red, R.string.pdf_green, R.string.pdf_violet)
    val widths = listOf(R.string.pdf_thin, R.string.pdf_medium, R.string.pdf_thick)
    Column(Modifier.padding(horizontal = Space.m, vertical = Space.xs)) {
        Row(Modifier.selectableGroup()) {
            colors.forEachIndexed { index, color ->
                Choice(stringResource(names[index]), index == if (marks) tools.highlighter else tools.pen, { use(tools.withColor(index)) }) { Dot(color, 24.dp) }
            }
        }
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.Start) {
            widths.forEachIndexed { index, name ->
                Choice(stringResource(name), index == if (marks) tools.highlighterWidth else tools.penWidth, { use(tools.withWidth(index)) }) {
                    // On the paper's white, so that what is shown is what comes out, in the dark too.
                    Box(Modifier.size(34.dp, 26.dp).background(Color.White, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(24.dp, if (marks) listOf(7, 11, 16)[index].dp else listOf(1.5f, 3f, 5f)[index].dp).background(Color(tools.color), RoundedCornerShape(if (marks) 1.dp else 3.dp)))
                    }
                }
            }
        }
    }
}

@Composable
private fun Choice(name: String, selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) =
    Box(Modifier.size(46.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(8.dp), color = Color.Transparent, border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null, modifier = Modifier.size(42.dp)) {
            Box(contentAlignment = Alignment.Center) { content() }
        }
    }

@Composable
private fun More(state: PdfPageState, actions: PdfPageActions) {
    var open by remember { mutableStateOf(false) }
    var versions by remember { mutableStateOf(false) }
    val document = state.document ?: return
    Box {
        IconButton({ open = true }, Modifier.size(44.dp)) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.documents_more, document.name)) }
        DropdownMenu(open, { open = false }) {
            if (state.writes && !isWide()) DropdownMenuItem({ Text(stringResource(R.string.pdf_redo)) }, { open = false; actions.redo() }, enabled = state.canRedo)
            DropdownMenuItem({ Text(stringResource(R.string.documents_other_app)) }, { open = false; actions.elsewhere() })
            if (document.editable) DropdownMenuItem({ Text(stringResource(R.string.documents_versions)) }, { open = false; versions = true })
            if (state.writes && isWide()) DropdownMenuItem({ Text(stringResource(R.string.pdf_finger)) }, { open = false; actions.fingerWrites(!state.fingerWrites) },
                trailingIcon = { if (state.fingerWrites) Icon(Icons.Rounded.Check, null) })
        }
    }
    if (versions) Versions(document) { versions = false }
}

@Composable
private fun Questions(state: PdfPageState, actions: PdfPageActions) {
    val context = LocalContext.current
    val document = state.document ?: return
    var readOnly by remember(document.id) { mutableStateOf(false) }
    var offer by remember { mutableStateOf(false) }
    // The page may have been in the background while a notification had to be tapped for it.
    LifecycleResumeEffect(Unit) {
        offer = Documents.offerDirectly(context) && !Settings.canDrawOverlays(context)
        onPauseOrDispose {}
    }
    when {
        state.choosing && state.undecided -> ChooseVersion(document) { state.choosing = false }
        state.signed == true && document.editable && !readOnly -> AlertDialog(
            onDismissRequest = { readOnly = true },
            title = { Text(stringResource(R.string.pdf_signed_title)) },
            text = { Text(stringResource(R.string.pdf_signed_text)) },
            confirmButton = { TextButton({ actions.writeAnyway() }) { Text(stringResource(R.string.pdf_signed_write)) } },
            dismissButton = { TextButton({ readOnly = true }) { Text(stringResource(R.string.pdf_signed_read)) } })
        offer && !state.loading -> AlertDialog(
            onDismissRequest = { offer = false; Documents.offered(context) },
            title = { Text(stringResource(R.string.pdf_direct_title)) },
            text = { Text(stringResource(R.string.pdf_direct_text)) },
            confirmButton = { TextButton({ offer = false; Documents.offered(context); actions.openDirectly() }) { Text(stringResource(R.string.pdf_direct_allow)) } },
            dismissButton = { TextButton({ offer = false; Documents.offered(context) }) { Text(stringResource(R.string.pdf_direct_no)) } })
    }
}

private fun drawn(name: String, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
    paths.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
}.build()

private val PenIcon by lazy { drawn("Pen", "M4 20l1.2-4.6L16 4.600l3.400 3.400L8.600 18.800z", "M13.700 6.900l3.400 3.400") }
private val HighlighterIcon by lazy { drawn("Highlighter", "M9 13.500l6.500-9 4.500 3.300-6.500 9z", "M9 13.500l-1.200 4 1.800 1.300 3.900-2", "M4 21h16") }
private val EraserIcon by lazy { drawn("Eraser", "M4.500 14.500l8.500-9.500 6.500 5.800-7.300 8.200H8.500z", "M9 9.500l6.500 5.800", "M12 19h8") }
