package com.rosan.ruto.dot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.LocusId
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import androidx.core.graphics.drawable.IconCompat
import com.rosan.ruto.R
import com.rosan.ruto.ui.activity.DotPreviewBubbleActivity
import com.rosan.ruto.ui.activity.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object DotConnectNotice {
    private const val CHANNEL = "dot_connections"
    private const val MAIN_READ = 8058
    private const val LISTENING = 8057
    private const val LISTEN_CHANNEL = "dot_listening"
    private const val PREVIEW_SHORTCUT = "dot-secondary-preview"
    // Keep publish/remove ordered without blocking the UI on ShortcutManager IPC.
    private val shortcuts = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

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

    fun listening(context: Context, link: DotShareController.Preview? = null) {
        if (link == null) removeShortcut(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(
            LISTEN_CHANNEL, context.getString(R.string.dot_notice_sharing_channel), NotificationManager.IMPORTANCE_LOW
        ))
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopDotShareReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val preview = link?.let {
            PendingIntent.getActivity(context, 0, MainActivity.previewIntent(context, it.id), PendingIntent.FLAG_IMMUTABLE)
        }
        fun notice() = NotificationCompat.Builder(context, LISTEN_CHANNEL)
            .setSmallIcon(R.drawable.ic_dot_face)
            .setContentTitle(context.getString(if (preview == null) R.string.dot_notice_sharing_title
                else R.string.dot_notice_secondary_title))
            .setContentText(context.getString(if (preview == null) R.string.dot_notice_sharing_body
                else R.string.dot_notice_secondary_body))
            .setContentIntent(preview)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(0, context.getString(R.string.dot_notice_stop), stop)

        // Always update the same sharing notice. A bubble is optional presentation metadata.
        if (link == null || Build.VERSION.SDK_INT < 30) {
            runCatching { manager.notify(LISTENING, notice().build()) }
            return
        }
        shortcuts.launch {
            val conversation = runCatching { conversationNotice(context, notice(), link.id) }.getOrNull()
            withContext(Dispatchers.Main.immediate) {
                // The owner may have stopped or replaced this share during shortcut publication.
                if (DotShareController.preview.value !== link || !link.current()) return@withContext
                if (conversation != null) {
                    if (runCatching { manager.notify(LISTENING, conversation) }.isSuccess) return@withContext
                    removeShortcut(context)
                }
                runCatching { manager.notify(LISTENING, notice().build()) }
            }
        }
    }

    @RequiresApi(30)
    private fun conversationNotice(
        context: Context, builder: NotificationCompat.Builder, previewId: String
    ): Notification? {
        // Android decides whether to bubble. Even with the app preference set to NONE,
        // SystemUI needs the shortcut and metadata to offer the conversation's bubble button.
        val service = context.getSystemService(ShortcutManager::class.java) ?: return null
        val owner = Person.Builder().setKey("dot-local-owner")
            .setName(context.getString(R.string.dot_notice_owner)).build()
        val agent = Person.Builder().setKey("dot-assistant").setName("Dot").setBot(true)
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_dot_launcher_shortcut)).build()
        val shortcut = ShortcutInfo.Builder(context, PREVIEW_SHORTCUT)
            .setShortLabel(context.getString(R.string.ruto_dot_preview))
            .setIcon(Icon.createWithResource(context, R.drawable.ic_dot_launcher_shortcut))
            .setIntent(DotPreviewBubbleActivity.intent(context, previewId))
            .setPersons(arrayOf(owner.toAndroidPerson(), agent.toAndroidPerson()))
            .setLocusId(LocusId(PREVIEW_SHORTCUT))
            .setLongLived(true)
            .build()
        val message = context.getString(R.string.dot_notice_secondary_title) + "\n" +
            context.getString(R.string.dot_notice_secondary_body)
        val notification = builder.setShortcutId(PREVIEW_SHORTCUT)
            .setLocusId(LocusIdCompat(PREVIEW_SHORTCUT))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setStyle(NotificationCompat.MessagingStyle(owner).addMessage(message, System.currentTimeMillis(), agent))
            .setBubbleMetadata(NotificationCompat.BubbleMetadata.Builder(PREVIEW_SHORTCUT)
                .setDesiredHeight(420).setAutoExpandBubble(false).setSuppressNotification(false).build())
            .build()
        return if (service.addDynamicShortcuts(listOf(shortcut))) notification else null
    }

    private fun removeShortcut(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        shortcuts.launch {
            runCatching {
                val service = context.getSystemService(ShortcutManager::class.java) ?: return@launch
                val ids = listOf(PREVIEW_SHORTCUT)
                service.removeDynamicShortcuts(ids)
                service.removeLongLivedShortcuts(ids)
            }
        }
    }

    fun clear(context: Context) {
        removeShortcut(context)
        context.getSystemService(NotificationManager::class.java)?.let {
            it.cancel(MAIN_READ)
            it.cancel(LISTENING)
        }
    }
}

class StopDotShareReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { DotShareController.stop() }
}
