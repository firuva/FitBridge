package dev.fitbridge.notifications

/**
 * Bridge between the notification listener (an Android service, created by
 * the system) and the connected band session (owned by the UI). The active
 * session registers itself; the listener sends through it.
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
    }

    @Volatile
    private var sink: Sink? = null

    fun get(): Sink? = sink
    fun register(sink: Sink?) {
        this.sink = sink
    }
}
