package dev.pairly.android.continuity.documents

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.format.DateFormat
import android.widget.Toast
import dev.pairly.android.R
import dev.pairly.android.continuity.handoff.Launcher
import dev.pairly.android.continuity.handoff.OpenResult
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.PinnedTls
import dev.pairly.android.continuity.protocol.Activity
import dev.pairly.android.continuity.protocol.ActivityApp
import dev.pairly.android.continuity.protocol.ActivityDocument
import dev.pairly.android.continuity.protocol.ActivityKind
import dev.pairly.android.continuity.protocol.ChoiceKinds
import dev.pairly.android.continuity.protocol.Envelope
import dev.pairly.android.continuity.protocol.HandoffChoice
import dev.pairly.android.continuity.protocol.HandoffStatus
import dev.pairly.android.continuity.protocol.Wire
import dev.pairly.android.continuity.protocol.Wire.read
import dev.pairly.android.continuity.transfer.FileTransfers
import dev.pairly.android.continuity.ui.ChoicePrompt
import dev.pairly.android.ui.tr
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody

/** What the phone asks the PC about documents (`document.*`). */
@Serializable
data class DocumentRequest(val requestId: String, val id: String? = null, val key: String? = null, val name: String? = null, val target: String? = null)

@Serializable
data class RecentDocument(val key: String, val name: String, val folder: String? = null, val opened: String? = null)

@Serializable
data class DocumentVersion(val key: String, val at: String, val size: Long)

@Serializable
private data class RecentsPayload(val requestId: String, val documents: List<RecentDocument>)

@Serializable
private data class TicketPayload(val requestId: String, val document: ActivityDocument? = null)

@Serializable
private data class VersionsPayload(val requestId: String, val versions: List<DocumentVersion>)

/**
 * The PC's documents on this phone: opens them in the app picked for that kind of file, and sends
 * back what the app saves.
 */
object Documents {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checks = ConcurrentHashMap<String, Job>()
    private val answers = ConcurrentHashMap<String, CompletableDeferred<Envelope>>()
    private val recentFlow = MutableStateFlow<List<RecentDocument>?>(null)
    /** What was opened lately on the PC; null until it answered. */
    val recent: StateFlow<List<RecentDocument>?> = recentFlow.asStateFlow()
    /** The document Pairly's own page shows. */
    @Volatile var openPage: String? = null
    @Volatile private var shelf: DocumentShelf? = null

    fun shelf(context: Context): DocumentShelf = shelf ?: synchronized(this) {
        shelf ?: DocumentShelf(File(context.applicationContext.filesDir, "documents"), Pc).also { shelf = it }
    }

    fun mime(name: String) = FileTransfers.mimeFor(name, null)
    private fun options(context: Context) = context.getSharedPreferences("documents", Context.MODE_PRIVATE)

    /** The connected PC takes part. Older versions don't say so. */
    fun supported(context: Context) = options(context).getBoolean("pc/${Link.hostId}", false)

    /** The PC shows a document while it is written on, so every change is worth sending at once. */
    fun live(context: Context) = options(context).getBoolean("live/${Link.hostId}", false)

    /** Offered once, after a document had to be tapped open. */
    fun offerDirectly(context: Context) = options(context).run { getBoolean("tapped", false) && !getBoolean("offered", false) }
    fun offered(context: Context) = options(context).edit().putBoolean("offered", true).apply()

