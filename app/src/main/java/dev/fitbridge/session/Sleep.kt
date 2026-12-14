package dev.fitbridge.session

/**
 * Sleep summary (health data type 16).
 *
 * Sleep records carry a start (field 1), an end (field 2) and a score
 * (field 83, one byte) as id-prefixed fields inside length-prefixed records,
 * the same container as the vital records.
 */
object Sleep {

    private const val HEADER = 6
    private val TIMESTAMP_IDS = setOf(1, 2, 3, 5, 151, 153)
    private const val SCORE_ID = 83

    /** Total sleep minutes across the records of one packet. */
    fun parseMinutes(packet: ByteArray): Int? {
        if (HealthPackets.typeOf(packet) != HealthPackets.TYPE_SLEEP) return null
        var offset = HEADER
        var minutes = 0
        var seen = false
        while (offset < packet.size) {
            val continuation = packet[offset].toInt()
            if (continuation != 0 && continuation != 1) break
            offset++
            if (offset + 4 > packet.size) break
            val length = le32(packet, offset)
            offset += 4
            if (length <= 0 || offset + length > packet.size) break
            val record = packet.copyOfRange(offset, offset + length)
            offset += length

            val span = decodeSpan(record)
            if (span != null) {
                minutes += span
                seen = true
            }
            if (continuation == 0) break
        }
        return if (seen) minutes else null
    }

    /** Minutes between the start and end fields of a record, if both exist. */
    private fun decodeSpan(record: ByteArray): Int? {
        var start: Long? = null
        var end: Long? = null
        var i = 0
        while (i < record.size) {
            val id = record[i].toInt() and 0xFF
            i++
            val size = when (id) {
                in TIMESTAMP_IDS -> 4
                SCORE_ID -> 1
                else -> return null
            }
            if (i + size > record.size) return null
            if (id == 1 && start == null) start = HealthPackets.timestampMillis(le32(record, i))
            if (id == 2 && end == null) end = HealthPackets.timestampMillis(le32(record, i))
            i += size
        }
        val s = start ?: return null
        val e = end ?: return null
        if (e <= s) return null
        return ((e - s) / 60_000).toInt()
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
