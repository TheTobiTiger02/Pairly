package dev.pairly.android.continuity.documents

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/**
 * Hands a working copy to the app the user picked, and only to that app, and learns when the app
 * has finished writing into it.
 */
class DocumentFiles : ContentProvider() {
    override fun onCreate() = true

    private fun document(uri: Uri) = Documents.shelf(context!!).find(uri.pathSegments.firstOrNull().orEmpty())

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val document = document(uri) ?: throw FileNotFoundException()
        val shelf = Documents.shelf(context!!)
        val file = shelf.file(document)
        val flags = ParcelFileDescriptor.parseMode(mode)
        if (mode == "r") return ParcelFileDescriptor.open(file, flags)
        if (!document.editable) throw SecurityException("Read only")
        shelf.opened(document.id)
        return ParcelFileDescriptor.open(file, flags, closing) {
            shelf.closed(document.id)
            Documents.saved(context!!, document.id)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): MatrixCursor {
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        document(uri)?.let { document ->
            cursor.addRow(columns.map { if (it == OpenableColumns.SIZE) Documents.shelf(context!!).file(document).length() else document.name })
        }
        return cursor
    }

    override fun getType(uri: Uri) = document(uri)?.let { Documents.mime(it.name) }
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    companion object {
        private val closing by lazy { Handler(HandlerThread("documents").apply { start() }.looper) }

        // With the version in it, an app that still shows an older state is given the newer one and not just brought to the front.
        private fun uri(context: Context, document: LocalDocument): Uri =
            Uri.Builder().scheme("content").authority("${context.packageName}.documents").appendPath(document.id).appendPath(document.name)
                .appendQueryParameter("v", document.base.take(8) + if (document.editable) "w" else "").build()

        fun view(context: Context, document: LocalDocument): Intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri(context, document), Documents.mime(document.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or if (document.editable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
    }
}
