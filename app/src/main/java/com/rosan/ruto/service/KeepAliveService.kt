package com.rosan.ruto.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import com.rosan.ruto.R
import com.rosan.ruto.ruto.repo.RutoObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class KeepAliveService : Service(), KoinComponent {
    private val ruto by inject<RutoObserver>()

    companion object {
        internal const val CHANNEL_ID = "KeepAliveServiceChannel"
        private const val NOTIFICATION_ID = 1

        var instance: KeepAliveService? = null
            private set

        fun isRunning(): Boolean = instance != null

        fun start(context: Context) {
            context.startForegroundService(Intent(context, KeepAliveService::class.java))
        }

        private fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.ruto_keep_alive_channel),
                    NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        internal fun statusAllowed(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        // Main-thread only. If service startup races the share, onStartCommand must use the
        // current card too. A share never starts or stops the upstream service.
        private var sharing: Notification? = null

        @MainThread
        internal fun updateSharing(context: Context, card: Notification?): Boolean {
            sharing = card
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            val current = card ?: instance?.idleNotification()
            if (current == null) {
                manager.cancel(NOTIFICATION_ID)
                return false
            }
            if (instance == null) createChannel(context)
            if (!statusAllowed(context)) return false
            manager.notify(NOTIFICATION_ID, current)
            return true
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel(this)
        // Upgrades can leave the old, separate sharing notification in the shade.
        getSystemService(NotificationManager::class.java)?.cancel(8057)
        ruto.onInitialize(CoroutineScope(Dispatchers.IO))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, sharing ?: idleNotification())
        return START_STICKY
    }

    override fun onDestroy() {
        if (sharing != null) stopForeground(STOP_FOREGROUND_DETACH)
        ruto.onDestroy()
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun idleNotification(): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.ruto_keep_alive_title))
            .setContentText(getString(R.string.ruto_keep_alive_body))
            .setContentIntent(open)
            .setSmallIcon(R.drawable.ic_dot_face)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
