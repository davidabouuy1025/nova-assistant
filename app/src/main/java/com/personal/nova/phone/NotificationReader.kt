package com.personal.nova.phone

import android.app.Notification
import android.service.notification.NotificationListenerService

/** Reads notifications out only when asked. Nothing is stored. */
class NotificationReader : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }

    fun summary(): String {
        val items = activeNotifications.orEmpty().filter {
            it.isClearable && it.packageName != packageName && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }.sortedByDescending { it.postTime }.mapNotNull { sbn ->
            val extras = sbn.notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().take(200)
            val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault("An app")
            if (title.isBlank() && body.isBlank()) null else "$app: " + listOf(title, body).filter { it.isNotBlank() }.joinToString(", ")
        }.distinct()
        if (items.isEmpty()) return "You have no new notifications."
        val count = if (items.size == 1) "You have one notification." else "You have ${items.size} notifications."
        val more = if (items.size > 5) " And ${items.size - 5} more." else ""
        return "$count ${items.take(5).joinToString(". ")}.$more"
    }

    companion object {
        @Volatile var instance: NotificationReader? = null
            private set
    }
}
