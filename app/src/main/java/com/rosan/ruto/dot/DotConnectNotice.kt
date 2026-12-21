package com.rosan.ruto.dot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.rosan.ruto.R
import com.rosan.ruto.dot.DotNoticePlan.Action
import com.rosan.ruto.service.KeepAliveService
import com.rosan.ruto.ui.activity.DotPreviewBubbleActivity
import com.rosan.ruto.ui.activity.MainActivity

internal val DotHelpReason.messageRes: Int
    get() = when (this) {
        DotHelpReason.DECISION -> R.string.dot_help_decision
        DotHelpReason.VERIFICATION -> R.string.dot_help_verification
        DotHelpReason.BLOCKED -> R.string.dot_help_blocked
        DotHelpReason.UNCERTAIN_RESULT -> R.string.dot_help_uncertain
    }

internal val DotMainAccess.titleRes: Int
    get() = when {
        pending && requestedControl -> R.string.dot_main_ask_control
        pending -> R.string.dot_main_ask_view
        control -> R.string.dot_main_control_active
        else -> R.string.dot_main_view_active
    }

internal object DotConnectNotice {
    private const val CHANNEL = "dot_connections"
    private const val MAIN_READ = 8058

    private fun broadcast(context: Context, action: String) = PendingIntent.getBroadcast(context, 0,
        Intent(context, StopDotShareReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    fun mainConnected(entry: DotShareController.Active) {
        val context = entry.context
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, context.getString(R.string.dot_notice_main_channel), NotificationManager.IMPORTANCE_HIGH
        ))
        val stop = broadcast(context, entry.stopAction)
        runCatching {
            manager.notify(MAIN_READ, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_dot_face)
                .setContentTitle(context.getString(R.string.dot_notice_main_title))
                .setContentText(context.getString(R.string.dot_notice_main_body))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setTimeoutAfter(60_000L)
                .setAutoCancel(true)
                .addAction(0, context.getString(R.string.dot_notice_stop), stop)
                .build())
        }
    }

    fun listening(entry: DotShareController.Active, link: DotShareController.Preview?, changedTurn: Boolean) {
        val turn = entry.noticeTurn.control
        val submitted = runCatching { publish(entry, link, changedTurn) }.getOrDefault(false)
        // MCP only acknowledges the status card, regardless of the bubble channel or shortcut.
        turn.request?.submitted?.complete(submitted)
    }

    private fun publish(
        entry: DotShareController.Active, link: DotShareController.Preview?, changedTurn: Boolean
    ): Boolean {
        val context = entry.context
        val ticket = entry.noticeTurn
        val turn = ticket.control
        val main = turn.main
        val plan = DotNoticePlan(turn, link != null, entry.server.remainingSeconds(), SystemClock.elapsedRealtime())
        fun open(intent: Intent) = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val content = open(if (main != null || link == null) MainActivity.dotIntent(context)
            else MainActivity.previewIntent(context, link.id))
        val title = when {
            main != null -> main.titleRes
            turn.request != null -> R.string.dot_help_title
            turn.owner -> R.string.dot_owner_active
            link == null -> R.string.dot_notice_sharing_title
            else -> R.string.dot_notice_secondary_title
        }
        val body = when {
            main != null -> if (main.pending) R.string.dot_main_review_notice else R.string.dot_main_active_notice
            turn.request != null -> turn.request.reason.messageRes
            turn.owner -> R.string.dot_owner_hint
            entry.session.target == null -> R.string.dot_no_target
            link == null -> R.string.dot_notice_waiting
            entry.canInteract -> R.string.dot_notice_secondary_body
            else -> R.string.dot_notice_read_only
        }
        val status = when (entry.mcp.status.value) {
            DotMcpTunnel.Status.OFF -> R.string.dot_notice_offline
            DotMcpTunnel.Status.CONNECTING -> R.string.dot_notice_connecting
            DotMcpTunnel.Status.READY -> R.string.dot_notice_online
            DotMcpTunnel.Status.RECONNECTING, DotMcpTunnel.Status.TIMED_OUT -> R.string.dot_notice_reconnecting
            DotMcpTunnel.Status.ACCESS_DENIED -> R.string.dot_notice_denied
            DotMcpTunnel.Status.ERROR -> R.string.dot_notice_error
        }
        val urgent = changedTurn && (turn.request != null || main?.pending == true)
        val notice = NotificationCompat.Builder(context, KeepAliveService.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_dot_face)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentTitle(context.getString(title))
            .setContentText(context.getString(body))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(body)))
            .setSubText(context.getString(status))
            .setContentIntent(content)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(!urgent)
            .setOngoing(true)
            .setShowWhen(false)
        if (!urgent) notice.setSilent(true)
        plan.countdownMillis?.let { remaining ->
            val label = if (plan.requestCountdown) R.string.dot_notice_request_time else R.string.dot_notice_share_time
            notice.setSubText(context.getString(label, context.getString(status)))
                .setWhen(System.currentTimeMillis() + remaining)
                .setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        }
        for (action in plan.actions) {
            val (label, intent) = when (action) {
                Action.VIEW -> R.string.dot_notice_view to if (Build.VERSION.SDK_INT >= 30)
                    open(DotPreviewBubbleActivity.viewIntent(context, checkNotNull(link).id)) else content
                Action.TAKE_OVER -> R.string.dot_take_over to open(
                    DotPreviewBubbleActivity.takeIntent(context, checkNotNull(link).id, ticket.takeOverAction))
                // The owner confirms handback on the visible, unlocked preview. A notification
                // listener with access to its PendingIntent must never restore remote access.
                Action.REVIEW_RETURN -> R.string.dot_notice_review_return to content
                Action.REVIEW_MAIN -> R.string.dot_main_review to content
                Action.END_MAIN -> (if (main?.pending == true) R.string.dot_main_deny else R.string.dot_main_end) to
                    broadcast(context, ticket.endMainAction)
                Action.STOP -> R.string.dot_notice_stop to broadcast(context, entry.stopAction)
            }
            notice.addAction(0, context.getString(label), intent)
        }
        if (DotShareController.active.value !== entry || !entry.server.isActive ||
            entry.session.control.value !== turn || link?.current() == false) return false
        return KeepAliveService.updateSharing(context, notice.build())
    }

    fun clear(context: Context) {
        runCatching { KeepAliveService.updateSharing(context, null) }
        context.getSystemService(NotificationManager::class.java)?.cancel(MAIN_READ)
        DotPreviewNotice.clear(context)
    }
}

class StopDotShareReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val entry = DotShareController.active.value ?: return
        if (intent.action == entry.stopAction) return DotShareController.stop()
        val session = entry.session
        entry.noticeTurn.revocable(intent.action, session.control.value)?.let(session.main::revoke)
    }
}