    /** What a page saved has to arrive even when the page closes right after. */
    fun launch(run: suspend CoroutineScope.() -> Unit) = scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED, run)

    fun onAccess(context: Context, payload: JsonObject) {
        recentFlow.value = null
        val on = payload["documents"]?.jsonPrimitive?.contentOrNull == "true"
        options(context).edit().putBoolean("pc/${Link.hostId}", on)
            .putBoolean("live/${Link.hostId}", payload["documentWindow"]?.jsonPrimitive?.contentOrNull == "true").apply()
        if (on) onReady(context)
    }

    /** Connected again: what was saved meanwhile goes to the PC. */
    private fun onReady(context: Context) = scope.launch {
        val shelf = shelf(context)
        shelf.tidy()
        shelf.documents.value.filter { it.hostId == Link.hostId }.forEach { check(context, it.id) }
    }

    /** Forget PC: its documents go too, except changes that never reached it. */
    fun forgetPc(context: Context) = scope.launch {
        val shelf = shelf(context)
        shelf.documents.value.forEach { if (!shelf.forgetIfSent(it)) return@forEach; DocumentNotice.cancel(context, it) }
    }

    /** An app closed the file after writing. Many write several times in a row; the last one counts. */
    fun saved(context: Context, id: String) {
        val app = context.applicationContext
        checks.put(id, scope.launch { delay(1_200); check(app, id) })?.cancel()
    }

    suspend fun check(context: Context, id: String): LocalDocument? = withContext(Dispatchers.IO) {
        val before = shelf(context).find(id) ?: return@withContext null
        val after = runCatching { shelf(context).sync(id) }.getOrNull() ?: return@withContext null
        if (after != before) DocumentNotice.show(context, after)
        after
    }

    /** Opens what a device handed over. */
    suspend fun open(context: Context, activity: Activity): OpenResult {
        val offer = activity.document
        val id = offer?.id
        val token = offer?.token
        if (offer == null || id == null || token == null) return OpenResult(HandoffStatus.Failed, "Couldn't get the file from your PC.")
        val document = try {
            withContext(Dispatchers.IO) { shelf(context).bring(LocalDocument(id, Link.hostId, offer.name, token, offer.editable)) }
        } catch (_: IOException) { return OpenResult(HandoffStatus.Failed, "Couldn't get the file from your PC.") }
        return start(context, document)
    }

    /** Opens it again, with what changed on the PC since. */
    fun reopen(context: Context, document: LocalDocument, pickApp: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            val newest = if (document.hostId == Link.hostId) runCatching { shelf(app).bring(document) }.getOrDefault(document) else document
            val result = start(app, newest, pickApp)
            if (result.status == HandoffStatus.Failed && result.detail != null) say(app, dev.pairly.android.continuity.ui.HandoffTexts.show(app, result.detail))
        }
    }

    /** For a PDF that Pairly's own page can't show. */
    fun openElsewhere(context: Context, document: LocalDocument, pickApp: Boolean) {
        val app = context.applicationContext
        scope.launch {
            val result = start(app, document, pickApp, page = false)
            if (result.status == HandoffStatus.Failed && result.detail != null) say(app, dev.pairly.android.continuity.ui.HandoffTexts.show(app, result.detail))
        }
    }

    private suspend fun start(context: Context, document: LocalDocument, pickApp: Boolean = false, page: Boolean = PdfPage.supported(document.name)): OpenResult {
        var view = DocumentFiles.view(context, document)
        val app = app(context, document, view, pickApp, page) ?: return OpenResult(HandoffStatus.Failed,
            if (apps(context, view).isEmpty()) "No app on this phone opens this kind of file." else null)
        if (app.packageName == context.packageName) view = PdfPage.intent(context, document)
        else { view.component = app; withContext(Dispatchers.IO) { shelf(context).lend(document.id) } }
        val started = Launcher.start(context, view, document.name)
        if (!started) options(context).edit().putBoolean("tapped", true).apply()
        DocumentNotice.show(context, document)
        return if (started) OpenResult(HandoffStatus.Opened, openedPackage = app.packageName) else OpenResult(HandoffStatus.Fallback, "Tap the notification to continue.")
    }

    private fun apps(context: Context, view: Intent): List<ComponentName> = context.packageManager.queryIntentActivities(view, 0)
        .map { it.activityInfo }.filter { it.exported && it.packageName != context.packageName }
        .distinctBy { it.packageName }.map { ComponentName(it.packageName, it.name) }

    /** The app for this kind of file: asked for once, then remembered. */
    private suspend fun app(context: Context, document: LocalDocument, view: Intent, ask: Boolean, page: Boolean): ComponentName? {
        val own = ComponentName(context, PdfEditorActivity::class.java)
        val apps = apps(context, view) + if (page) listOf(own) else emptyList()
        // Apps remembered for PDFs before Pairly had its own page were picked without that choice.
        val kind = (if (page) "usual/" else "app/") + mime(document.name)
        val usual = options(context).getString(kind, null)
        if (!ask) {
            apps.firstOrNull { it.packageName == usual }?.let { return it }
            if (page) return own
            if (apps.size < 2) return apps.firstOrNull()
        } else if (apps.isEmpty()) return null
        val packages = context.packageManager
        val choices = apps.map { app ->
            HandoffChoice(ChoiceKinds.APP, packages.getApplicationLabel(packages.getApplicationInfo(app.packageName, 0)).toString(), appId = app.packageName)
        }.sortedBy { it.label.lowercase() }
        val subject = Activity("document:${document.id}", Link.hostId, ActivityKind.WindowStream, document.name,
            ActivityApp(context.tr(R.string.documents_kind, document.extension.uppercase()), "document"), Wire.time())
        val picked = ChoicePrompt.ask(context, subject, Link.deviceId, choices, choices.firstOrNull { it.appId == usual }, ranked = false) ?: return null
        if (picked.remember) options(context).edit().putString(kind, picked.appId).apply()
        return apps.firstOrNull { it.packageName == picked.appId }
    }

    /** Opens it on the PC again, or on [target], with everything saved here. */
    fun sendOn(context: Context, document: LocalDocument, target: String? = null) {
        val app = context.applicationContext
        scope.launch {
            val now = runCatching { shelf(app).sync(document.id) }.getOrNull() ?: return@launch
            DocumentNotice.show(app, now)
            if (now.state != LocalDocument.State.Synced && now.state != LocalDocument.State.Waiting) return@launch say(app, status(app, now))
            val sent = now.hostId == Link.hostId && Link.send(if (target == null && live(app)) "document.show" else "document.open", DocumentRequest(Wire.newId(), now.id, target = target ?: Link.hostId))
            say(app, app.tr(if (!sent) R.string.share_not_connected else if (target == null) R.string.share_link_opened else R.string.documents_sent_on))
            if (sent && now.state == LocalDocument.State.Synced) DocumentNotice.cancel(app, now)
        }
    }

    fun resolve(context: Context, document: LocalDocument, how: Resolution) {
        val app = context.applicationContext
        scope.launch {
            var after = runCatching { shelf(app).resolve(document.id, how) }.getOrNull()
            // Forgotten by the PC: it comes back as a new document there.
            if (document.state == LocalDocument.State.Gone && how == Resolution.Mine && after?.state == LocalDocument.State.Gone)
                after = shelf(app).file(document).inputStream().use { create(app, document.name, it) }?.also { shelf(app).forget(document.id) } ?: after
            if (after == null) say(app, app.tr(R.string.share_not_connected)) else { DocumentNotice.show(app, after); say(app, status(app, after)) }
        }
    }

    /** A changed copy an app shared: it becomes the document's new content. [updated] hears how it went, or a short message says it. */
    fun update(context: Context, document: LocalDocument, uri: Uri, done: () -> Unit, updated: ((LocalDocument?) -> Unit)? = null) = copying(context, uri, done) { app, content ->
        val after = try { shelf(app).take(document.id, content) } catch (error: IOException) { if (updated == null) throw error else null }
        after?.let { DocumentNotice.show(app, it); if (updated == null) say(app, status(app, it)) }
        if (updated != null) withContext(Dispatchers.Main) { updated(after) }
    }

    /** Brings back what was there before an app shared its copy. */
    fun undo(context: Context, id: String) {
        val app = context.applicationContext
        scope.launch {
            val after = runCatching { shelf(app).undo(id) }.getOrNull()
            after?.let { DocumentNotice.show(app, it) }
            say(app, app.tr(if (after == null) R.string.documents_undo_late else R.string.documents_undone))
        }
    }

    /** A document that starts here goes to the PC and opens there, or on [target]. */
    fun send(context: Context, name: String, uri: Uri, target: String?, done: () -> Unit) = copying(context, uri, done) { app, content ->
        val document = create(app, name, content) ?: return@copying say(app, app.tr(R.string.share_not_connected))
        sendOn(app, document, target)
    }

    private suspend fun create(context: Context, name: String, content: java.io.InputStream): LocalDocument? {
        val ticket = ask<TicketPayload>("document.create", DocumentRequest(Wire.newId(), name = name))?.document ?: return null
        return shelf(context).create(LocalDocument(ticket.id ?: return null, Link.hostId, ticket.name, ticket.token ?: return null, editable = true), content)
    }

    /** Opens the shared file while the caller still may, then works on without it. */
    private fun copying(context: Context, uri: Uri, done: () -> Unit, run: suspend (Context, java.io.InputStream) -> Unit) {
        val app = context.applicationContext
        scope.launch {
            val content = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            withContext(Dispatchers.Main) { done() }
            if (content == null) say(app, app.tr(R.string.share_failed))
            else try { content.use { run(app, it) } } catch (_: IOException) { say(app, app.tr(R.string.share_failed)) }
        }
    }

    fun nameOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    fun askRecent() {
        scope.launch { ask<RecentsPayload>("document.recent", DocumentRequest(Wire.newId()))?.let { recentFlow.value = it.documents } }
    }

    fun openRecent(item: RecentDocument, target: String? = null) = Link.send("document.get", DocumentRequest(Wire.newId(), key = item.key, target = target))

    /** The document an activity of the PC shows, on [target]. */
    fun openFrom(activity: Activity, target: String) = Link.send("document.get", DocumentRequest(Wire.newId(), id = activity.id, target = target))

    suspend fun versions(document: LocalDocument): List<DocumentVersion>? =
        ask<VersionsPayload>("document.versions", DocumentRequest(Wire.newId(), document.id))?.versions

    fun restore(context: Context, document: LocalDocument, version: DocumentVersion) {
        val app = context.applicationContext
        scope.launch {
            val done = ask<TicketPayload>("document.restore", DocumentRequest(Wire.newId(), document.id, key = version.key))?.document != null
            if (done) runCatching { if (openPage == document.id) shelf(app).refresh(document.id) else shelf(app).bring(document) }
            say(app, app.tr(if (done) R.string.documents_restored else R.string.documents_restore_failed))
        }
    }

    fun receive(context: Context, message: Envelope) {
        val payload = message.payload.jsonObject
        if (message.type == "document.settled") payload["id"]?.jsonPrimitive?.contentOrNull?.let { id ->
            shelf(context).settled(id)
            shelf(context).find(id)?.let { DocumentNotice.show(context, it) }
        } else if (message.type == "document.changed") payload["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it == openPage }?.let { id ->
            scope.launch { shelf(context).refresh(id) }
        } else answers.remove(payload["requestId"]?.jsonPrimitive?.contentOrNull)?.complete(message)
    }

    private suspend inline fun <reified T> ask(type: String, request: DocumentRequest): T? {
        val answer = CompletableDeferred<Envelope>()
        answers[request.requestId] = answer
        return try {
            if (!Link.send(type, request)) null else withTimeoutOrNull(8_000) { answer.await() }?.read<T>()
        } finally { answers.remove(request.requestId) }
    }

    /** One line on where its changes are. */
    fun status(context: Context, document: LocalDocument): String = when (document.state) {
        LocalDocument.State.Synced -> when {
            !document.editable -> context.tr(R.string.documents_read_only)
            document.savedAt > 0 -> context.tr(R.string.documents_saved_at, time(context, document.savedAt))
            else -> context.tr(R.string.documents_saves_back)
        }
        LocalDocument.State.Unsent -> context.tr(R.string.documents_unsent)
        LocalDocument.State.Waiting -> context.tr(R.string.documents_waiting)
        LocalDocument.State.Conflict -> context.tr(R.string.documents_conflict)
        LocalDocument.State.Gone -> context.tr(R.string.documents_gone)
        LocalDocument.State.Refused -> context.tr(R.string.documents_refused)
    }

    private fun time(context: Context, at: Long): String {
        val clock = DateFormat.getTimeFormat(context).format(Date(at))
        return if (android.text.format.DateUtils.isToday(at)) clock else DateFormat.getDateFormat(context).format(Date(at)) + " " + clock
    }

    private fun say(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    }

    /** The pinned connection to the PC's files. */
    private object Pc : DocumentRemote {
        private fun request(document: LocalDocument): Request.Builder {
            if (!Link.isReady || Link.hostId != document.hostId) throw IOException("Not connected.")
            return Request.Builder().url("https://${Link.pcAddress}:${Link.FILE_PORT}/continuity/documents/${document.id}")
                .header("X-Pairly-Device", Link.deviceId).header("Authorization", "Bearer ${document.token}")
        }

        private fun client() = PinnedTls.newClient(Link.pcFingerprint).newBuilder()
            .readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()

        override suspend fun fetch(document: LocalDocument, have: String, into: File): DocumentRemote.Fetched? =
            client().newCall(request(document).header("X-Pairly-Have", have).build()).execute().use { response ->
                val editable = response.header("X-Pairly-Editable") == "1"
                val waiting = response.header("X-Pairly-Waiting") == "1"
                when (response.code) {
                    200 -> {
                        response.body!!.byteStream().use { input -> into.outputStream().use { input.copyTo(it) } }
                        DocumentRemote.Fetched.New(response.header("X-Pairly-Hash").orEmpty(), editable, waiting)
                    }
                    304 -> DocumentRemote.Fetched.Same(editable, waiting)
                    404, 410 -> null
                    else -> throw IOException("HTTP ${response.code}")
                }
            }

        override suspend fun push(document: LocalDocument, content: File, hash: String, mode: String): LocalDocument.State {
            val request = request(document).header("X-Pairly-Base", document.base).header("X-Pairly-Hash", hash).header("X-Pairly-Mode", mode)
                .put(content.asRequestBody("application/octet-stream".toMediaType())).build()
            return client().newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> when (Wire.json.parseToJsonElement(response.body!!.string()).jsonObject["state"]?.jsonPrimitive?.contentOrNull) {
                        "saved" -> LocalDocument.State.Synced
                        "waiting" -> LocalDocument.State.Waiting
                        "conflict" -> LocalDocument.State.Conflict
                        else -> LocalDocument.State.Gone
                    }
                    403 -> LocalDocument.State.Refused
                    404 -> LocalDocument.State.Gone
                    else -> throw IOException("HTTP ${response.code}")
                }
            }
        }
    }
}
