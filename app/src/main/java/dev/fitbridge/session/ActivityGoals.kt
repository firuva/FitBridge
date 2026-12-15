package dev.fitbridge.session

/**
 * Daily activity goals (steps, calories, active minutes) from goal-type health records.
 *
 * Envelope (SAP service 10): `82 <count> E0 <seq lo> <seq hi> <type> <body…>`.
 * As with the band's other dataset batches, `<count>` is the number of datasets
 * plus one, so a packet with steps, calorie and minute goals has count 4.
 *
 * Dataset types and their record fields, in wire order (id, width):
 * - 9 (steps goal): `75(16) 05(4) 06(4) 17(4) 03(4)`; the goal is field 0x17.
 * - 0x7C (calorie goal): `75(16) 05(4) 01(4) 03(4) 2B(4)`; the goal is field 0x2B.
 * - 0x7D (active-minutes goal): same layout as 0x7C; the goal is field 0x2B.
 * - 0xA2 (goal settings echo): `75(16) 05(4) 06(4) 03(4) 10(1) 11(1) 12(1)`;
 *   it carries no goal value and is only skipped.
 *
 * Each dataset holds one or more records. A record starts with a continuation
 * byte (1 = another record follows, 0 = the last one) and then id-prefixed
 * fields. Parsing is defensive: an unknown dataset type, an unknown field id or
 * a truncated field stops the scan without throwing, and whatever was decoded
 * before that point is kept.
 */
object ActivityGoals {

    data class Goal(val steps: Int?, val calories: Int?, val activeMinutes: Int?)

    /** `82 <count> E0 <seq lo> <seq hi>`; the first dataset type follows at index 5. */
    private const val HEADER_SIZE = 5
    private const val TYPE_STEPS = 9
    private const val TYPE_CALORIES = 0x7C
    private const val TYPE_ACTIVE_MINUTES = 0x7D
    private const val TYPE_SETTINGS_ECHO = 0xA2
    private const val VALUE_STEPS = 0x17
    private const val VALUE_CALORIES_OR_MINUTES = 0x2B
    private const val MAX_RECORDS = 128

    /**
     * Fixed-format Health request (id 9, the goal dataset type) that asks the
     * band to report its stored daily goals.
     */
    fun request(): ByteArray = byteArrayOf(0x09)

    /** Reads the first goal value of each kind in a goal packet, or null if none. */
    fun parse(packet: ByteArray): Goal? {
        if (packet.size < HEADER_SIZE + 1) return null
        if ((packet[0].toInt() and 0xFF) != 0x82) return null
        if ((packet[2].toInt() and 0xFF) != 0xE0) return null

        var steps: Int? = null
        var calories: Int? = null
        var activeMinutes: Int? = null
        val datasets = ((packet[1].toInt() and 0xFF) - 1).coerceIn(0, 32)
        var offset = HEADER_SIZE

        gather@ for (dataset in 0 until datasets) {
            if (offset >= packet.size) break
            val type = packet[offset++].toInt() and 0xFF
            val fields = fieldsOf(type) ?: break
            var records = 0
            while (true) {
                if (++records > MAX_RECORDS || offset >= packet.size) break@gather
                val more = packet[offset++].toInt() and 0xFF
                if (more > 1) break@gather
                var value: Int? = null
                for ((id, width) in fields) {
                    if (offset >= packet.size) break@gather
                    if ((packet[offset++].toInt() and 0xFF) != id || offset + width > packet.size) {
                        break@gather
                    }
                    if (id == valueId(type)) value = le32(packet, offset)
                    offset += width
                }
                if (value != null) when (type) {
                    TYPE_STEPS -> if (steps == null) steps = value
                    TYPE_CALORIES -> if (calories == null) calories = value
                    TYPE_ACTIVE_MINUTES -> if (activeMinutes == null) activeMinutes = value
                }
                if (more == 0) break
            }
        }

        if (steps == null && calories == null && activeMinutes == null) return null
        return Goal(steps, calories, activeMinutes)
    }

    /** Field order per dataset type, or null when the type carries no goals. */
    private fun fieldsOf(type: Int): List<Pair<Int, Int>>? = when (type) {
        TYPE_STEPS -> listOf(0x75 to 16, 5 to 4, 6 to 4, 0x17 to 4, 3 to 4)
        TYPE_CALORIES, TYPE_ACTIVE_MINUTES -> listOf(0x75 to 16, 5 to 4, 1 to 4, 3 to 4, 0x2B to 4)
        TYPE_SETTINGS_ECHO -> listOf(0x75 to 16, 5 to 4, 6 to 4, 3 to 4, 0x10 to 1, 0x11 to 1, 0x12 to 1)
        else -> null
    }

    private fun valueId(type: Int): Int =
        if (type == TYPE_STEPS) VALUE_STEPS else VALUE_CALORIES_OR_MINUTES

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
