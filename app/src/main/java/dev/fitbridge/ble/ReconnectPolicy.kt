package dev.fitbridge.ble

/**
 * Exponential backoff for reconnect attempts: 1, 2, 4, 8, 16, 32, 60, 60… s.
 *
 * A completed handshake proves the band is reachable, so [reset] puts the next
 * drop back at the shortest delay. Pure Kotlin, so the schedule is unit tested
 * without Bluetooth.
 */
class ReconnectPolicy(
    private val baseMs: Long = 1_000L,
    private val capMs: Long = 60_000L,
) {

    private var attempt = 0

    /** The delay before the next attempt; counts the attempt as made. */
    fun nextDelayMs(): Long {
        // Cap the shift itself: a long outage must not overflow the shift.
        val delay = (baseMs shl minOf(attempt, 16)).coerceAtMost(capMs)
        if (attempt < Int.MAX_VALUE) attempt++
        return delay
    }

    /** Starts over after a successful handshake. */
    fun reset() {
        attempt = 0
    }
}
