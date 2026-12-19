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
        /** True to pop the notification up on the band, false to mirror it silently. */
        val popup: Boolean = true,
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

    /**
     * Acts on the phone's notifications when the band sends a command back:
     * the user dismissed one on the band, cleared them all, or tapped one to
     * open it on the phone. Implemented by the notification listener, the
     * only component that may cancel or expand other apps' notifications.
     */
    interface PhoneHandler {
        fun dismiss(key: String)
        fun dismissAll()
        fun open(key: String)
    }

    /** Reads the notifications currently shown on the phone, for a resync. */
    fun interface SnapshotProvider {
        fun current(): List<Pending>
    }

    @Volatile
    private var sink: Sink? = null

    @Volatile
    private var replyHandler: ReplyHandler? = null

    @Volatile
    private var phoneHandler: PhoneHandler? = null

    @Volatile
    private var snapshotProvider: SnapshotProvider? = null

    /**
     * The band's current sequence for every forwarded notification, keyed by
     * the band sequence. An updated notification keeps its key but gets a new
     * sequence, so the old entry is replaced (the band is told to delete it).
     */
    private val keysBySequence = LinkedHashMap<Int, String>()

    /** The reverse view: the newest sequence of each notification key. */
    private val sequenceByKey = HashMap<String, Int>()

    fun get(): Sink? = sink

    fun register(sink: Sink?) {
        this.sink = sink
        if (sink == null) clearMappings()
    }

    /** The listener registers itself to receive band replies. */
    fun registerReplyHandler(handler: ReplyHandler?) {
        replyHandler = handler
    }

    /** The listener registers itself to act on the phone's notifications. */
    fun registerPhoneHandler(handler: PhoneHandler?) {
        phoneHandler = handler
    }

    /** The listener registers itself so a session can resync after reconnect. */
    fun registerSnapshotProvider(provider: SnapshotProvider?) {
        snapshotProvider = provider
    }

    /**
     * Remembers which notification a band sequence belongs to. A key keeps
     * only its newest sequence: the previous one is dropped here and the band
     * is told to delete it by the session.
     */
    fun register(key: String, sequence: Int) {
        synchronized(keysBySequence) {
            sequenceByKey.put(key, sequence)?.let { keysBySequence.remove(it) }
            keysBySequence[sequence] = key
        }
    }

    /** The newest band sequence of a notification, if it was forwarded. */
    fun sequenceFor(key: String): Int? =
        synchronized(keysBySequence) { sequenceByKey[key] }

    /** The notification key for a band sequence, if it was forwarded. */
    fun keyFor(sequence: Int): String? =
        synchronized(keysBySequence) { keysBySequence[sequence] }

    /** Keys of all forwarded notifications, e.g. to dismiss them on the band's command. */
    fun keys(): List<String> =
        synchronized(keysBySequence) { sequenceByKey.keys.toList() }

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
            sequenceByKey.remove(key)
            keysBySequence.values.removeAll { it == key }
        }
    }

    /** Drops every sequence mapping, e.g. after clearing the band's list. */
    fun clearMappings() {
        synchronized(keysBySequence) {
            keysBySequence.clear()
            sequenceByKey.clear()
        }
    }

    /** The notifications shown on the phone right now; empty when unavailable. */
    fun snapshot(): List<Pending> = snapshotProvider?.current().orEmpty()

    // ---- Band commands acted on the phone ----

    fun dismissOnPhone(key: String) {
        phoneHandler?.dismiss(key)
    }

    fun dismissAllOnPhone() {
        phoneHandler?.dismissAll()
    }

    fun openOnPhone(key: String) {
        phoneHandler?.open(key)
    }

    /** Hands a band reply to the listener. Returns true when delivered. */
    internal fun deliverReply(sequence: Int, text: String): Boolean =
        replyHandler?.onBandReply(sequence, text) ?: false
}
