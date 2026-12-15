package dev.fitbridge.notifications

/**
 * Bridge between the notification listener (an Android service, created by
 * the system) and the connected band session (owned by the UI). The active
 * session registers itself; the listener sends through it.
 *
 * Band replies carry only a notification sequence, while the notification
 * (and its RemoteInput action) is identified by its status-bar key. The map
 * from sequence to key bridges the two: the session registers the key it got
 * from [Sink.forward] under the sequence it assigned, and a reply looks the
 * key up again.
 */
object Forwarder {

    data class Pending(
        val key: String,
        val title: String,
        val body: String,
        val appName: String,
        val packageName: String,
        val canReply: Boolean,
    )

    interface Sink {
        fun forward(pending: Pending)
        fun removed(key: String)

        /**
         * The band replied to the notification with [sequence]. The default
         * delivers the text through the registered [ReplyHandler] (the
         * notification listener); a session may override it to show the reply
         * in its UI as well.
         */
        fun reply(sequence: Int, text: String) {
            deliverReply(sequence, text)
        }
    }

    /** Delivers band replies to the phone notification they answer. */
    fun interface ReplyHandler {
        /** Returns true when [text] was handed to a RemoteInput action. */
        fun onBandReply(sequence: Int, text: String): Boolean
    }

    @Volatile
    private var sink: Sink? = null

    @Volatile
    private var replyHandler: ReplyHandler? = null

    /** Notification keys by the sequence the band knows them by. */
    private val keysBySequence = HashMap<Int, String>()

    fun get(): Sink? = sink

    fun register(sink: Sink?) {
        this.sink = sink
        if (sink == null) {
            synchronized(keysBySequence) { keysBySequence.clear() }
        }
    }

    /** The listener registers itself to receive band replies. */
    fun registerReplyHandler(handler: ReplyHandler?) {
        replyHandler = handler
    }

    /**
     * Remembers which notification a band sequence belongs to. An updated
     * notification keeps its key but gets a new sequence; both sequences map
     * to the same key (sequences are never reused) and all are dropped by
     * [forget] when the notification is dismissed.
     */
    fun register(key: String, sequence: Int) {
        synchronized(keysBySequence) { keysBySequence[sequence] = key }
    }

    /** The notification key for a band sequence, if it was forwarded. */
    fun keyFor(sequence: Int): String? =
        synchronized(keysBySequence) { keysBySequence[sequence] }

    /**
     * The newest band sequence still mapped to a notification, or null when
     * nothing was forwarded. Sequences are handed out in increasing order
     * (the counter wraps only after [Int.MAX_VALUE]), so the largest one is
     * the last.
     */
    fun lastSequence(): Int? =
        synchronized(keysBySequence) { keysBySequence.keys.maxOrNull() }

    /** The notification key that [lastSequence] answers, if any. */
    fun lastKey(): String? = lastSequence()?.let { keyFor(it) }

    /** Forgets a notification (all its sequences) once it is dismissed. */
    fun forget(key: String) {
        synchronized(keysBySequence) {
            keysBySequence.values.removeAll { it == key }
        }
    }

    /** Hands a band reply to the listener. Returns true when delivered. */
    internal fun deliverReply(sequence: Int, text: String): Boolean =
        replyHandler?.onBandReply(sequence, text) ?: false
}
