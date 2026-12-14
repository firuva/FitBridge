package dev.fitbridge.session

/**
 * Decoder for vital records (heart rate type 10, stress 19, SpO2 112).
 *
 * After the common 6-byte health envelope, records repeat:
 * a continuation byte (0 last, 1 more), a 4-byte LE record length, then
 * id-prefixed fields. Timestamp ids (1, 2, 3, 5, 151, 153) are 4-byte seconds
 * since 1990-01-01; the value field differs per type.
 */
object Vitals {

    data class Sample(val timeMillis: Long, val value: Int)

    private val TIMESTAMP_IDS = setOf(1, 2, 3, 5, 151, 153)

    private const val HEADER = 6
    private const val MAX_LENGTH = 65536

    /** Parses heart-rate records (fields 32 value, 33 min, 34 max). */
    fun parseHeartRate(packet: ByteArray): List<Sample> =
        parse(packet, HealthPackets.TYPE_HEART_RATE, widthsForHr(), 32)

    fun parseStress(packet: ByteArray): List<Sample> =
        parse(packet, HealthPackets.TYPE_STRESS, widthsForStress(), 96)

    fun parseSpo2(packet: ByteArray): List<Sample> =
        parse(packet, HealthPackets.TYPE_SPO2, widthsForSpo2(), 169)

    // Width of each known field, 0 for unknown ids, -1 for length-prefixed blobs.
    private fun widthsForHr(): Map<Int, Int> = TIMESTAMP_IDS.associateWith { 4 } +
        mapOf(32 to 1, 33 to 1, 34 to 1, 35 to 1, 36 to -1, 37 to 2)

    private fun widthsForStress(): Map<Int, Int> = TIMESTAMP_IDS.associateWith { 4 } +
        mapOf(96 to 1, 102 to 1, 103 to 1, 97 to 4, 98 to -1)

    private fun widthsForSpo2(): Map<Int, Int> = TIMESTAMP_IDS.associateWith { 4 } +
        mapOf(117 to 16, 169 to 1, 170 to 1, 171 to 1, 172 to 1, 173 to 2, 174 to 4, 175 to -1)

    private fun parse(
        packet: ByteArray,
        type: Int,
        widths: Map<Int, Int>,
        valueId: Int,
    ): List<Sample> {
        if (packet.size < 12) return emptyList()
        if ((packet[0].toInt() and 0xFF) != 0x82) return emptyList()
        if ((packet[2].toInt() and 0xFF) != 0xE0) return emptyList()
        if ((packet[5].toInt() and 0xFF) != type) return emptyList()

        val samples = mutableListOf<Sample>()
        var offset = HEADER
        while (offset < packet.size && samples.size < 128) {
            val continuation = packet[offset].toInt()
            if (continuation != 0 && continuation != 1) return samples
            offset++
            if (offset + 4 > packet.size) return samples
            val length = le32(packet, offset)
            offset += 4
            if (length <= 0 || length > MAX_LENGTH || offset + length > packet.size) return samples
            val record = packet.copyOfRange(offset, offset + length)
            offset += length

            decodeRecord(record, widths, valueId)?.let { samples.add(it) }
            if (continuation == 0) return samples
        }
        return samples
    }

    /** Reads the end-of-record timestamp and the value field out of one record. */
    private fun decodeRecord(record: ByteArray, widths: Map<Int, Int>, valueId: Int): Sample? {
        var timestamp: Long? = null
        var value: Int? = null
        var i = 0
        while (i < record.size) {
            val id = record[i].toInt() and 0xFF
            i++
            val width = widths[id] ?: return null // unknown id: reject the packet
            val size = if (width == -1) {
                if (i + 4 > record.size) return null
                val blobLength = le32(record, i)
                i += 4
                blobLength
            } else {
                width
            }
            if (size < 0 || i + size > record.size) return null
            if (id in TIMESTAMP_IDS) {
                val seconds = le32(record, i)
                val millis = HealthPackets.timestampMillis(seconds)
                // Keep the latest timestamp seen; field 2 is the end time.
                if (timestamp == null || id == 2) timestamp = millis
            } else if (id == valueId) {
                value = record[i].toInt() and 0xFF
            }
            i += size
        }
        val ts = timestamp ?: return null
        return value?.let { Sample(ts, it) }
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
