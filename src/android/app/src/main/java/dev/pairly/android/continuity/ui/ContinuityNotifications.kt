package dev.pairly.android.continuity.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.pairly.android.R
import dev.pairly.android.continuity.handoff.HandoffEngine
import dev.pairly.android.continuity.link.Link
import dev.pairly.android.continuity.protocol.PeerInfo
import dev.pairly.android.ui.tr

/**
 * Continuity's notifications: the persistent link notification (which doubles as the quickest way to
 * hand something over), prompts to continue when Android blocks a direct launch, and failures.
 */
object ContinuityNotifications {
    const val PROMPT_ID = 722
    private const val RESULT_ID = 723
    private const val SUGGESTION_ID = 724
    private const val UNLOCK_ID = 725
    private const val CHANNEL_CONTINUE = "continue"
    private const val CHANNEL_RESULTS = "results"

    /**
     * One line and at most one button, for what the user most likely wants next: send what this
     * phone plays (or the page being read) to the PC, else continue what the PC has, else send
     * what this phone shows.
     */
    fun addAction(context: Context, builder: NotificationCompat.Builder) {
        if (!dev.pairly.android.continuity.sharing(context)) return
        val pc = Link.peers.value.firstOrNull { it.kind == "pc" }
        val pcActivity = pc?.activities?.firstOrNull()
        // What this phone would send: what plays here, else the page open in the browser (pages are
        // only listed while their browser is in front), else the first thing listed.
        val locals = HandoffEngine.local.value
        val sendable = locals.firstOrNull { it.playback?.playing == true }
            ?: locals.firstOrNull { it.kind == dev.pairly.android.continuity.protocol.ActivityKind.WebPage }
        val local = sendable ?: locals.firstOrNull()
        val intent = when {
            local != null && (sendable != null || pcActivity == null) -> HandoffActionReceiver.send(context, local.id)
            pcActivity != null && pc != null -> HandoffActionReceiver.pull(context, pc)
            else -> return
        }
        val label = if (intent.action == HandoffActionReceiver.ACTION_SEND) R.string.continue_send else R.string.continue_here
        val pending = PendingIntent.getBroadcast(context, 12, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        builder.addAction(R.drawable.ic_continuity, context.tr(label), pending)
    }

    fun clear(context: Context) {
        cancelSuggestion(context)
        context.getSystemService(NotificationManager::class.java).cancel(PROMPT_ID)
        updateLink(context)
    }

    fun updateLink(context: Context) {
        dev.pairly.android.network.PairlyConnectionService.instance?.refreshActions()
        // The Edge panel shows the same state; the broadcast goes nowhere when it isn't built in.
        if (context.resources.getBoolean(R.bool.edge_panel))
            context.sendBroadcast(Intent(ACTION_EDGE_REFRESH).setClassName(context, EDGE_PANEL))
    }

    const val ACTION_EDGE_REFRESH = "dev.pairly.android.continuity.EDGE_REFRESH"
    private const val EDGE_PANEL = "dev.pairly.android.continuity.ui.EdgePanelProvider"

    /** Android blocked a direct start: ask the user to tap once instead. */
    fun continuePrompt(context: Context, intent: Intent, title: String) {
        ensureChannels(context)
        val pending = PendingIntent.getActivity(context, 10, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL_CONTINUE)
            .setSmallIcon(R.drawable.ic_continuity)
            .setContentTitle(context.tr(R.string.choose_continue, title))
            .setContentText(context.tr(R.string.prompt_text))
            .setContentIntent(pending)
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(PROMPT_ID, notification)
    }

    /** The PC has started and waits at its sign-in screen; the fingerprint is asked for once Pairly is open. */
    fun unlock(context: Context) {
        ensureChannels(context)
        val open = Intent(context, dev.pairly.android.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = Notification.Builder(context, CHANNEL_CONTINUE)
            .setSmallIcon(R.drawable.ic_continuity)
            .setContentTitle(context.tr(R.string.unlock_ready_title))
            .setContentText(context.tr(R.string.unlock_ready_text))
            .setContentIntent(PendingIntent.getActivity(context, 13, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(UNLOCK_ID, notification)
    }

    fun cancelUnlock(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(UNLOCK_ID)

    /** "Continue X from your PC?" with a one-tap action, shown when the phone is picked up. */
    /** Offers [activity] from [pc]; it goes away by itself after [lastsMs] (a minute: offered on unlock, while looking). */
    fun suggestion(context: Context, pc: PeerInfo, activity: dev.pairly.android.continuity.protocol.Activity, lastsMs: Long = 60_000) {
        ensureChannels(context)
        suggested = pc.deviceId to activity.id
        val pull = HandoffActionReceiver.pull(context, pc.copy(activities = listOf(activity)))
        val pending = PendingIntent.getBroadcast(context, 11, pull, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL_CONTINUE)
            .setSmallIcon(R.drawable.ic_continuity)
            .setContentTitle(context.tr(R.string.suggestion_title, activity.title))
            .setContentText(listOfNotNull(pc.name, activity.subtitle).joinToString(" · "))
            .setContentIntent(pending)
            .addAction(Notification.Action.Builder(null, context.tr(R.string.continue_here), pending).build())
            .setAutoCancel(true)
            .setTimeoutAfter(lastsMs)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(SUGGESTION_ID, notification)
    }

    /** The (device, activity) the current suggestion offers, until it is withdrawn. */
    @Volatile var suggested: Pair<String, String>? = null
        private set

    fun cancelSuggestion(context: Context) {
        suggested = null
        context.getSystemService(NotificationManager::class.java).cancel(SUGGESTION_ID)
    }

    fun result(context: Context, title: String, text: String, lastsMs: Long? = 15_000) {
        ensureChannels(context)
        val notification = Notification.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_continuity)
            .setContentTitle(title)
            .setContentText(HandoffTexts.show(context, text))
            .setStyle(Notification.BigTextStyle().bigText(HandoffTexts.show(context, text)))
            .setAutoCancel(true)
            .apply { if (lastsMs != null) setTimeoutAfter(lastsMs) }
            .build()
        context.getSystemService(NotificationManager::class.java).notify(RESULT_ID, notification)
    }

    private fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CONTINUE, context.tr(R.string.channel_prompts), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.tr(R.string.channel_prompts_detail)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULTS, context.tr(R.string.channel_problems), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.tr(R.string.channel_problems_detail)
            }
        )
    }
}

/** Notification and tile buttons land here. */
class HandoffActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!dev.pairly.android.continuity.sharing(context)) return
        when (intent.action) {
            ACTION_SEND -> HandoffEngine.sendTo(activityId = intent.getStringExtra(EXTRA_ACTIVITY))
            ACTION_PULL_PC -> HandoffEngine.pullFromPc()
            ACTION_PULL -> {
                context.getSystemService(NotificationManager::class.java).cancel(ContinuityNotifications.PROMPT_ID)
                ContinuityNotifications.cancelSuggestion(context)
                HandoffEngine.pull(
                    intent.getStringExtra(EXTRA_SOURCE) ?: Link.hostId,
                    intent.getStringExtra(EXTRA_ACTIVITY),
                    intent.getStringExtra(EXTRA_TITLE).orEmpty()
                )
            }
        }
    }

    companion object {
        const val ACTION_SEND = "dev.pairly.android.continuity.SEND_TO_PC"
        const val ACTION_PULL = "dev.pairly.android.continuity.CONTINUE_HERE"
        /** Continues whatever the PC shows when tapped (the Edge panel's button). */
        const val ACTION_PULL_PC = "dev.pairly.android.continuity.CONTINUE_FROM_PC"
        /** Stops the ringing the PC started. */
        const val ACTION_STOP_RING = "dev.pairly.android.continuity.STOP_RING"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_ACTIVITY = "activity"
        private const val EXTRA_TITLE = "title"

        fun send(context: Context, activityId: String? = null) = Intent(context, HandoffActionReceiver::class.java)
            .setAction(ACTION_SEND)
            .putExtra(EXTRA_ACTIVITY, activityId)

        fun pullFromPc(context: Context) = Intent(context, HandoffActionReceiver::class.java).setAction(ACTION_PULL_PC)

        fun stopRinging(context: Context) = Intent(context, HandoffActionReceiver::class.java).setAction(ACTION_STOP_RING)

        fun pull(context: Context, peer: PeerInfo) = Intent(context, HandoffActionReceiver::class.java)
            .setAction(ACTION_PULL)
            .putExtra(EXTRA_SOURCE, peer.deviceId)
            .putExtra(EXTRA_ACTIVITY, peer.activities.firstOrNull()?.id)
            .putExtra(EXTRA_TITLE, peer.activities.firstOrNull()?.title)
    }
}
