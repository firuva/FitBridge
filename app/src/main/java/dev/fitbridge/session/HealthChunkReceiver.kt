package dev.fitbridge.session

/**
 * Reassembles large health payloads sent by the band as chunks.
 *
 * Chunk message: `3F <08|flag> <chunk LE32> <payload>`, where the low two bits
 * of the second byte are 0 first, 1 middle, 2 last.
 * Acknowledgement:  `3E <09 ok | 08 nack> <count LE32>`.
 */
class HealthChunkReceiver(private val onComplete: (ByteArray) -> Unit) {

    companion object {
        const val CHUNK_ID = 0x3F
        const val ACK_ID = 0x3E
        private const val FLAG_MASK = 0x03
        private const val FLAG_FIRST = 0
        private const val FLAG_MIDDLE = 1
        private const val FLAG_LAST = 2
        private const val MAX_CHUNKS = 256
        private const val MAX_TOTAL = 1 shl 20
    }

    private val buffer = java.io.ByteArrayOutputStream()
    private var expected = 0
    private var count = 0
    private var failed = false

    /** True when [payload] is a chunk message this receiver handles. */
    fun isChunk(payload: ByteArray): Boolean =
        payload.isNotEmpty() && (payload[0].toInt() and 0xFF) == CHUNK_ID

    /**
     * Feeds one chunk message. Returns the acknowledgement to send (a nack in
     * case of a gap or overflow), or null when the payload is malformed.
     */
    fun push(payload: ByteArray): ByteArray? {
        if (payload.size < 6) return null
        val flag = (payload[1].toInt() and 0xFF) and FLAG_MASK
        val number = (payload[2].toInt() and 0xFF) or
            ((payload[3].toInt() and 0xFF) shl 8) or
            ((payload[4].toInt() and 0xFF) shl 16) or
            ((payload[5].toInt() and 0xFF) shl 24)
        val data = payload.copyOfRange(6, payload.size)

        if (flag == FLAG_FIRST) {
            buffer.reset()
            expected = 0
            count = 0
            failed = false
        }
        // The BLE link can deliver a frame twice; a repeat of the chunk we
        // already have is ignored (the band resends when an ack is lost).
        if (!failed && number == expected - 1) return null
        val ok = !failed && number == expected && buffer.size() + data.size <= MAX_TOTAL &&
            count < MAX_CHUNKS
        if (!ok) {
            failed = true
            buffer.reset()
            return ack(ok = false, count = count)
        }

        buffer.write(data)
        expected++
        count++

        if (flag == FLAG_LAST) {
            val complete = buffer.toByteArray()
            buffer.reset()
            onComplete(complete)
            return ack(ok = true, count = count)
        }
        return null
    }

    private fun ack(ok: Boolean, count: Int): ByteArray = byteArrayOf(
        ACK_ID.toByte(),
        if (ok) 0x09 else 0x08,
        (count and 0xFF).toByte(),
        ((count shr 8) and 0xFF).toByte(),
        ((count shr 16) and 0xFF).toByte(),
        ((count shr 24) and 0xFF).toByte(),
    )
}
