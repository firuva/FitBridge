package dev.fitbridge.ble

/**
 * Decides whether a BLE link is still alive based on traffic, not on the GATT
 * state: the stack keeps reporting "connected" long after the band is out of
 * range. Pure Kotlin with an injected clock, so the timing rules are unit
 * tested without Bluetooth.
 */
class LinkWatchdog(
    /** Silence after which a cheap probe is requested. */
    private val stallMs: Long = 30_000L,
    /** Time the band gets to answer a probe before the link is dropped. */
    private val probeTimeoutMs: Long = 6_000L,
    /**
     * Silence after which the next probe is requested once a probe has been
     * answered: a verified link may idle longer without traffic.
     */
    private val idleProbeMs: Long = 5 * 60_000L,
) {

    enum class Action {
        /** Nothing to do yet. */
        NONE,
        /** Send a cheap request; its reply resets the watchdog. */
        PROBE,
        /** The band ignored the probe: the link must be re-established. */
        RECONNECT,
    }

    private var lastTrafficAt = 0L
    private var probeSentAt = 0L
    private var verifiedIdle = false
    private var running = false

    /** Starts a fresh detection window, e.g. after the handshake. */
    fun onConnected(now: Long) {
        running = true
        lastTrafficAt = now
        probeSentAt = 0L
        verifiedIdle = false
    }

    fun onDisconnected() {
        running = false
        probeSentAt = 0L
        verifiedIdle = false
    }

    /** Any frame from the band proves the link is alive. */
    fun onTraffic(now: Long) {
        if (!running) return
        if (probeSentAt != 0L) {
            probeSentAt = 0L
            verifiedIdle = true
        }
        lastTrafficAt = now
    }

    /**
     * The app sent a message: the link is in active use, so silence is
     * suspicious again and the short detection window applies.
     */
    fun onAppTraffic() {
        verifiedIdle = false
    }

    /** Advances the state machine; call it on every watchdog tick. */
    fun tick(now: Long): Action {
        if (!running) return Action.NONE
        if (probeSentAt != 0L) {
            return if (now - probeSentAt >= probeTimeoutMs) {
                running = false
                probeSentAt = 0L
                Action.RECONNECT
            } else {
                Action.NONE
            }
        }
        val stall = if (verifiedIdle) idleProbeMs else stallMs
        if (now - lastTrafficAt >= stall) {
            probeSentAt = now
            return Action.PROBE
        }
        return Action.NONE
    }

    /** Silence in milliseconds since the last frame, for logs. */
    fun silentFor(now: Long): Long = if (lastTrafficAt == 0L) 0L else now - lastTrafficAt
}
