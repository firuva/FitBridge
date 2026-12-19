package dev.fitbridge.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Receives phone notifications and hands the forwardable ones to
 * [Forwarder], which sends them to the band while it is connected.
 *
 * It also bridges the band's commands back to the phone: a reply is
 * delivered through the notification's RemoteInput action, a dismissal
 * cancels the notification, a tap opens it.
 */
class FitNotificationListener : NotificationListenerService() {

    /**
     * Text last forwarded per notification key. Android reposts a
     * notification on every update (a new message in the same chat keeps the
     * key), and an identical repost would otherwise become a duplicate band
     * entry. A repost with a changed text is forwarded as an update, which
     * the session turns into delete-plus-new on the band.
     */
    private val recent = HashMap<String, String>()

    /** Notifications seen while listening, for commands after they left the shade. */
    private val known = HashMap<String, StatusBarNotification>()

    override fun onCreate() {
        super.onCreate()
        Forwarder.registerReplyHandler(
            Forwarder.ReplyHandler { sequence, text -> onBandReply(sequence, text) },
        )
        Forwarder.registerPhoneHandler(object : Forwarder.PhoneHandler {
            override fun dismiss(key: String) {
                runCatching { cancelNotification(key) }
                    .onFailure { Log.w(TAG, "cannot dismiss $key", it) }
            }

            override fun dismissAll() {
                runCatching { cancelAllNotifications() }
                    .onFailure { Log.w(TAG, "cannot clear notifications", it) }
                    .also { known.clear() }
            }

            override fun open(key: String) {
                val sbn = find(key) ?: return
                runCatching { sbn.notification?.contentIntent?.send() }
                    .onFailure { Log.w(TAG, "cannot open $key", it) }
            }
        })
        Forwarder.registerSnapshotProvider(
            Forwarder.SnapshotProvider { snapshot() },
        )
    }

    override fun onDestroy() {
        Forwarder.registerReplyHandler(null)
        Forwarder.registerPhoneHandler(null)
        Forwarder.registerSnapshotProvider(null)
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        // The listener may have been rebound while the band stayed connected:
        // refill its view of the phone so a resync still has the notifications.
        activeNotifications?.forEach { known[it.key] = it }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!shouldForward(sbn)) return
        known[sbn.key] = sbn
        if (!Background.forwarding(this)) return

        val pending = toPending(sbn, popup = true) ?: return
        val text = pending.title + "\n" + pending.body
        if (recent[sbn.key] == text) return
        recent[sbn.key] = text
        if (recent.size > RECENT_MAX) recent.clear()

        Forwarder.get()?.forward(pending)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        known.remove(sbn.key)
        recent.remove(sbn.key)
        if (!Background.forwarding(this)) return
        // The session needs the sequence still mapped to send the band the
        // delete, so it is told before the mapping is dropped.
        Forwarder.get()?.removed(sbn.key)
        Forwarder.forget(sbn.key)
    }

    /** Called with the band's reply for [sequence]; returns false if lost. */
    fun onBandReply(sequence: Int, text: String): Boolean {
        val key = Forwarder.keyFor(sequence)
        if (key == null) {
            Log.w(TAG, "no notification for sequence $sequence")
            return false
        }
        val sbn = find(key)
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

    private fun find(key: String): StatusBarNotification? =
        known[key] ?: runCatching { activeNotifications?.firstOrNull { it.key == key } }.getOrNull()

    /** The notifications currently shown that would be forwarded, silently. */
    private fun snapshot(): List<Forwarder.Pending> {
        if (!Background.forwarding(this)) return emptyList()
        return runCatching { activeNotifications?.toList().orEmpty() }
            .getOrElse { known.values.toList() }
            .filter { shouldForward(it) }
            .mapNotNull { toPending(it, popup = false) }
    }

    private fun toPending(sbn: StatusBarNotification, popup: Boolean): Forwarder.Pending? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null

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
        if (heading.isBlank() && body.isBlank()) return null

        val canReply = notification.actions?.any { !it.remoteInputs.isNullOrEmpty() } == true

        return Forwarder.Pending(
            key = sbn.key,
            title = heading,
            body = body,
            appName = appName,
            packageName = sbn.packageName,
            canReply = canReply,
            popup = popup,
        )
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

        /** The dedupe map is dropped wholesale when it grows past this. */
        const val RECENT_MAX = 300
    }
}
