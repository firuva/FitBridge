package dev.fitbridge.notifications

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Receives phone notifications and hands the forwardable ones to
 * [Forwarder], which sends them to the band while it is connected.
 */
class FitNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!shouldForward(sbn)) return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val appName = runCatching {
            val info = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(sbn.packageName)

        val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?.toString()?.trim().orEmpty()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = pickBody(extras)

        val heading = when {
            conversation.isNotEmpty() && title.isNotEmpty() -> "$conversation · $title"
            title.isNotEmpty() -> title
            conversation.isNotEmpty() -> conversation
            else -> appName
        }
        if (heading.isBlank() && body.isBlank()) return

        val canReply = notification.actions?.any { !it.remoteInputs.isNullOrEmpty() } == true

        Forwarder.get()?.forward(
            Forwarder.Pending(
                key = sbn.key,
                title = heading,
                body = body,
                appName = appName,
                packageName = sbn.packageName,
                canReply = canReply,
            ),
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        Forwarder.get()?.removed(sbn.key)
    }

    private fun pickBody(extras: android.os.Bundle): String {
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.let {
            if (it.isNotBlank()) return it
        }
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        if (lines != null) {
            val last = lines.filter { it.isNotBlank() }.takeLast(3).joinToString("\n")
            if (last.isNotBlank()) return last
        }
        return extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    }

    private fun shouldForward(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == packageName) return false
        if (sbn.isOngoing) return false
        val n = sbn.notification ?: return false
        if (n.visibility == Notification.VISIBILITY_SECRET) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        // Skip media players: the band has its own media agent.
        if (n.category == Notification.CATEGORY_TRANSPORT) return false
        val extras = n.extras ?: return true
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false
        val template = extras.getString("android.template").orEmpty()
        if (template.contains("MediaStyle", ignoreCase = true)) return false
        return true
    }
}
