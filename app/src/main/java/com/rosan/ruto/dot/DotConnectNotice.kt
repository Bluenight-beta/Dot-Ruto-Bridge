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
import android.widget.Toast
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

internal val DotHelpReason.messageRes: Int
    get() = when (this) {
        DotHelpReason.DECISION -> R.string.dot_help_decision
        DotHelpReason.VERIFICATION -> R.string.dot_help_verification
        DotHelpReason.BLOCKED -> R.string.dot_help_blocked
        DotHelpReason.UNCERTAIN_RESULT -> R.string.dot_help_uncertain
    }

internal object DotConnectNotice {
    private const val CHANNEL = "dot_connections"
    private const val MAIN_READ = 8058
    private const val LISTENING = 8057
    private const val LISTEN_CHANNEL = "dot_listening"
    private const val PREVIEW_SHORTCUT = "dot-secondary-preview"
    // Keep publish/remove ordered without blocking the UI on ShortcutManager IPC.
    private val shortcutIo = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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
        val request = link?.session?.control?.value?.request
        scope.launch {
            val submitted = runCatching { publish(context.applicationContext, link, manual = false) }.getOrDefault(false)
            request?.submitted?.complete(submitted)
        }
    }

    // Called only by a user gesture. Never start a share or select a display here.
    @RequiresApi(30)
    suspend fun requestBubble(context: Context, link: DotShareController.Preview?) {
        val app = context.applicationContext
        val hint = when {
            link == null || !link.announced || !link.current() || DotShareController.preview.value !== link ->
                R.string.dot_bubble_wait
            publish(app, link, manual = true) -> R.string.dot_bubble_hint
            else -> R.string.dot_bubble_unavailable
        }
        Toast.makeText(app, hint, Toast.LENGTH_LONG).show()
    }

    private suspend fun publish(context: Context, link: DotShareController.Preview?, manual: Boolean): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(NotificationChannel(
            LISTEN_CHANNEL, context.getString(R.string.dot_notice_sharing_channel), NotificationManager.IMPORTANCE_LOW
        ))
        if (manager.getNotificationChannel(LISTEN_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE)
            return false
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopDotShareReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val preview = link?.let {
            PendingIntent.getActivity(context, 0, MainActivity.previewIntent(context, it.id), PendingIntent.FLAG_IMMUTABLE)
        }
        val turn = link?.session?.control?.value
        val title = when {
            link == null -> R.string.dot_notice_sharing_title
            turn?.request != null -> R.string.dot_help_title
            turn?.owner == true -> R.string.dot_owner_active
            else -> R.string.dot_notice_secondary_title
        }
        val body = when {
            link == null -> R.string.dot_notice_sharing_body
            turn?.request != null -> turn.request.reason.messageRes
            turn?.owner == true -> R.string.dot_owner_hint
            else -> R.string.dot_notice_secondary_body
        }
        fun notice() = NotificationCompat.Builder(context, LISTEN_CHANNEL)
            .setSmallIcon(R.drawable.ic_dot_face)
            .setContentTitle(context.getString(title))
            .setContentText(context.getString(body))
            .setContentIntent(preview)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(turn?.request == null || manual)
            .setOngoing(true)
            .addAction(0, context.getString(R.string.dot_notice_stop), stop)

        // Keep the same notification ID, user-selected channel settings and ordinary tap action.
        if (link != null && Build.VERSION.SDK_INT >= 30) {
            val conversation = withContext(shortcutIo) {
                runCatching { conversationNotice(context, notice(), link.id, manual,
                    context.getString(title) + "\n" + context.getString(body)) }.getOrNull()
            }
            // The owner may have stopped or replaced this share during shortcut publication.
            if (DotShareController.preview.value !== link || !link.current() || link.session.control.value !== turn) return false
            if (conversation != null && runCatching { manager.notify(LISTENING, conversation) }.isSuccess) {
                return true
            }
            // A failed retry must not replace a working conversation with a plain notification.
            if (manual) return false
            removeShortcut(context)
        }
        return runCatching { manager.notify(LISTENING, notice().build()) }.isSuccess
    }

    @RequiresApi(30)
    private fun conversationNotice(
        context: Context, builder: NotificationCompat.Builder, previewId: String, manual: Boolean, message: String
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
            .setCategories(setOf("android.shortcut.conversation"))
            .setPersons(arrayOf(owner.toAndroidPerson(), agent.toAndroidPerson()))
            .setLocusId(LocusId(PREVIEW_SHORTCUT))
            .setLongLived(true)
            .build()
        // A direct bubble intent lets a foreground gesture request expansion. System UI
        // requires a mutable token. Bind it to a private component and a single preview.
        val bubble = if (manual) {
            val pending = PendingIntent.getActivity(context, 0,
                DotPreviewBubbleActivity.intent(context, previewId),
                PendingIntent.FLAG_MUTABLE)
            NotificationCompat.BubbleMetadata.Builder(pending,
                IconCompat.createWithResource(context, R.drawable.ic_dot_launcher_shortcut))
        } else NotificationCompat.BubbleMetadata.Builder(PREVIEW_SHORTCUT)
        val notification = builder.setShortcutId(PREVIEW_SHORTCUT)
            .setLocusId(LocusIdCompat(PREVIEW_SHORTCUT))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addPerson(agent)
            .setStyle(NotificationCompat.MessagingStyle(owner).addMessage(message, System.currentTimeMillis(), agent))
            .setBubbleMetadata(bubble.setDesiredHeight(640)
                .setAutoExpandBubble(manual).setSuppressNotification(false).build())
            .build()
        if (service.dynamicShortcuts.any {
                it.id == PREVIEW_SHORTCUT && it.intent?.identifier == previewId
            }) return notification
        return if (service.addDynamicShortcuts(listOf(shortcut))) notification else null
    }

    private fun removeShortcut(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        scope.launch(shortcutIo) {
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
