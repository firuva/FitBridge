package dev.fitbridge.session

import dev.fitbridge.protocol.SaMessages

/**
 * Health agent (SAP service 10) messages.
 *
 * The band leads with capability exchanges that must be answered before any
 * data request works, then pushes data batches that need a sequence-numbered
 * acknowledgement.
 */
object HealthMessages {

    /** Outer Moden command ids. */
    object Command {
        const val CHECK_STATUS = 1
        const val SYNC_DATA = 2
        const val REQUEST_DATA = 3
        const val WEARABLE_MSG = 4
        const val PEDOMETER_BACK_SYNC = 7
        const val WEARABLE_REQUEST_CAPABILITY = 32
        const val MOBILE_REQUEST_CAPABILITY = 33
        const val GM_REQUEST_CAPABILITY = 34
        const val GM_CAPABILITY_NOTI = 35
        const val PLUGIN_HEALTH_CAPABILITY_REQUEST = 52
    }

    /** Param ids used in capability messages. */
    object Param {
        const val SEQ = 0xE0
        const val PROTOCOL = 0xE1
        const val GM_STATUS = 0xD0
        const val GM_RESULT = 0xD1
        const val HOST_VERSION = 0xD2
        const val MIN_VERSION = 0xD3
        const val PROTOCOL_VERSION = 0xA1
        const val SELF_VERSION = 0xA2
    }

    // Samsung Health host identity advertised to the band.
    const val HOST_VERSION = 7006011
    const val MIN_SUPPORTED_VERSION = 6040000
    const val PROTOCOL_MAJOR = 4
    const val PROTOCOL_MINOR = 0x51 // BCD, Samsung Health protocol 4.51

    /** Host capability probe: fixed-format request for command 52. */
    fun hostProbe(): ByteArray =
        byteArrayOf(SaMessages.header(Command.PLUGIN_HEALTH_CAPABILITY_REQUEST, false).toByte())

    /**
     * Reply to the band's GM capability request (id 34):
     * `D0 status=2 (SHealth installed), D1 result=0, D2 host version,
     * D3 minimum version, E0 sequence, E1 band protocol version`.
     */
    fun gmCapabilityReply(sequence: Int, bandProtocol: Int): ByteArray =
        SaMessages.builder(SaMessages.variableResponse(Command.GM_REQUEST_CAPABILITY))
            .byte(Param.GM_STATUS, 2)
            .byte(Param.GM_RESULT, 0)
            .int(Param.HOST_VERSION, HOST_VERSION)
            .int(Param.MIN_VERSION, MIN_SUPPORTED_VERSION)
            .short(Param.SEQ, sequence)
            .short(Param.PROTOCOL, bandProtocol)
            .build()

    /** Wearable capability message types, mirroring Samsung Health's own strings. */
    const val MESSAGE_CAPABILITY = "com.samsung.android.app.shealth.RESPONSE_CAPABILITY"
    const val SENDER_WEARABLE = "wearable"
    const val RECEIVER_SHEALTH = "shealth"

    /**
     * Reply to the band's wearable capability request (id 32). The band only
     * needs a protocol version and the message routing params to start
     * sending data; the optional JSON feature strings are left out.
     */
    fun wearableCapabilityReply(sequence: Int): ByteArray {
        val protocol = (PROTOCOL_MAJOR shl 8) or PROTOCOL_MINOR
        return SaMessages.builder(SaMessages.variableResponse(Command.WEARABLE_REQUEST_CAPABILITY))
            .short(Param.SEQ, sequence)
            .short(Param.PROTOCOL_VERSION, protocol)
            .int(Param.SELF_VERSION, HOST_VERSION)
            .string(0xC0, MESSAGE_CAPABILITY)
            .string(0xC1, RECEIVER_SHEALTH)
            .string(0xC2, SENDER_WEARABLE)
            .build()
    }

    /**
     * Acknowledgement of a SYNC_DATA batch: `42 02 E0 <seq lo> <seq hi> 04 02 01 01`.
     * The sequence echoes the request's E0 value so the band knows which batch
     * is confirmed.
     */
    fun syncDataAck(sequence: Int): ByteArray = byteArrayOf(
        0x42, 0x02, 0xE0.toByte(), (sequence and 0xFF).toByte(),
        ((sequence shr 8) and 0xFF).toByte(), 0x04, 0x02, 0x01, 0x01,
    )

    /** Record-less success for a band REQUEST_DATA: `43 E0 <seq LE> 04 02 01 01`. */
    fun requestDataReply(sequence: Int): ByteArray = byteArrayOf(
        0x43, 0xE0.toByte(), (sequence and 0xFF).toByte(),
        ((sequence shr 8) and 0xFF).toByte(), 0x04, 0x02, 0x01, 0x01,
    )

