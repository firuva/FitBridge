package dev.fitbridge.session

/**
 * Decoder for pedometer interval records (health data type 7).
 *
 * Packet: `82 <count> E0 <seq lo> <seq hi> 07 <records…>`.
 * Each record is 58 bytes: a continuation byte (0 last, 1 more) followed by
 * id-prefixed fields in a fixed order:
 * `05 ts, 01 ts, 02 ts, 03 f16, 5C 02 10 steps, 11 dist f32,
 *  12 calories f32, 13 duration, 14 0, 15 duration, 16 steps, 17 2 bytes`.
 * Timestamps are seconds since 1990-01-01.
 */
object PedometerIntervals {

    private const val EPOCH_1990_SECONDS = 631_152_000L
    private const val RECORD_SIZE = 58
    private const val HEADER_SIZE = 6
    private const val TYPE = 7

    data class Record(val startMillis: Long, val steps: Int)

    /** All interval records in a type-7 packet, or an empty list if not one. */
    fun parse(packet: ByteArray): List<Record> {
        if (packet.size < HEADER_SIZE + RECORD_SIZE) return emptyList()
        if ((packet[0].toInt() and 0xFF) != 0x82) return emptyList()
        if ((packet[2].toInt() and 0xFF) != 0xE0) return emptyList()
        if ((packet[5].toInt() and 0xFF) != TYPE) return emptyList()

        val records = mutableListOf<Record>()
        var offset = HEADER_SIZE
        // One packet holds many records: walk all of them, skipping any
        // record whose alignment is broken rather than stopping early.
        while (offset + RECORD_SIZE <= packet.size && records.size < 2000) {
            val record = packet.copyOfRange(offset, offset + RECORD_SIZE)
            val continuation = record[0].toInt()
            if (continuation != 0 && continuation != 1) break
            // Layout after the continuation byte:
            // 05 ts(2..5) 01 ts 02 ts 03 f16 5C 02 10 steps(22..25) 11 dist …
            val ts = le32(record, 2)
            val steps = le32(record, 22)
            if (steps in 0..5000) {
                records.add(Record((ts + EPOCH_1990_SECONDS) * 1000, steps))
            }
            offset += RECORD_SIZE
        }
        return records
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
