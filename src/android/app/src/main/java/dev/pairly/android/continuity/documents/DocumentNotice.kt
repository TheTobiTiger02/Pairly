package dev.pairly.android.continuity.documents

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.pairly.android.R
import dev.pairly.android.ui.tr

/** One quiet notification per document that is open here: where its changes are, and the way back. */
object DocumentNotice {
    private const val ID = 726
    private const val CHANNEL = "documents"

    fun show(context: Context, document: LocalDocument) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.tr(R.string.documents_title), NotificationManager.IMPORTANCE_LOW)
            .apply { description = context.tr(R.string.documents_channel) })
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val text = Documents.status(context, document)
        val back = Intent(context, DocumentActionReceiver::class.java).putExtra("id", document.id)
        manager.notify(document.id, ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_continuity)
            .setContentTitle(document.name)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(context, 14, Intent(context, DocumentsActivity::class.java), flags))
            .apply {
                if (document.state != LocalDocument.State.Conflict && document.state != LocalDocument.State.Gone) addAction(Notification.Action.Builder(null,
                    context.tr(R.string.documents_send_back), PendingIntent.getBroadcast(context, document.id.hashCode(), back, flags)).build())
                if (Documents.shelf(context).canUndo(document.id)) addAction(Notification.Action.Builder(null, context.tr(R.string.pdf_undo),
                    PendingIntent.getBroadcast(context, document.id.hashCode(), Intent(back).setAction(DocumentActionReceiver.UNDO), flags)).build())
            }
            .build())
    }

    fun cancel(context: Context, document: LocalDocument) = context.getSystemService(NotificationManager::class.java).cancel(document.id, ID)
}

class DocumentActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val document = Documents.shelf(context).find(intent.getStringExtra("id").orEmpty()) ?: return
        if (intent.action == UNDO) Documents.undo(context, document.id) else Documents.sendOn(context, document)
    }

    companion object { const val UNDO = "undo" }
}
