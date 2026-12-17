package com.example.jarvis

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/**
 * Keeps the last few notifications in memory (never written to disk, never sent anywhere) so you can
 * say "Jarvis, read my notifications". Enabled by you once under Notification access in Android Settings.
 */
class JarvisNotificationListener : NotificationListenerService() {

    data class Item(val app: String, val title: String, val text: String, val time: Long)

    companion object {
        private val items = ArrayList<Item>()

        fun isEnabled(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        /** Notifications from the last [hours] hours, newest first. */
        @Synchronized
        fun recent(hours: Int = 6): List<Item> {
            val cutoff = System.currentTimeMillis() - hours * 3_600_000L
            return items.filter { it.time >= cutoff }.asReversed()
        }

        @Synchronized
        private fun add(item: Item) {
            // Replace an earlier notification from the same app with the same title (chat updates).
            items.removeAll { it.app == item.app && it.title == item.title }
            items.add(item)
            while (items.size > 40) items.removeAt(0)
        }

        @Synchronized
        fun clear() = items.clear()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        if (n.packageName == packageName) return
        val notif = n.notification ?: return
        if (notif.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (notif.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val appLabel = try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(n.packageName, 0)).toString()
        } catch (e: Exception) {
            n.packageName
        }
        add(Item(appLabel, title, text, n.postTime))
    }
}
