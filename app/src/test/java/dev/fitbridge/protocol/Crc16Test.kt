package dev.fitbridge.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class Crc16Test {

    @Test
    fun crcOfEmptyIsZero() {
        assertEquals(0, Crc16.compute(ByteArray(0)))
    }

    @Test
    fun crcMatchesSapVector() {
        // Vector from the published Fit3 protocol notes (WatchInfo request, MTU 500):
        // 00 0d c5 c1 | 00 40 01 01 01 04 02 00 00 00 05 00 0e | 60 ea
        val body = byteArrayOf(
            0x00, 0x40, 0x01, 0x01, 0x01, 0x04, 0x02, 0x00,
            0x00, 0x00, 0x05, 0x00, 0x0e,
        )
        assertEquals(0x60EA, Crc16.compute(body))
    }
}
