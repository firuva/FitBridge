package dev.fitbridge.notifications

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Sequence bookkeeping of [Forwarder]. It is an object holding no Android
 * state beyond callbacks, so it runs on the JVM as long as the handlers
 * registered by tests are cleared afterwards.
 */
class ForwarderTest {

    @After
    fun reset() {
        Forwarder.register(null)
        Forwarder.registerReplyHandler(null)
        Forwarder.registerPhoneHandler(null)
        Forwarder.registerSnapshotProvider(null)
    }

    @Test
    fun anUpdatedNotificationKeepsOnlyItsNewestSequence() {
        // Android reposts an updated notification under the same key.
        Forwarder.register("0|app|1|tag|10", 5)
        Forwarder.register("0|app|1|tag|10", 9)
        assertEquals(9, Forwarder.sequenceFor("0|app|1|tag|10"))
        assertEquals("0|app|1|tag|10", Forwarder.keyFor(9))
        // The old sequence is dropped: the band is told to delete it instead
        // of keeping both entries.
        assertNull(Forwarder.keyFor(5))
    }

    @Test
    fun forgetDropsEverySequenceOfAKey() {
        Forwarder.register("k1", 1)
        Forwarder.register("k2", 2)
        Forwarder.register("k1", 3)
        Forwarder.forget("k1")
        assertNull(Forwarder.sequenceFor("k1"))
        assertNull(Forwarder.keyFor(3))
        assertEquals("k2", Forwarder.keyFor(2))
    }

    @Test
    fun lastSequenceIsTheNewestForwardedOne() {
        assertNull(Forwarder.lastSequence())
        Forwarder.register("a", 4)
        Forwarder.register("b", 7)
        assertEquals(7, Forwarder.lastSequence())
        assertEquals("b", Forwarder.lastKey())
    }

    @Test
    fun keysListsForwardedNotificationsOnceEvenAfterUpdates() {
        Forwarder.register("a", 1)
        Forwarder.register("a", 2)
        Forwarder.register("b", 3)
        assertEquals(setOf("a", "b"), Forwarder.keys().toSet())
        assertEquals(2, Forwarder.keys().size)
    }

    @Test
    fun unregisteringTheSinkDropsMappings() {
        Forwarder.register("a", 1)
        Forwarder.register(null)
        assertNull(Forwarder.sequenceFor("a"))
        assertNull(Forwarder.keyFor(1))
    }

    @Test
    fun bandCommandsReachThePhoneHandler() {
        val calls = mutableListOf<String>()
        Forwarder.registerPhoneHandler(object : Forwarder.PhoneHandler {
            override fun dismiss(key: String) { calls += "dismiss $key" }
            override fun dismissAll() { calls += "dismissAll" }
            override fun open(key: String) { calls += "open $key" }
        })
        Forwarder.dismissOnPhone("k")
        Forwarder.dismissAllOnPhone()
        Forwarder.openOnPhone("k")
        assertEquals(listOf("dismiss k", "dismissAll", "open k"), calls)
    }

    @Test
    fun snapshotIsEmptyWithoutAProvider() {
        assertEquals(emptyList<Forwarder.Pending>(), Forwarder.snapshot())
    }

    @Test
    fun snapshotComesFromTheProvider() {
        val pending = Forwarder.Pending(
            key = "k", title = "t", body = "b", appName = "a",
            packageName = "p", canReply = false,
        )
        Forwarder.registerSnapshotProvider(Forwarder.SnapshotProvider { listOf(pending) })
        assertEquals(listOf(pending), Forwarder.snapshot())
    }
}
