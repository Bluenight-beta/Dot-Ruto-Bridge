package com.rosan.ruto.dot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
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

/** A user-requested conversation. Never replace the ongoing, non-conversation status card. */
internal object DotPreviewNotice {
    private const val BUBBLE = 8059
    // Preserve the existing Android conversation and per-conversation bubble preferences.
    private const val CHANNEL = "dot_listening"
    private const val SHORTCUT = "dot-secondary-preview"
    private val shortcutIo = Dispatchers.IO.limitedParallelism(1)
    private val cleanup = CoroutineScope(SupervisorJob() + shortcutIo)

    private fun eligible(link: DotShareController.Preview) =
        link.announced && link.current() && DotShareController.preview.value === link &&
            link.session.control.value.main == null

    // The explicit launcher / sharing-page shortcut also offers a conversation to select
    // in SystemUI. The status card's View action instead falls back to the actual preview.
    @RequiresApi(30)
    suspend fun requestBubble(context: Context, link: DotShareController.Preview?) {
        val app = context.applicationContext
        val hint = when {
            link == null || !eligible(link) -> R.string.dot_bubble_wait
            show(app, link, offerConversation = true) -> R.string.dot_bubble_hint
            else -> R.string.dot_bubble_unavailable
        }
        Toast.makeText(app, hint, Toast.LENGTH_LONG).show()
    }

    @RequiresApi(30)
    suspend fun show(context: Context, link: DotShareController.Preview, offerConversation: Boolean = false): Boolean {
        if (!eligible(link)) return false
        val turn = link.session.control.value
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val notice = withContext(shortcutIo) {
            runCatching {
                if (!manager.areNotificationsEnabled()) return@runCatching null
                manager.createNotificationChannel(NotificationChannel(
                    CHANNEL, context.getString(R.string.dot_notice_bubble_channel), NotificationManager.IMPORTANCE_LOW
                ))
                val channel = manager.getNotificationChannel(CHANNEL, SHORTCUT)
                    ?: manager.getNotificationChannel(CHANNEL) ?: return@runCatching null
                if (channel.importance == NotificationManager.IMPORTANCE_NONE) return@runCatching null
                val enabled = bubblesAllowed(manager, channel)
                if (!enabled && !offerConversation) return@runCatching null
                conversation(context, link.id, enabled)
            }.getOrNull()
        } ?: return false
        // ShortcutManager can return after a replacement, takeover, main request or stop.
        if (!eligible(link) || link.session.control.value !== turn) return false
        return runCatching { manager.notify(BUBBLE, notice) }.isSuccess
    }

    @Suppress("DEPRECATION")
    @RequiresApi(30)
    private fun bubblesAllowed(manager: NotificationManager, channel: NotificationChannel): Boolean {
        if (Build.VERSION.SDK_INT < 31) return manager.areBubblesAllowed() || channel.canBubble()
        if (!manager.areBubblesEnabled()) return false
        return when (manager.bubblePreference) {
            NotificationManager.BUBBLE_PREFERENCE_ALL -> true
            NotificationManager.BUBBLE_PREFERENCE_SELECTED -> channel.canBubble()
            else -> false
        }
    }

    @RequiresApi(30)
    private fun conversation(context: Context, previewId: String, expand: Boolean): Notification? {
        val service = context.getSystemService(ShortcutManager::class.java) ?: return null
        val owner = Person.Builder().setKey("dot-local-owner")
            .setName(context.getString(R.string.dot_notice_owner)).build()
        val icon = IconCompat.createWithResource(context, R.drawable.ic_dot_launcher_shortcut)
        val agent = Person.Builder().setKey("dot-assistant").setName("Dot").setBot(true).setIcon(icon).build()
        val title = context.getString(R.string.ruto_dot_preview)
        val intent = DotPreviewBubbleActivity.intent(context, previewId)
        if (service.dynamicShortcuts.none { it.id == SHORTCUT && it.intent?.identifier == previewId }) {
            val shortcut = ShortcutInfo.Builder(context, SHORTCUT)
                .setShortLabel(title)
                .setIcon(Icon.createWithResource(context, R.drawable.ic_dot_launcher_shortcut))
                .setIntent(intent)
                .setCategories(setOf("android.shortcut.conversation"))
                .setPersons(arrayOf(owner.toAndroidPerson(), agent.toAndroidPerson()))
                .setLocusId(LocusId(SHORTCUT))
                .setLongLived(true)
                .build()
            if (!service.addDynamicShortcuts(listOf(shortcut))) return null
        }
        // Only SystemUI's embedded activity needs a mutable intent. It cannot take control.
        val bubble = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_MUTABLE)
        val full = PendingIntent.getActivity(context, 0,
            MainActivity.previewIntent(context, previewId), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_dot_face)
            .setContentTitle(title)
            .setContentIntent(full)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setShortcutId(SHORTCUT)
            .setLocusId(LocusIdCompat(SHORTCUT))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .addPerson(agent)
            .setStyle(NotificationCompat.MessagingStyle(owner).addMessage(title, System.currentTimeMillis(), agent))
            .setBubbleMetadata(NotificationCompat.BubbleMetadata.Builder(bubble, icon)
                .setDesiredHeight(640).setAutoExpandBubble(expand).setSuppressNotification(expand).build())
            .build()
    }

    fun clear(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        context.getSystemService(NotificationManager::class.java)?.cancel(BUBBLE)
        // Ordered with creation, including when an old foreground request is still in IPC.
        cleanup.launch {
            runCatching {
                val service = context.getSystemService(ShortcutManager::class.java) ?: return@launch
                val ids = listOf(SHORTCUT)
                service.removeDynamicShortcuts(ids)
                service.removeLongLivedShortcuts(ids)
            }
        }
    }
}
