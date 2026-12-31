package dev.pairly.android.continuity.transfer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import dev.pairly.android.R
import dev.pairly.android.continuity.handoff.Launcher
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.PinnedTls
import dev.pairly.android.continuity.protocol.FileOfferPayload
import dev.pairly.android.continuity.protocol.FileResultPayload
import dev.pairly.android.continuity.protocol.MessageTypes
import dev.pairly.android.features.files.IncomingFile
import dev.pairly.android.features.files.IncomingFiles
import dev.pairly.android.ui.tr
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Request

/** Shared-folder downloads use the certificate pinned by Pairly. */
object FileTransfers {
    private val io = Executors.newSingleThreadExecutor()
    private const val TAG = "ContinuityFiles"
    /** The PC sent a file: save it in Download/Pairly and open it. */
    fun onOffer(context: Context, offer: FileOfferPayload) {
        val token = offer.token ?: return
        val app = context.applicationContext
        // Asked for in the file list: go on with that row. Sent by the PC on its own: a new one.
        val id = PcFiles.answered(offer.name) ?: offer.transferId.also { IncomingFiles.begin(IncomingFile(it, offer.name, offer.size)) }
        io.execute {
            if (IncomingFiles.isCancelled(id)) {
                Link.send(MessageTypes.FILE_RESULT, FileResultPayload(offer.transferId, false))
                return@execute
            }
            val saved = runCatching { download(app, id, offer, token) }
                .onFailure { Log.w(TAG, "Download failed", it) }.getOrNull()
            Link.send(MessageTypes.FILE_RESULT, FileResultPayload(offer.transferId, saved != null))
            if (saved == null) {
                val stopped = IncomingFiles.isCancelled(id)
                IncomingFiles.failed(id)
                if (!stopped) toast(app, app.tr(R.string.transfer_not_arrived, offer.name))
                return@execute
            }
            val (uri, mime) = saved
            IncomingFiles.saved(id, offer.name, uri, mime)
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (dev.pairly.android.continuity.enabled(app, "autoOpen") && mime.substringBefore('/') in setOf("image", "video", "audio"))
                Launcher.start(app, open, offer.name)
            else toast(app, app.tr(R.string.transfer_downloaded, offer.name))
        }
    }

    private fun download(context: Context, id: String, offer: FileOfferPayload, token: String): Pair<Uri, String> {
        if (android.os.Build.VERSION.SDK_INT < 29) error("Downloads require Android 10")
        val mime = mimeFor(offer.name, offer.mime)
        val resolver = context.contentResolver
        val request = Request.Builder().url("https://${Link.pcAddress}:${Link.FILE_PORT}/continuity/files/$token").build()
        val call = client().newCall(request)
        IncomingFiles.receiving(id) { call.cancel() }
        call.execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, offer.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Pairly")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("No room in Downloads")
            try {
                resolver.openOutputStream(uri)!!.use { output -> copy(id, response.body!!.byteStream(), output) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri to mime
        }
    }

    private fun copy(id: String, input: java.io.InputStream, output: java.io.OutputStream) {
        val buffer = ByteArray(128 * 1024)
        var received = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return
            if (IncomingFiles.isCancelled(id)) throw java.io.IOException("Stopped on the phone.")
            output.write(buffer, 0, read)
            received += read
            IncomingFiles.progress(id, received)
        }
    }

    /** What Android calls the file's type: from its name, since the PC only knows media types. */
    fun mimeFor(name: String, offered: String?): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: offered?.takeIf { it.isNotBlank() } ?: "application/octet-stream"

    /** Big files: no time limit on the transfer itself, only on connecting and on each stall. */
    private fun client() = PinnedTls.newClient(Link.pcFingerprint).newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun toast(context: Context, text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }
}
