@file:SuppressLint("NewApi")
@file:OptIn(androidx.pdf.ExperimentalPdfApi::class)

package dev.pairly.android.continuity.documents

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.pdf.EditsDraft
import dev.pairly.android.R
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.ui.ContinuityTheme
import dev.pairly.android.ui.LocaleText
import dev.pairly.android.ui.UiPreferences
import dev.pairly.android.ui.theme.ThemeMode
import dev.pairly.android.ui.tr
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Writing on a PDF of the PC. What is written is saved shortly after each pause and goes to the PC. */
class PdfEditorActivity : FragmentActivity(), PdfPageFragment.Host {
    internal val state = PdfPageState()
    private lateinit var frame: PdfInkFrame
    private var session: PdfSession<EditsDraft>? = null
    private var goTo = 0
    /** The page on screen belongs to the session, and its notes count. */
    private var ready = false
    private val fragment get() = supportFragmentManager.findFragmentById(PAGES) as? PdfPageFragment
    private val shelf get() = Documents.shelf(this)

    override fun attachBaseContext(newBase: Context) {
        val base = LocaleText.wrap(newBase)
        val night = when (UiPreferences.get(base).current.themeMode) {
            ThemeMode.System -> return super.attachBaseContext(base)
            ThemeMode.Light -> Configuration.UI_MODE_NIGHT_NO
            ThemeMode.Dark -> Configuration.UI_MODE_NIGHT_YES
        }
        val look = Configuration().apply { uiMode = base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night }
        super.attachBaseContext(base)
        applyOverrideConfiguration(look)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Never the library's own restored page: it would show the file as it was before what has been saved since.
        super.onCreate(null)
        enableEdgeToEdge()
        goTo = savedInstanceState?.getInt("page") ?: 0
        state.tools = PdfTools.load(this)
        state.fingerWrites = PdfPage.fingerWrites(this)
        state.hasPen = PdfPage.hasPen(this)
        frame = PdfInkFrame(this) { fragment?.scroller() }.apply { id = PAGES; fingerWrites = state.fingerWrites }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar { PdfTopBar(state, actions) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bar { PdfBottomBar(state, actions) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        show(intent)
        watch()
    }

    private fun bar(content: @androidx.compose.runtime.Composable () -> Unit) = ComposeView(this).apply { setContent { ContinuityTheme(content) } }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val id = intent.data?.schemeSpecificPart
        if (id == session?.id) lifecycleScope.launch { refresh() }
        else { leave(); goTo = 0; show(intent) }
    }

    private fun show(intent: Intent) {
        val document = shelf.find(intent.data?.schemeSpecificPart.orEmpty()) ?: return finish()
        shelf.opened(document.id)
        Documents.openPage = document.id
        state.document = document
        state.signed = null
        // What the sitting before this one still saves comes first.
        val before = closing
        session = PdfSession(shelf, document.id, File(filesDir, "document-page/${System.nanoTime()}"), PdfPageFragment.NONE) { start, notes, into ->
            PdfPageFragment.write(applicationContext, start, notes, into)
        }
        lifecycleScope.launch {
            before?.join()
            // Left by a sitting that ended with the app.
            if (before == null) withContext(Dispatchers.IO) { File(filesDir, "document-page").deleteRecursively() }
            load()
        }
    }

    private suspend fun load() {
        val session = session ?: return
        ready = false
        state.loading = true
        try {
            withContext(Dispatchers.IO) { session.begin(); if (state.signed == null) state.signed = PdfSession.isSigned(session.start) }
        } catch (_: IOException) { return finish() }
        if (session !== this.session || supportFragmentManager.isStateSaved) return
        supportFragmentManager.beginTransaction().replace(PAGES, PdfPageFragment.of(session.start)).commitNow()
    }

    override fun pdfLoaded() {
        val page = fragment ?: return
        ready = true
        state.loading = false
        if (goTo > 0) page.shownPage = goTo
        allowWriting()
        page.viewLifecycleOwner.lifecycleScope.launch { page.canUndo.collect { state.canUndo = it } }
        page.viewLifecycleOwner.lifecycleScope.launch { page.canRedo.collect { state.canRedo = it } }
        page.viewLifecycleOwner.lifecycleScope.launch { saveInPauses(page) }
    }

    /** Password-protected, damaged, or something the library can't edit. */
    override fun pdfFailed(error: Throwable) {
        val document = state.document ?: return
        ready = false
        android.util.Log.w("Pairly", "PDF page", error)
        Documents.openElsewhere(this, document, pickApp = false)
        finish()
    }

    private fun allowWriting() {
        val page = fragment ?: return
        if (!ready) return
        val write = state.writes
        if (page.isEditModeEnabled != write) page.isEditModeEnabled = write
        if (write) page.use(state.tools)
    }

    private suspend fun saveInPauses(page: PdfPageFragment) {
        var seen: EditsDraft? = null
        var since = 0L
        while (true) {
            delay(250)
            val notes = page.notes() ?: continue
            val now = android.os.SystemClock.uptimeMillis()
            if (notes != seen) { seen = notes; since = now }
            val session = session ?: return
            state.unsaved = !session.holds(notes)
            if (state.unsaved && now - since >= 800) save(session, notes, send = Documents.live(this))
        }
    }

    private suspend fun save(session: PdfSession<EditsDraft>, notes: EditsDraft, send: Boolean): Boolean {
        val app = applicationContext
        val done = withContext(Dispatchers.IO) { runCatching { session.save(notes) } }
        state.failed = done.isFailure
        done.exceptionOrNull()?.let { android.util.Log.w("Pairly", "PDF not saved", it); delay(2_000) }
        state.unsaved = done.isFailure
        // Not waited for: a slow connection must not hold up saving here.
        if (send && done.isSuccess) Documents.launch { Documents.check(app, session.id) }
        return done.isSuccess
    }

    private fun watch() {
        lifecycleScope.launch {
            shelf.documents.map { all -> all.firstOrNull { it.id == session?.id } }.distinctUntilChanged().collect { document ->
                if (document == null) { if (!state.loading) finish(); return@collect }
                state.document = document
                allowWriting()
                reloadIfOutdated()
            }
        }
        // Asked once by itself, but never into a stroke. After that the button in the bar stays.
        lifecycleScope.launch {
            snapshotFlow { state.document?.id.takeIf { state.undecided } }.collectLatest { id ->
                state.choosing = false
                if (id == null) return@collectLatest
                while (!ready || state.unsaved || !frame.rests) delay(200)
                state.choosing = true
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { Link.status.map { it.isReady }.distinctUntilChanged().collect { if (it) refresh() } }
        }
    }

    private suspend fun refresh() {
        val id = session?.id ?: return
        withContext(Dispatchers.IO) { runCatching { shelf.refresh(id) } }
        reloadIfOutdated()
    }

    /** The PC's newer version is here. With something unsaved the page stays, and saving leads to the question which one counts. */
    private suspend fun reloadIfOutdated() {
        val (session, page) = (session ?: return) to (fragment ?: return)
        if (!ready || !session.holds(page.notes() ?: return) || !withContext(Dispatchers.IO) { session.outdated() }) return
        if (session !== this.session || !session.holds(page.notes() ?: return)) return
        goTo = page.shownPage
        load()
    }

    internal val actions = object : PdfPageActions {
        override fun back() = finish()
        override fun done() = this@PdfEditorActivity.done()
        override fun undo() { fragment?.undo() }
        override fun redo() { fragment?.redo() }
        override fun use(tools: PdfTools) {
            state.tools = tools
            tools.store(this@PdfEditorActivity)
            if (ready && state.writes) fragment?.use(tools)
        }
        override fun fingerWrites(on: Boolean) {
            state.fingerWrites = on
            frame.fingerWrites = on
            PdfPage.setFingerWrites(this@PdfEditorActivity, on)
        }
        override fun elsewhere() = saved { document -> Documents.openElsewhere(this@PdfEditorActivity, document, pickApp = true); finish() }
        override fun writeAnyway() { state.signed = false; allowWriting() }
        override fun openDirectly() {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        }
    }

    private fun saved(then: (LocalDocument) -> Unit) {
        val (session, page) = (session ?: return) to fragment
        lifecycleScope.launch {
            val notes = if (ready) page?.notes() else null
            if (notes == null || save(session, notes, send = false)) shelf.find(session.id)?.let(then)
        }
    }

    private fun done() {
        val undecided = state.undecided
        saved { document ->
            if (undecided) state.choosing = true
            else { Documents.sendOn(this, document); finish() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("page", fragment?.shownPage ?: goTo)
    }

    /** Kept through a switch between light and dark, so that undo still reaches back. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
        fragment?.paintGround()
    }

    override fun onStop() {
        super.onStop()
        val (session, page) = (session ?: return) to (fragment ?: return)
        if (!ready) return
        val app = applicationContext
        Documents.launch {
            page.notes()?.let { save(session, it, send = false) }
            Documents.check(app, session.id)
        }
    }

    /** Before the next page opens, which has to start from what this one saves. */
    override fun finish() {
        leave()
        super.finish()
    }

    override fun onDestroy() {
        leave()
        super.onDestroy()
    }

    /** Ends the sitting once everything written in it is saved. */
    private fun leave() {
        val session = session ?: return
        val page = fragment.takeIf { ready }
        val app = applicationContext
        this.session = null
        ready = false
        closing = Documents.launch {
            try {
                page?.notes()?.let { if (!save(session, it, send = false)) android.widget.Toast.makeText(app, app.tr(R.string.pdf_not_saved), android.widget.Toast.LENGTH_LONG).show() }
                Documents.launch { Documents.check(app, session.id) }
            }
            finally {
                withContext(Dispatchers.IO) { session.end() }
                Documents.shelf(app).closed(session.id)
                if (Documents.openPage == session.id) Documents.openPage = null
            }
        }
    }

    companion object {
        private val PAGES = View.generateViewId()
        private var closing: kotlinx.coroutines.Job? = null
    }
}
