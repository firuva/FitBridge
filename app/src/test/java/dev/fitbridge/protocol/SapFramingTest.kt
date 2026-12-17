package dev.fitbridge.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SapFramingTest {

    @Test
    fun parsesPublishedWatchInfoVector() {
        // 00 0d c5 c1 | 00 40 01 01 01 04 02 00 00 00 05 00 0e | 60 ea  (MTU 500)
        val frame = byteArrayOf(
            0x00, 0x0d, 0xc5.toByte(), 0xc1.toByte(),
            0x00, 0x40, 0x01, 0x01, 0x01, 0x04, 0x02, 0x00,
            0x00, 0x00, 0x05, 0x00, 0x0e,
            0x60, 0xea.toByte(),
        )
        val parsed = SapFraming.parse(frame, transportMtu = 500)
        assertEquals(SapFraming.KIND_SINGLE, parsed.kind)
        assertEquals(1, parsed.service)
        assertArrayEquals(
            byteArrayOf(0x01, 0x04, 0x02, 0x00, 0x00, 0x00, 0x05, 0x00, 0x0e),
            parsed.payload,
        )
    }

    @Test
    fun roundTripsSingleFrame() {
        val message = byteArrayOf(0x02)
        val frame = SapFraming.single(service = 11, message = message, transportMtu = 247)
        val parsed = SapFraming.parse(frame, transportMtu = 247)
        assertEquals(11, parsed.service)
        assertArrayEquals(message, parsed.payload)
    }

    @Test
    fun roundTripsFragmentedMessage() {
        val message = ByteArray(300) { it.toByte() }
        val frames = SapFraming.fragment(service = 10, message = message, transportMtu = 108)
        assertTrue("expected several fragments", frames.size > 1)
        frames.forEach { assertTrue(it.size <= 108) }

        val rebuilt = mutableListOf<Byte>()
        var firstService: Int? = null
        frames.forEachIndexed { index, frame ->
            val parsed = SapFraming.parse(frame, transportMtu = 108)
            if (index == 0) {
                assertEquals(SapFraming.KIND_FIRST, parsed.kind)
                firstService = parsed.service
            } else if (index == frames.lastIndex) {
                assertEquals(SapFraming.KIND_LAST, parsed.kind)
            } else {
                assertEquals(SapFraming.KIND_CONTINUE, parsed.kind)
            }
            assertEquals(index, parsed.fragment)
            parsed.payload.forEach { rebuilt.add(it) }
        }
        assertEquals(10, firstService)
        assertArrayEquals(message, rebuilt.toByteArray())
    }

    @Test
    fun rejectsCorruptedLengthPrefix() {
        val frame = SapFraming.single(service = 1, message = byteArrayOf(1), transportMtu = 500)
        frame[0] = 0x7F // corrupt the declared length, leaving the prefix CRC stale
        val failed = runCatching { SapFraming.parse(frame, transportMtu = 500) }.isFailure
        assertTrue(failed)
    }
}
