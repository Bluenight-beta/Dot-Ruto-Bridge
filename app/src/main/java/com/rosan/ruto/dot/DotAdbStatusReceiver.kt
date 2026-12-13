package com.rosan.ruto.dot

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.rosan.ruto.R
import com.rosan.ruto.ui.activity.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Informational status for a cooperating, already authorized ADB client. Grants no access. */
internal object DotAdbPresence {
    private const val CHANNEL = "dot_adb_presence"
    private const val ID = 8061
    private const val TTL = 25_000L
    private val handler = Handler(Looper.getMainLooper())
    enum class Channel(val label: Int) { ADB(R.string.dot_bridge_121), USB(R.string.dot_bridge_119), WIFI(R.string.dot_bridge_120) }
    private val state = MutableStateFlow<Channel?>(null)
    val active = state.asStateFlow()
    private var clear: Runnable? = null

    fun update(context: Context, channel: Channel?) {
        clear?.let(handler::removeCallbacks)
        clear = null
        val manager = context.getSystemService(NotificationManager::class.java)
        state.value = channel
        if (channel == null) {
            manager?.cancel(ID)
            return
        }
        if (manager != null && manager.areNotificationsEnabled()) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.dot_notice_debug_channel), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 8061, MainActivity.dotIntent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            runCatching {
                manager.notify(ID, NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_dot_face)
                    .setContentTitle(context.getString(R.string.dot_notice_debug_title, context.getString(channel.label)))
                    .setContentText(context.getString(R.string.dot_notice_debug_body))
                    .setContentIntent(open)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setOnlyAlertOnce(true)
                    .setTimeoutAfter(TTL)
                    .build())
            }
        }
        val app = context.applicationContext
        clear = Runnable { update(app, null) }.also { handler.postDelayed(it, TTL) }
    }
}

class DotAdbStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "com.rosan.ruto.dotbridge.ADB_ACTIVE" -> DotAdbPresence.update(context, when (intent.getStringExtra("transport")) {
                "wifi" -> DotAdbPresence.Channel.WIFI
                "usb" -> DotAdbPresence.Channel.USB
                else -> DotAdbPresence.Channel.ADB
            })
            "com.rosan.ruto.dotbridge.ADB_INACTIVE" -> DotAdbPresence.update(context, null)
            else -> return
        }
        if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
    }
}
