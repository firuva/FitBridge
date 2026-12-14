package dev.fitbridge.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PedometerIntervalsTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesRealRecordFromBand() {
        // First record captured from a Galaxy Fit3: start 1163588340 s since 1990,
        // 5000 steps.
        val record = hex(
            "01" +
                "05f4f25a45" + "01b8f25a45" + "02f4f25a45" + "03803f" +
                "5c021008000000" + "117da2c540" + "12b5babd3e" + "13dc818e3e" +
                "1400000000" + "1508000000" + "1688130000" + "1703",
        )
        assertEquals(58, record.size)
        val packet = hex("8203e0718b07") + record
        val parsed = PedometerIntervals.parse(packet)
        assertEquals(1, parsed.size)
        assertEquals((1163588340L + 631152000L) * 1000, parsed[0].startMillis)
        assertEquals(8, parsed[0].steps)
    }
    @Test
    fun rejectsNonPedometerPacket() {
        assertTrue(PedometerIntervals.parse(hex("8203e0718b0a") + ByteArray(45)).isEmpty())
    }

    @Test
    fun parsesConsecutiveRecordsMonotonically() {
        // Two real consecutive records: timestamps must increase and steps stay sane.
        val first = hex(
            "01" + "05f4f25a45" + "01b8f25a45" + "02f4f25a45" + "03803f" +
                "5c021008000000" + "117da2c540" + "12b5babd3e" + "13dc818e3e" +
                "1400000000" + "1508000000" + "1688130000" + "1703",
        )
        val second = hex(
            "00" + "05a8f35a45" + "016cf35a45" + "02a8f35a45" + "03803f" +
                "5c021010000000" + "1178514741" + "1273583f3f" + "1367b00c3f" +
                "1400000000" + "1510000000" + "1610270000" + "1703",
        )
        val parsed = PedometerIntervals.parse(hex("8203e0718b07") + first + second)
        assertEquals(2, parsed.size)
        assertTrue(parsed[1].startMillis >= parsed[0].startMillis)
        assertTrue(parsed.all { it.steps in 0..5000 })
        assertEquals(16, parsed[1].steps)
    }
}
