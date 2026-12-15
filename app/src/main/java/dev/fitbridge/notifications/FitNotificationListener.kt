package dev.fitbridge.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Receives phone notifications and hands the forwardable ones to
 * [Forwarder], which sends them to the band while it is connected.
 *
 * It also answers band replies: the band sends only a notification sequence,
 * so the notification key is looked up in [Forwarder] and the reply text is
 * delivered through that notification's RemoteInput action.
 */
class FitNotificationListener : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        Forwarder.registerReplyHandler(
            Forwarder.ReplyHandler { sequence, text -> onBandReply(sequence, text) },
        )
    }

    override fun onDestroy() {
        Forwarder.registerReplyHandler(null)
        super.onDestroy()
    }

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
        Forwarder.forget(sbn.key)
        Forwarder.get()?.removed(sbn.key)
    }

    /** Called with the band's reply for [sequence]; returns false if lost. */
    fun onBandReply(sequence: Int, text: String): Boolean {
        val key = Forwarder.keyFor(sequence)
        if (key == null) {
            Log.w(TAG, "no notification for sequence $sequence")
            return false
        }
        val sbn = activeNotifications?.firstOrNull { it.key == key }
        if (sbn == null) {
            Log.w(TAG, "notification $key is gone")
            return false
        }
        val action = sbn.notification?.actions
            ?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
        if (action == null) {
            // The notification may still be shown, just not replyable.
            Log.i(TAG, "notification $key has no RemoteInput, reply dropped")
            return false
        }
        val inputs = action.remoteInputs.orEmpty()
        val results = Bundle()
        for (input in inputs) {
            results.putCharSequence(input.resultKey, text)
        }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, results)
        return try {
            action.actionIntent.send(this, 0, intent)
            true
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "reply action for $key is gone", e)
            false
        }
    }

    private fun pickBody(extras: Bundle): String {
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

    private companion object {
        const val TAG = "FitNotifications"
    }
}
