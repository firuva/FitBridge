package dev.fitbridge.session

/**
 * Identifies the data type of a health packet.
 *
 * Health packets share one envelope: `82 <count> E0 <seq lo> <seq hi> <type>
 * <body…>` where the type byte selects the record layout (7 pedometer,
 * 10 heart rate, 16 sleep, 17 sleep stage, 19 stress, 112 SpO2 …).
 */
object HealthPackets {

    const val TYPE_PEDOMETER = 7
    const val TYPE_HEART_RATE = 10
    const val TYPE_SLEEP = 16
    const val TYPE_SLEEP_STAGE = 17
    const val TYPE_STRESS = 19
    const val TYPE_SPO2 = 112

    private const val EPOCH_1990_SECONDS = 631_152_000L

    /** Type byte of a health packet, or -1 when the envelope does not match. */
    fun typeOf(packet: ByteArray): Int {
        if (packet.size < 6) return -1
        if ((packet[0].toInt() and 0xFF) != 0x82) return -1
        if ((packet[2].toInt() and 0xFF) != 0xE0) return -1
        return packet[5].toInt() and 0xFF
    }

    /** Band timestamps: seconds since 1990-01-01, in milliseconds. */
    fun timestampMillis(secondsSince1990: Int): Long =
        (secondsSince1990.toLong() + EPOCH_1990_SECONDS) * 1000
}
