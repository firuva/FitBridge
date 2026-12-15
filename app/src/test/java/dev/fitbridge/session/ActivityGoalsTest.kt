package dev.fitbridge.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActivityGoalsTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun le32(value: Int): String =
        (0 until 4).joinToString("") { "%02x".format((value shr (8 * it)) and 0xFF) }

    private val uuid = "00112233445566778899aabbccddeeff"

    /** One dataset: type byte, continuation byte, then the fixed field list. */
    private fun record(type: Int, value: Int, more: Boolean = false): String {
        val typeByte = "%02x".format(type)
        val continuation = if (more) "01" else "00"
        val tail = "05" + le32(1_700_000_000) + "03" + le32(10_800_000)
        return typeByte + when (type) {
            9 -> continuation + "75" + uuid + "05" + le32(1_700_000_000) +
                "06" + le32(1_700_000_000) + "17" + le32(value) + "03" + le32(10_800_000)
            0x7C, 0x7D -> continuation + "75" + uuid + "05" + le32(1_700_000_000) +
                "01" + le32(1_700_000_000) + "03" + le32(10_800_000) + "2b" + le32(value)
            else -> continuation + "75" + uuid + tail
        }
    }

    private fun packet(vararg datasets: String): ByteArray =
        hex("82") + byteArrayOf((datasets.size + 1).toByte()) + hex("e0") +
            byteArrayOf(0x11, 0x27) + datasets.joinToString("").let(::hex)

    @Test
    fun requestIsTheFixedGoalDatasetRequest() {
        assertArrayEquals(byteArrayOf(0x09), ActivityGoals.request())
    }

    @Test
    fun parsesAllThreeGoals() {
        val goal = ActivityGoals.parse(
            packet(record(9, 6000), record(0x7C, 500), record(0x7D, 90)),
        )
        assertEquals(ActivityGoals.Goal(steps = 6000, calories = 500, activeMinutes = 90), goal)
    }

    @Test
    fun parsesPartialData() {
        val onlySteps = ActivityGoals.parse(packet(record(9, 8000)))
        assertEquals(ActivityGoals.Goal(steps = 8000, calories = null, activeMinutes = null), onlySteps)

        val onlyMinutes = ActivityGoals.parse(packet(record(0x7D, 45)))
        assertEquals(ActivityGoals.Goal(steps = null, calories = null, activeMinutes = 45), onlyMinutes)
    }

    @Test
    fun skipsSettingsEchoWithoutGoalValue() {
        val echo = "a2" + "00" + "75" + uuid + "05" + le32(1_700_000_000) + "06" + le32(1_700_000_000) +
            "03" + le32(0) + "10" + "00" + "11" + "00" + "12" + "00"
        assertEquals(ActivityGoals.Goal(6000, null, null),
            ActivityGoals.parse(packet(record(9, 6000), echo)))
    }

    @Test
    fun unknownTypeReturnsNull() {
        // Pedometer (type 7) is not a goal dataset.
        assertNull(ActivityGoals.parse(packet(record(7, 1234))))
        assertNull(ActivityGoals.parse(hex("8202e0112707")))
    }

    @Test
    fun rejectsForeignEnvelope() {
        assertNull(ActivityGoals.parse(ByteArray(0)))
        assertNull(ActivityGoals.parse(hex("4201e01127") + record(9, 6000).let(::hex)))
        assertNull(ActivityGoals.parse(hex("8201e01127")))
    }

    @Test
    fun truncatedRecordNeverThrowsAndKeepsDecodedGoals() {
        val full = packet(record(9, 6000), record(0x7C, 500))
        // Cut inside the calorie record's value field: steps survives.
        val truncated = full.copyOf(full.size - 3)
        assertEquals(ActivityGoals.Goal(6000, null, null), ActivityGoals.parse(truncated))

        // Cut inside the first record's UUID: nothing decodable, no exception.
        assertNull(ActivityGoals.parse(full.copyOf(12)))
    }

    @Test
    fun unknownFieldIdStopsTheRecord() {
        // Replace the steps value tag 0x17 with an unknown 0x40.
        val dataset = hex(record(9, 6000))
        dataset[dataset.size - 10] = 0x40
        val data = hex("8202e01127") + dataset
        assertNull(ActivityGoals.parse(data))
    }

    @Test
    fun keepsFirstValueOfEachKindAcrossDatasets() {
        val goal = ActivityGoals.parse(
            packet(record(9, 6000), record(9, 7000), record(0x7C, 500)),
        )
        assertEquals(ActivityGoals.Goal(6000, 500, null), goal)
    }
}
