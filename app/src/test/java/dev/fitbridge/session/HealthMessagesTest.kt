package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthMessagesTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun syncDataAckLayout() {
        assertArrayEquals(
            hex("4202e0230004020101"),
            HealthMessages.syncDataAck(sequence = 0x23),
        )
    }

    @Test
    fun syncDataAckIsLittleEndian() {
        assertArrayEquals(
            hex("4202e0341204020101"),
            HealthMessages.syncDataAck(sequence = 0x1234),
        )
    }

    @Test
    fun hostProbeIsFixedRequest52() {
        assertArrayEquals(byteArrayOf(0x34), HealthMessages.hostProbe())
    }

    @Test
    fun sequenceIsFoundAmongOtherParams() {
        // D0 02 D1 00 E0 05 00 E1 01
        val payload = hex("4206d002d100e00500e101")
        assertEquals(5, HealthMessages.sequenceOf(payload))
    }
}
