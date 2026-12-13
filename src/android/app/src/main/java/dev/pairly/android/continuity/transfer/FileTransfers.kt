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
import dev.pairly.android.continuity.handoff.Launcher
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.link.PinnedTls
import dev.pairly.android.continuity.protocol.FileOfferPayload
import dev.pairly.android.continuity.protocol.FileResultPayload
import dev.pairly.android.continuity.protocol.MessageTypes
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
        io.execute {
            val saved = runCatching { download(app, offer, token) }
                .onFailure { Log.w(TAG, "Download failed", it) }.getOrNull()
            Link.send(MessageTypes.FILE_RESULT, FileResultPayload(offer.transferId, saved != null))
            if (saved == null) {
                toast(app, "${offer.name} from your PC didn't arrive.")
                return@execute
            }
            val (uri, mime) = saved
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (dev.pairly.android.continuity.enabled(app, "autoOpen") && mime.substringBefore('/') in setOf("image", "video", "audio"))
                Launcher.start(app, open, offer.name)
            else toast(app, "Downloaded ${offer.name}")
        }
    }

    private fun download(context: Context, offer: FileOfferPayload, token: String): Pair<Uri, String> {
        if (android.os.Build.VERSION.SDK_INT < 29) error("Downloads require Android 10")
        val mime = mimeFor(offer.name, offer.mime)
        val resolver = context.contentResolver
        val request = Request.Builder().url("https://${Link.pcAddress}:${Link.FILE_PORT}/continuity/files/$token").build()
        client().newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, offer.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Pairly")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("No room in Downloads")
            try {
                resolver.openOutputStream(uri)!!.use { output -> response.body!!.byteStream().copyTo(output) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri to mime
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
