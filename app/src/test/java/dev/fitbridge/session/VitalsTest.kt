package dev.fitbridge.session

import org.junit.Assert.assertEquals
import org.junit.Test

class VitalsTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesHeartRateRecord() {
        // Captured-style vector: value 75, min 60, max 90.
        val packet = hex(
            "8203e001000a001000000001082f1a4502442f1a45204b213c225a0500",
        )
        val samples = Vitals.parseHeartRate(packet)
        assertEquals(1, samples.size)
        assertEquals(75, samples[0].value)
    }

    @Test
    fun parsesStressRecord() {
        val packet = hex("8203e0010013000b00000001442f1a45602a6614674605 00".replace(" ", ""))
        val samples = Vitals.parseStress(packet)
        assertEquals(1, samples.size)
        assertEquals(42, samples[0].value)
    }

    @Test
    fun parsesSpo2Record() {
        val packet = hex("8203e0010070000900000001622f1a45a961aa4e0500")
        val samples = Vitals.parseSpo2(packet)
        assertEquals(1, samples.size)
        assertEquals(97, samples[0].value)
    }

    @Test
    fun rejectsTruncatedRecord() {
        // Record length inflated past the packet: nothing is returned.
        val packet = hex("8203e001000a001000000001082f1a4502442f1a457f4b213c225a0500")
        assertEquals(0, Vitals.parseHeartRate(packet).size)
    }
}
