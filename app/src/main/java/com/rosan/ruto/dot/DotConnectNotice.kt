package com.rosan.ruto.dot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.rosan.ruto.R
import com.rosan.ruto.ui.activity.DotPreviewActivity

internal object DotConnectNotice {
    private const val CHANNEL = "dot_connections"
    private const val NOTIFICATION = 8056
    private const val MAIN_READ = 8058
    private const val LISTENING = 8057
    private const val LISTEN_CHANNEL = "dot_listening"

    fun connected(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, context.getString(R.string.dot_notice_secondary_channel), NotificationManager.IMPORTANCE_HIGH
        ))
        val preview = PendingIntent.getActivity(
            context, 0, Intent(context, DotPreviewActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // If permission is revoked while this request is in flight, leave sharing unaffected.
        runCatching {
            manager.notify(NOTIFICATION, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_dot_face)
                .setContentTitle(context.getString(R.string.dot_notice_secondary_title))
                .setContentText(context.getString(R.string.dot_notice_secondary_body))
                .setContentIntent(preview)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setTimeoutAfter(10 * 60 * 1_000L)
                .setAutoCancel(true)
                .build())
        }
    }

    fun mainConnected(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, context.getString(R.string.dot_notice_main_channel), NotificationManager.IMPORTANCE_HIGH
        ))
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopDotShareReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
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

    fun listening(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(
            LISTEN_CHANNEL, context.getString(R.string.dot_notice_sharing_channel), NotificationManager.IMPORTANCE_LOW
        ))
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopDotShareReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching {
            manager.notify(LISTENING, NotificationCompat.Builder(context, LISTEN_CHANNEL)
                .setSmallIcon(R.drawable.ic_dot_face)
                .setContentTitle(context.getString(R.string.dot_notice_sharing_title))
                .setContentText(context.getString(R.string.dot_notice_sharing_body))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .addAction(0, context.getString(R.string.dot_notice_stop), stop)
                .build())
        }
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.let {
            it.cancel(NOTIFICATION)
            it.cancel(MAIN_READ)
            it.cancel(LISTENING)
        }
    }
}

internal object DotShareRegistry {
    @Volatile var active: DotShareSession? = null
}

class StopDotShareReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { DotShareController.stop() }
}
