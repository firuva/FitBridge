package dev.fitbridge.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkWatchdogTest {

    @Test
    fun asksForProbeAfterSilence() {
        val watchdog = LinkWatchdog(stallMs = 30_000, probeTimeoutMs = 6_000)
        watchdog.onConnected(now = 0)
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(10_000))
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(29_000))
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(30_000))
    }

    @Test
    fun trafficResetsTheSilenceWindow() {
        val watchdog = LinkWatchdog(stallMs = 30_000, probeTimeoutMs = 6_000)
        watchdog.onConnected(now = 0)
        watchdog.onTraffic(20_000)
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(40_000))
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(50_000))
    }

    @Test
    fun unansweredProbeMeansReconnect() {
        val watchdog = LinkWatchdog(stallMs = 30_000, probeTimeoutMs = 6_000)
        watchdog.onConnected(now = 0)
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(30_000))
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(35_000))
        assertEquals(LinkWatchdog.Action.RECONNECT, watchdog.tick(36_000))
        // Once dropped, no further actions are produced.
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(120_000))
    }

    @Test
    fun answeredProbeKeepsTheLinkAndExtendsTheIdleWindow() {
        val watchdog = LinkWatchdog(stallMs = 30_000, probeTimeoutMs = 6_000, idleProbeMs = 300_000)
        watchdog.onConnected(now = 0)
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(30_000))
        watchdog.onTraffic(31_000)
        // Verified idle: no probe for the longer window...
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(200_000))
        // ...but the next probe still comes once that window expires.
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(331_000))
    }

    @Test
    fun appTrafficReturnsToTheShortWindow() {
        val watchdog = LinkWatchdog(stallMs = 30_000, probeTimeoutMs = 6_000, idleProbeMs = 300_000)
        watchdog.onConnected(now = 0)
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(30_000))
        watchdog.onTraffic(31_000)
        // The app sends something: silence is suspicious again.
        watchdog.onAppTraffic()
        assertEquals(LinkWatchdog.Action.PROBE, watchdog.tick(61_000))
    }

    @Test
    fun stoppedWatchdogStaysSilent() {
        val watchdog = LinkWatchdog(stallMs = 30_000, probeTimeoutMs = 6_000)
        watchdog.onConnected(now = 0)
        watchdog.onDisconnected()
        assertEquals(LinkWatchdog.Action.NONE, watchdog.tick(100_000))
    }
}
