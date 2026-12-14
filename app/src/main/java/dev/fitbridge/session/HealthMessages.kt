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
