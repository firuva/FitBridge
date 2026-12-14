package dev.fitbridge.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTest {

    /** Envelope `82 <count> E0 <seq lo> <seq hi> <type>` + body. */
    private fun packet(type: Int, body: ByteArray): ByteArray =
        byteArrayOf(0x82.toByte(), 0x01, 0xE0.toByte(), 0x00, 0x00, type.toByte()) + body

    /** Seconds since 1990 for a timestamp (reverse of timestampMillis). */
    private fun since1990(millis: Long): Int = (millis / 1000 - 631_152_000L).toInt()

    private fun le32(value: Int): ByteArray = byteArrayOf(
        value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte(),
    )

    /** One type-17 record: continuation byte + 8 fields. */
    private fun stageRecord(
        more: Boolean,
        start: Long,
        end: Long,
        kind: Int,
        sleepId: ByteArray,
    ): ByteArray {
        val out = mutableListOf<Byte>(if (more) 1 else 0)
        fun field(id: Int, value: ByteArray) {
            out.add(id.toByte()); value.forEach { out.add(it) }
        }
        field(1, le32(since1990(start)))
        field(2, le32(since1990(end)))
        field(3, le32(since1990(start)))
        field(5, le32(since1990(start)))
        field(82, le32(kind))
        field(85, sleepId)
        field(151, le32(since1990(start)))
        field(153, le32(since1990(start)))
        return out.toByteArray()
    }

    private val sleepId = ByteArray(16) { (it + 1).toByte() }
    private val base = 1_700_000_000_000L

    @Test
    fun parsesStagesAndMergesAdjacent() {
        val body = stageRecord(true, base, base + 30 * 60_000, Sleep.LIGHT, sleepId) +
            stageRecord(true, base + 30 * 60_000, base + 60 * 60_000, Sleep.LIGHT, sleepId) +
            stageRecord(true, base + 60 * 60_000, base + 90 * 60_000, Sleep.DEEP, sleepId) +
            stageRecord(false, base + 90 * 60_000, base + 100 * 60_000, Sleep.AWAKE, sleepId)
        val summary = requireNotNull(Sleep.parse(packet(HealthPackets.TYPE_SLEEP_STAGE, body)))

        // 4 rows, but the two light rows merge into one 60-minute row.
        assertEquals(3, summary.stages.size)
        assertEquals(60, summary.stageMinutes[Sleep.LIGHT])
        assertEquals(30, summary.stageMinutes[Sleep.DEEP])
        assertEquals(10, summary.stageMinutes[Sleep.AWAKE])
        assertEquals(90, summary.totalMinutes)
        assertEquals("Лёгкий", Sleep.stageName(Sleep.LIGHT))
    }

    @Test
    fun keepsEpisodesFromTypeSixteen() {
        // One length-prefixed record with start (1), end (2) and score (83).
        val record = byteArrayOf(1) + le32(since1990(base)) +
            byteArrayOf(2) + le32(since1990(base + 45 * 60_000)) +
            byteArrayOf(83) + byteArrayOf(70)
        val body = byteArrayOf(0) + le32(record.size) + record
        val summary = requireNotNull(Sleep.parse(packet(HealthPackets.TYPE_SLEEP, body)))
        assertEquals(1, summary.episodes.size)
        assertEquals(45, summary.totalMinutes)
        assertEquals(45, Sleep.parseMinutes(packet(HealthPackets.TYPE_SLEEP, body)))
    }

    @Test
    fun stopsAtMalformedRecord() {
        // A record with an unknown field id ends the stream: nothing after it
        // can be aligned, so the good record that follows is not decoded.
        val bad = stageRecord(true, base, base + 60_000, Sleep.DEEP, sleepId)
        bad[1] = 99 // unknown first field id
        val good = stageRecord(false, base + 60_000, base + 120_000, Sleep.REM, sleepId)
        assertTrue(Sleep.parseStages(packet(HealthPackets.TYPE_SLEEP_STAGE, bad + good)).isEmpty())
        // A well-formed record alone is decoded.
        val one = Sleep.parseStages(packet(HealthPackets.TYPE_SLEEP_STAGE, good))
        assertEquals(1, one.size)
        assertEquals(Sleep.REM, one[0].kind)
    }

    @Test
    fun rejectsEmptyAndWrongType() {
        assertNull(Sleep.parse(packet(HealthPackets.TYPE_SLEEP_STAGE, ByteArray(0))))
        assertNull(Sleep.parse(packet(HealthPackets.TYPE_SLEEP, ByteArray(0))))
        assertNull(Sleep.parse(packet(HealthPackets.TYPE_HEART_RATE, ByteArray(0))))
        assertTrue(Sleep.parseStages(packet(HealthPackets.TYPE_SLEEP, ByteArray(0))).isEmpty())
    }
}