    /** Seconds from 2000-01-01, the epoch used by the band's health records. */
    private const val EPOCH_2000_SECONDS = 631_152_000L

    /** Time cursor for REQUEST_DATA: seconds since 2000-01-01. */
    fun timeCursor(nowMillis: Long = System.currentTimeMillis()): Int {
        val seconds = nowMillis / 1000 - EPOCH_2000_SECONDS
        return seconds.coerceIn(0, 0xFFFFFFFFL).toInt()
    }

    /**
     * REQUEST_DATA for a full exchange:
     * `03 E0 <seq LE> 05 <len 25> <device info> 04 00 05 00 06 <end LE> 07 01`.
     * A zero cursor asks for everything the band still holds.
     */
    fun requestData(sequence: Int, end: Int = 0): ByteArray = byteArrayOf(
        0x03, 0xE0.toByte(), (sequence and 0xFF).toByte(),
        ((sequence shr 8) and 0xFF).toByte(),
        0x05, 0x19.toByte(), 0x01, 0x00, 0x02, 0x00, 0x00, 0x03, 0x04, 0x33,
        0x04, 0x00, 0x00, 0x00, 0x00,
        0x05, 0x00, 0x00, 0x00, 0x00,
        0x06, (end and 0xFF).toByte(), ((end shr 8) and 0xFF).toByte(),
        ((end shr 16) and 0xFF).toByte(), ((end shr 24) and 0xFF).toByte(),
        0x07, 0x01,
    )

    /** Wire data type ids carried in the health payloads. */
    object DataType {
        const val STEPS = 7
        const val HEART_RATE = 10
        const val SLEEP = 16
        const val SLEEP_STAGE = 17
        const val STRESS = 19
        const val CALORIES = 23
        const val SPO2 = 112
        const val ACTIVITY_DAY_SUMMARY = 126
        const val FLOORS = 141
        const val PEDOMETER_DAY_SUMMARY = 147
    }

    /** Field ids inside a PedometerDaySummary record. */
    object PedometerField {
        const val STEPS = 18
        const val WALK_STEPS = 19
        const val RUN_STEPS = 20
        const val CALORIES = 22
        const val DISTANCE = 23
        const val ACTIVE_TIME = 25
    }

    data class PedometerSummary(
        val steps: Int,
        val calories: Int,
        val distance: Int,
    )

    /**
     * Decodes a PedometerDaySummary (type 147) message. Records are
     * length-prefixed field groups (id, 4-byte length, value), so the scan
     * walks the buffer and keeps the first values it sees.
     */
    fun parsePedometerSummary(payload: ByteArray): PedometerSummary? {
        var steps: Int? = null
        var calories: Int? = null
        var distance: Int? = null
        var i = 0
        while (i + 5 < payload.size) {
            val id = payload[i].toInt() and 0xFF
            val length = (payload[i + 1].toInt() and 0xFF) or
                ((payload[i + 2].toInt() and 0xFF) shl 8) or
                ((payload[i + 3].toInt() and 0xFF) shl 16) or
                ((payload[i + 4].toInt() and 0xFF) shl 24)
            if (length < 0 || i + 5 + length > payload.size) break
            val value = payload.copyOfRange(i + 5, i + 5 + length)
            val le = value.foldIndexed(0) { k, acc, b -> acc or ((b.toInt() and 0xFF) shl (8 * k)) }
            when (id) {
                PedometerField.STEPS -> if (steps == null) steps = le
                PedometerField.CALORIES -> if (calories == null) calories = le
                PedometerField.DISTANCE -> if (distance == null) distance = le
            }
            i += 5 + length
        }
        val s = steps ?: return null
        return PedometerSummary(s, calories ?: 0, distance ?: 0)
    }

    /** Sequence carried in an incoming message's E0 param, if any. */
    fun sequenceOf(payload: ByteArray): Int? {
        val params = SaMessages.decode(
            payload,
            mapOf(Param.SEQ to SaMessages.ParamSize.Two),
        )
        // Decoding stops at the first unknown id, so scan for E0 manually as
        // the capabilities interleave many ids.
        if (params.any { it.id == Param.SEQ }) return params.first { it.id == Param.SEQ }.asShort()
        for (i in 0 until payload.size - 2) {
            if ((payload[i].toInt() and 0xFF) == Param.SEQ) {
                return (payload[i + 1].toInt() and 0xFF) or
                    ((payload[i + 2].toInt() and 0xFF) shl 8)
            }
        }
        return null
    }
}
