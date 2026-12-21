package dev.fitbridge.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectPolicyTest {

    @Test
    fun doublesUntilTheCap() {
        val policy = ReconnectPolicy()
        val delays = (1..8).map { policy.nextDelayMs() }
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L),
            delays,
        )
    }

    @Test
    fun resetAfterAHandshakeStartsOver() {
        val policy = ReconnectPolicy()
        repeat(4) { policy.nextDelayMs() }
        policy.reset()
        assertEquals(1_000L, policy.nextDelayMs())
        assertEquals(2_000L, policy.nextDelayMs())
    }

    @Test
    fun longOutageDoesNotOverflow() {
        val policy = ReconnectPolicy()
        repeat(200) { policy.nextDelayMs() }
        assertEquals(60_000L, policy.nextDelayMs())
    }

    @Test
    fun customBaseAndCap() {
        val policy = ReconnectPolicy(baseMs = 500L, capMs = 3_000L)
        assertEquals(
            listOf(500L, 1_000L, 2_000L, 3_000L, 3_000L),
            (1..5).map { policy.nextDelayMs() },
        )
    }
}
